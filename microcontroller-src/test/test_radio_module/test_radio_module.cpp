#include <Arduino.h>
#include <unity.h>
#include <string>
#include <vector>

#include "globals.h"

static uint32_t clockMs = 0;
static uint32_t fakeMillis() { return clockMs; }
static void fakeDelay(unsigned long ms) { clockMs += ms; }
#define millis fakeMillis
#define delay fakeDelay
#include "radioModule.h"
#undef millis
#undef delay

class FakeRadioPort : public Stream {
public:
  std::string sent;
  std::string received;
  bool answerHandshake = true;
  bool answerSecondHandshake = false;
  bool answerAll = false;
  bool rejectFirstGroup = false;
  bool rejectFilters = false;
  int handshakeCount = 0;
  int groupCount = 0;

  int available() override { return received.size(); }
  int read() override {
    if (received.empty()) return -1;
    int byte = received.front();
    received.erase(0, 1);
    return byte;
  }
  int peek() override { return received.empty() ? -1 : received.front(); }
  size_t write(uint8_t byte) override { return write(&byte, 1); }
  size_t write(const uint8_t *buffer, size_t size) override {
    std::string command(reinterpret_cast<const char *>(buffer), size);
    sent += command;
    if (command == "AT+DMOCONNECT\r\n") {
      handshakeCount++;
      if (answerAll || answerHandshake ||
          (answerSecondHandshake && handshakeCount == 2))
        received += "+DMOCONNECT: 0\r\n";
      answerHandshake = false;
    } else if (answerAll && command.find("AT+DMOSETVOLUME=") == 0) {
      received += "+DMOSETVOLUME: 0\r\n";
    } else if (answerAll && command.find("AT+SETFILTER=") == 0) {
      received += rejectFilters ? "+DMOSETFILTER: 1\r\n" : "+DMOSETFILTER: 0\r\n";
    } else if (answerAll && command.find("AT+DMOSETGROUP=") == 0) {
      groupCount++;
      received += rejectFirstGroup && groupCount == 1
          ? "+DMOSETGROUP: 1\r\n" : "+DMOSETGROUP: 0\r\n";
    }
    return size;
  }
};

static std::vector<RadioModule::Result> results;
static void onResult(const RadioModule::Result &result) { results.push_back(result); }

void setUp() { clockMs = 0; results.clear(); }
void tearDown() {}

void test_initialize_requires_all_boot_commands() {
  FakeRadioPort port;
  port.answerAll = true;
  RadioModule radio(port, onResult);
  RadioModule::InitSettings settings = {8, 1, 144.0f, 144.0f, 0, 19};
  TEST_ASSERT_TRUE(radio.initialize(RF_SA818_VHF, settings));
  TEST_ASSERT_EQUAL(1, port.handshakeCount);
  TEST_ASSERT_EQUAL(1, port.groupCount);
  TEST_ASSERT_NOT_EQUAL(std::string::npos, port.sent.find("AT+DMOSETVOLUME=8\r\n"));
  TEST_ASSERT_NOT_EQUAL(std::string::npos, port.sent.find("AT+SETFILTER=1,1,1\r\n"));
  TEST_ASSERT_TRUE(results.empty());
}

void test_initialize_restarts_after_failed_group() {
  FakeRadioPort port;
  port.answerAll = true;
  port.rejectFirstGroup = true;
  RadioModule radio(port, onResult);
  RadioModule::InitSettings settings = {8, 1, 144.0f, 144.0f, 0, 19};
  TEST_ASSERT_TRUE(radio.initialize(RF_SA818_VHF, settings));
  TEST_ASSERT_EQUAL(2, port.handshakeCount);
  TEST_ASSERT_EQUAL(2, port.groupCount);
  TEST_ASSERT_TRUE(results.empty());
}

void test_initialize_reports_failure_after_second_attempt() {
  FakeRadioPort port;
  port.answerAll = true;
  port.rejectFilters = true;
  RadioModule radio(port, onResult);
  RadioModule::InitSettings settings = {8, 1, 144.0f, 144.0f, 0, 19};
  TEST_ASSERT_FALSE(radio.initialize(RF_SA818_VHF, settings));
  TEST_ASSERT_EQUAL(2, port.handshakeCount);
  TEST_ASSERT_EQUAL(0, port.groupCount);
  TEST_ASSERT_TRUE(results.empty());
}

void test_group_is_queued_until_acknowledged() {
  FakeRadioPort port;
  RadioModule radio(port, onResult);
  TEST_ASSERT_TRUE(radio.begin(RF_SA818_VHF));
  results.clear();

  TEST_ASSERT_TRUE(radio.group(1, 144.5f, 145.5f, 0));
  TEST_ASSERT_FALSE(radio.busy());
  radio.loop();
  TEST_ASSERT_TRUE(radio.busy());
  TEST_ASSERT_NOT_EQUAL(std::string::npos,
                        port.sent.find("AT+DMOSETGROUP=1,144.5000,145.5000,0000,0,0000\r\n"));
  TEST_ASSERT_TRUE(results.empty());

  port.received = "+DMOSETGROUP: 0\r\n";
  radio.loop();
  TEST_ASSERT_FALSE(radio.busy());
  TEST_ASSERT_EQUAL_UINT32(1, results.size());
  TEST_ASSERT_EQUAL(RadioModule::GROUP, results[0].command);
  TEST_ASSERT_TRUE(results[0].ok);
}

void test_pending_tune_queries_cover_queued_and_active_commands() {
  FakeRadioPort port;
  RadioModule radio(port, onResult);
  TEST_ASSERT_TRUE(radio.begin(RF_SA818_VHF));
  radio.rssi();
  radio.loop();
  TEST_ASSERT_TRUE(radio.busy());

  TEST_ASSERT_TRUE(radio.group(1, 144.0f, 144.0f, 0));
  TEST_ASSERT_TRUE(radio.groupPending());
  TEST_ASSERT_FALSE(radio.overridePending());
  clockMs += 500;
  radio.loop();
  TEST_ASSERT_TRUE(radio.groupPending());

  TEST_ASSERT_TRUE(radio.group(1, 146.0f, 146.0f, 0, RadioModule::OVERRIDE));
  TEST_ASSERT_TRUE(radio.groupPending());
  TEST_ASSERT_TRUE(radio.overridePending());
  port.received = "+DMOSETGROUP:0\r\n";
  radio.loop();
  TEST_ASSERT_FALSE(radio.groupPending());
  TEST_ASSERT_TRUE(radio.overridePending());
  port.received = "+DMOSETGROUP:0\r\n";
  radio.loop();
  TEST_ASSERT_FALSE(radio.groupPending());
  TEST_ASSERT_FALSE(radio.overridePending());
}

void test_timeout_reports_failure_and_accepts_retry() {
  FakeRadioPort port;
  RadioModule radio(port, onResult);
  TEST_ASSERT_TRUE(radio.begin(RF_SA818_VHF));
  results.clear();
  TEST_ASSERT_TRUE(radio.group(1, 144.0f, 144.0f, 0));
  radio.loop();
  clockMs += 500;
  radio.loop();
  TEST_ASSERT_EQUAL_UINT32(1, results.size());
  TEST_ASSERT_FALSE(results[0].ok);
  TEST_ASSERT_FALSE(radio.busy());
  std::string sentAfterFailure = port.sent;
  radio.loop();
  TEST_ASSERT_EQUAL_STRING(sentAfterFailure.c_str(), port.sent.c_str());

  TEST_ASSERT_TRUE(radio.group(1, 144.0f, 144.0f, 0));
  radio.loop();
  TEST_ASSERT_TRUE(radio.busy());
  port.received = "+DMOSETGROUP:0\r\n";
  radio.loop();
  TEST_ASSERT_EQUAL_UINT32(2, results.size());
  TEST_ASSERT_TRUE(results[1].ok);
}

void test_rejection_stops_until_another_request() {
  FakeRadioPort port;
  RadioModule radio(port, onResult);
  TEST_ASSERT_TRUE(radio.begin(RF_SA818_VHF));
  results.clear();
  TEST_ASSERT_TRUE(radio.group(1, 144.0f, 144.0f, 0));
  radio.loop();
  port.received = "+DMOSETGROUP:1\r\n";
  radio.loop();
  TEST_ASSERT_EQUAL_UINT32(1, results.size());
  TEST_ASSERT_FALSE(results[0].ok);
  std::string sentAfterRejection = port.sent;
  clockMs += 1000;
  radio.loop();
  TEST_ASSERT_EQUAL_STRING(sentAfterRejection.c_str(), port.sent.c_str());
}

void test_commands_continue_past_half_millis_wrap() {
  FakeRadioPort port;
  RadioModule radio(port, onResult);
  TEST_ASSERT_TRUE(radio.begin(RF_SA818_VHF));
  results.clear();

  clockMs = 0x80000000u;
  TEST_ASSERT_TRUE(radio.group(1, 144.0f, 144.0f, 0));
  radio.loop();
  TEST_ASSERT_TRUE(radio.busy());
  port.received = "+DMOSETGROUP:0\r\n";
  radio.loop();
  TEST_ASSERT_EQUAL_UINT32(1, results.size());
  TEST_ASSERT_TRUE(results[0].ok);

  clockMs = 0;
  radio.rssi();
  radio.loop();
  TEST_ASSERT_TRUE(radio.busy());
}

void test_handshake_backoff_crosses_millis_wrap() {
  clockMs = 0xFFFFFF00u;
  uint32_t start = clockMs;
  FakeRadioPort port;
  port.answerHandshake = false;
  port.answerSecondHandshake = true;
  RadioModule radio(port, onResult);
  TEST_ASSERT_TRUE(radio.begin(RF_SA818_VHF));
  TEST_ASSERT_EQUAL(2, port.handshakeCount);
  TEST_ASSERT_GREATER_OR_EQUAL_UINT32(1250, clockMs - start);
}

void test_rssi_and_invalid_frequency() {
  FakeRadioPort port;
  RadioModule radio(port, onResult);
  TEST_ASSERT_TRUE(radio.begin(RF_SA818_UHF));
  results.clear();
  TEST_ASSERT_FALSE(radio.group(1, 144.0f, 144.0f, 0));
  radio.rssi();
  radio.loop();
  TEST_ASSERT_TRUE(radio.busy());
  port.received = "RSSI?\r\nRSSI=12";
  radio.loop();
  TEST_ASSERT_TRUE(results.empty());
  port.received = "1\r\n";
  radio.loop();
  TEST_ASSERT_EQUAL_UINT32(1, results.size());
  TEST_ASSERT_EQUAL(RadioModule::RSSI, results[0].command);
  TEST_ASSERT_TRUE(results[0].ok);
  TEST_ASSERT_EQUAL(121, results[0].value);
}

int main(int, char **) {
  UNITY_BEGIN();
  RUN_TEST(test_initialize_requires_all_boot_commands);
  RUN_TEST(test_initialize_restarts_after_failed_group);
  RUN_TEST(test_initialize_reports_failure_after_second_attempt);
  RUN_TEST(test_group_is_queued_until_acknowledged);
  RUN_TEST(test_pending_tune_queries_cover_queued_and_active_commands);
  RUN_TEST(test_timeout_reports_failure_and_accepts_retry);
  RUN_TEST(test_rejection_stops_until_another_request);
  RUN_TEST(test_commands_continue_past_half_millis_wrap);
  RUN_TEST(test_handshake_backoff_crosses_millis_wrap);
  RUN_TEST(test_rssi_and_invalid_frequency);
  return UNITY_END();
}
