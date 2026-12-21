/*
KV4P-HT (see http://kv4p.com)
Copyright (C) 2026 Vance Vagell

This program is free software: you can redistribute it and/or modify
it under the terms of the GNU General Public License as published by
the Free Software Foundation, either version 3 of the License, or
(at your option) any later version.

This program is distributed in the hope that it will be useful,
but WITHOUT ANY WARRANTY; without even the implied warranty of
MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
GNU General Public License for more details.

You should have received a copy of the GNU General Public License
along with this program.  If not, see <http://www.gnu.org/licenses/>.
*/

// Tests of Bluetooth pairing (blePairing.h): the pairing window and passkey,
// the LED pattern, which sessions are trusted, what an unpaired phone can see
// when pairing is required, and the security command. Bluedroid's side (the
// actual bonding) is played by calling the same entry points its callbacks do.

#include <Arduino.h>
#include <unity.h>
#include <vector>

#include "protocol.h"
#include "sha256.h"

typedef std::vector<uint8_t> Bytes;

static_assert(COMMAND_HOST_SECURITY == 0x10 && COMMAND_SECURITY == 0x10, "must match the apps");
static_assert(FEATURE_HAS_BLE_PAIRING == (1 << 4), "must match the apps");
static_assert(DEVICE_STATE_ERROR_PAIRING_REQUIRED == 3, "must match the apps");

bool freeDv2400bEnabled() { return false; }

static int commandCount;
static int ax25Count;

void handleCommands(ProtocolSession &, RcvCommand, uint8_t *, size_t) { commandCount++; }
void handleAx25Data(uint8_t *, size_t) { ax25Count++; }
void handleKissParameter(uint8_t, uint8_t) {}

class PipeStream : public Stream {
public:
  Bytes in;
  size_t pos = 0;
  Bytes out;
  int available() override { return (int)(in.size() - pos); }
  int read() override { return pos < in.size() ? in[pos++] : -1; }
  int peek() override { return pos < in.size() ? in[pos] : -1; }
  void flush() override {}
  size_t write(uint8_t b) override { out.push_back(b); return 1; }
  size_t write(const uint8_t *b, size_t n) override { out.insert(out.end(), b, b + n); return n; }
};

static PipeStream usb;
static PipeStream bt;
static PipeStream ble;
static KissParser usbParser(protocolUsbSession, &handleCommands, &handleAx25Data, &handleKissParameter);
static KissParser btParser(protocolBtSession, &handleCommands, &handleAx25Data, &handleKissParameter);
static KissParser bleParser(protocolBleSession, &handleCommands, &handleAx25Data, &handleKissParameter);

// Fakes for the Bluedroid hooks.
static uint32_t nextRandom;
static uint32_t appliedPasskey;
static bool savedRequire;
static bool saveFails;
static int forgetCalls;
static uint32_t fakeRandom() { return nextRandom; }
static void fakeApply(uint32_t p) { appliedPasskey = p; }
static bool fakeSave(bool r) { if (saveFails) return false; savedRequire = r; return true; }
static uint8_t fakeBondCount() { return 2; }
static void fakeForget() { forgetCalls++; }

static Bytes kissEncode(const Bytes &frame) {
  Bytes e;
  e.push_back(KISS_FEND);
  for (uint8_t b : frame) {
    if (b == KISS_FEND) { e.push_back(KISS_FESC); e.push_back(KISS_TFEND); }
    else if (b == KISS_FESC) { e.push_back(KISS_FESC); e.push_back(KISS_TFESC); }
    else e.push_back(b);
  }
  e.push_back(KISS_FEND);
  return e;
}

static std::vector<Bytes> kissDecode(const Bytes &wire) {
  std::vector<Bytes> frames;
  Bytes cur;
  bool esc = false;
  for (uint8_t b : wire) {
    if (b == KISS_FEND) { if (!cur.empty()) frames.push_back(cur); cur.clear(); continue; }
    if (esc) { cur.push_back(b == KISS_TFEND ? KISS_FEND : KISS_FESC); esc = false; continue; }
    if (b == KISS_FESC) { esc = true; continue; }
    cur.push_back(b);
  }
  return frames;
}

static int vendorCommandOf(const Bytes &f) {
  if (f.size() < 7 || f[0] != KISS_CMD_SETHARDWARE || memcmp(f.data() + 1, "KV4P", 4) != 0) return -1;
  return f[6];
}

static Bytes vendor(uint8_t cmd, const Bytes &params) {
  Bytes f = {KISS_CMD_SETHARDWARE, 'K', 'V', '4', 'P', KV4P_PROTOCOL_VERSION, cmd};
  f.insert(f.end(), params.begin(), params.end());
  return f;
}

static void hostSend(PipeStream &s, KissParser &p, const Bytes &frame) {
  Bytes w = kissEncode(frame);
  s.in.insert(s.in.end(), w.begin(), w.end());
  while (s.available() > 0) p.loop();
}

// Security replies [op, status, flags, bondCount] written to `s`, oldest first.
static std::vector<Bytes> securityReplies(PipeStream &s) {
  std::vector<Bytes> out;
  for (const Bytes &f : kissDecode(s.out)) {
    if (vendorCommandOf(f) == COMMAND_SECURITY) out.push_back(Bytes(f.begin() + 7, f.end()));
  }
  s.out.clear();
  return out;
}

static void sendTestHello(ProtocolSession &session) {
  DeviceState state;
  memset(&state, 0, sizeof(state));
  state.freq_rx = 146.52f;
  state.memoryId = 7;
  sendHello(session, 19, 'f', RF_SA818_VHF, 134.0f, 174.0f, FEATURE_HAS_BLE_PAIRING, state, "kv4p-vhf-TEST01");
}

// The DeviceState inside a HELLO frame.
static DeviceState helloState(const Bytes &f) {
  DeviceState st;
  memcpy(&st, f.data() + 7 + offsetof(Hello, deviceState), sizeof(st));
  return st;
}

void setUp() {
  for (PipeStream *s : {&usb, &bt, &ble}) { s->in.clear(); s->pos = 0; s->out.clear(); }
  protocolUsbSession.stream = &usb;
  protocolUsbSession.connected = true;
  protocolBtSession.stream = &bt;
  protocolBtSession.connected = true;
  protocolBleSession.stream = &ble;
  protocolBleSession.connected = true;
  usbParser.reset(); btParser.reset(); bleParser.reset();
  blePairing = BlePairingState{};
  nextRandom = 4104729;  // passkey 104729
  appliedPasskey = 0;
  savedRequire = false;
  saveFails = false;
  forgetCalls = 0;
  blePairingRandom = &fakeRandom;
  blePairingApplyPasskey = &fakeApply;
  blePairingSaveRequire = &fakeSave;
  blePairingBondCount = &fakeBondCount;
  blePairingForgetAll = &fakeForget;
  commandCount = 0;
  ax25Count = 0;
  nativeMillis() = 1000;
  otaReset();
}

void tearDown() {}

// ---- The LED pattern ----

static void test_passkey_digits_and_blinks() {
  uint8_t d[PASSKEY_DIGITS];
  passkeyDigits(104729, d);
  const uint8_t expect[PASSKEY_DIGITS] = {1, 0, 4, 7, 2, 9};
  TEST_ASSERT_EQUAL_UINT8_ARRAY(expect, d, PASSKEY_DIGITS);
  passkeyDigits(42, d);  // leading zeros are shown too
  const uint8_t small[PASSKEY_DIGITS] = {0, 0, 0, 0, 4, 2};
  TEST_ASSERT_EQUAL_UINT8_ARRAY(small, d, PASSKEY_DIGITS);
  TEST_ASSERT_EQUAL_UINT8(10, passkeyBlinks(0));
  TEST_ASSERT_EQUAL_UINT8(9, passkeyBlinks(9));
}

static void test_led_blinks_each_digit_then_pauses() {
  uint8_t d[PASSKEY_DIGITS];
  passkeyDigits(104729, d);
  int blinks[PASSKEY_DIGITS] = {0};
  int digit = -1, lastDigit = -1, digitsSeen = 0;
  bool wasOn = false;
  uint32_t cycle = pairingCycleMs(d);
  for (uint32_t t = 0; t < cycle; t += 10) {
    PairingLedFrame f = pairingLedFrame(d, t);
    if (f.digit >= 0 && f.digit != lastDigit) { digitsSeen++; lastDigit = f.digit; }
    if (f.digit >= 0) digit = f.digit;
    if (f.on && !wasOn) {
      TEST_ASSERT_TRUE(f.digit >= 0);
      blinks[digit]++;
    }
    wasOn = f.on;
  }
  TEST_ASSERT_EQUAL_INT(PASSKEY_DIGITS, digitsSeen);
  const int expect[PASSKEY_DIGITS] = {1, 10, 4, 7, 2, 9};
  TEST_ASSERT_EQUAL_INT_ARRAY(expect, blinks, PASSKEY_DIGITS);
  // Ends dark, then repeats from the first digit.
  TEST_ASSERT_FALSE(pairingLedFrame(d, cycle - 1).on);
  TEST_ASSERT_EQUAL_INT8(0, pairingLedFrame(d, cycle).digit);
  TEST_ASSERT_TRUE(pairingLedFrame(d, cycle).on);
}

static void test_led_shows_passkey_only_while_window_open() {
  bool on = false;
  TEST_ASSERT_FALSE(blePairingLedState(nativeMillis(), on));
  blePairingOpenWindow(nativeMillis());
  TEST_ASSERT_TRUE(blePairingLedState(nativeMillis(), on));  // opening flash
  nativeMillis() += BLE_PAIR_WINDOW_FLASH_MS;
  TEST_ASSERT_TRUE(blePairingLedState(nativeMillis(), on));
  TEST_ASSERT_TRUE(on);  // first blink of the first digit
  blePairingCloseWindow();
  TEST_ASSERT_FALSE(blePairingLedState(nativeMillis(), on));
}

// ---- The pairing window ----

static void test_window_has_fresh_passkey_and_expires() {
  blePairingOpenWindow(nativeMillis());
  TEST_ASSERT_TRUE(blePairing.windowOpen);
  TEST_ASSERT_EQUAL_UINT32(104729, blePairing.passkey);
  TEST_ASSERT_EQUAL_UINT32(104729, appliedPasskey);
  nativeMillis() += BLE_PAIR_WINDOW_MS - 1;
  blePairingLoop(false, false);
  TEST_ASSERT_TRUE(blePairing.windowOpen);
  nativeMillis() += 1;
  blePairingLoop(false, false);
  TEST_ASSERT_FALSE(blePairing.windowOpen);
  nextRandom = 999999;
  blePairingOpenWindow(nativeMillis());
  TEST_ASSERT_EQUAL_UINT32(999999, appliedPasskey);
}

static void test_pairing_requests_only_accepted_while_open() {
  blePairingConnected();
  TEST_ASSERT_FALSE(blePairingAcceptRequest());
  blePairingOpenWindow(nativeMillis());
  TEST_ASSERT_TRUE(blePairingAcceptRequest());
}

static void test_successful_pairing_trusts_link_and_closes_window() {
  blePairingOpenWindow(nativeMillis());
  blePairingConnected();
  TEST_ASSERT_FALSE(blePairingLinkTrusted());
  TEST_ASSERT_TRUE(blePairingAcceptRequest());
  blePairingAuthComplete(true);
  TEST_ASSERT_TRUE(blePairingLinkTrusted());
  TEST_ASSERT_FALSE(blePairing.windowOpen);  // one new phone per window
  TEST_ASSERT_TRUE(blePairing.helloDue);
  blePairingDisconnected();
  TEST_ASSERT_FALSE(blePairingLinkTrusted());
}

static void test_bonded_phone_reconnecting_leaves_window_open() {
  blePairingOpenWindow(nativeMillis());
  blePairingConnected();
  blePairingAuthComplete(true);  // re-encrypted with an existing bond, no pairing request
  TEST_ASSERT_TRUE(blePairingLinkTrusted());
  TEST_ASSERT_TRUE(blePairing.windowOpen);
}

static void test_three_failed_attempts_close_window() {
  blePairingOpenWindow(nativeMillis());
  blePairingConnected();
  for (int i = 0; i < BLE_PAIR_MAX_FAILURES; i++) {
    TEST_ASSERT_TRUE(blePairing.windowOpen);
    TEST_ASSERT_TRUE(blePairingAcceptRequest());
    blePairingAuthComplete(false);  // wrong passkey typed
    TEST_ASSERT_FALSE(blePairingLinkTrusted());
  }
  TEST_ASSERT_FALSE(blePairing.windowOpen);
  TEST_ASSERT_FALSE(blePairingAcceptRequest());
}

static void test_button_hold_opens_window_only_with_no_host() {
  for (int i = 0; i <= 6; i++) {
    blePairingLoop(true, true);  // connected host: the button is PTT
    nativeMillis() += 1000;
  }
  TEST_ASSERT_FALSE(blePairing.windowOpen);
  blePairingLoop(false, false);
  blePairingLoop(true, false);
  nativeMillis() += BLE_PAIR_HOLD_MS - 1;
  blePairingLoop(true, false);
  TEST_ASSERT_FALSE(blePairing.windowOpen);
  nativeMillis() += 1;
  blePairingLoop(true, false);
  TEST_ASSERT_TRUE(blePairing.windowOpen);
}

// ---- Trust and what an unpaired phone sees ----

static void test_without_require_everything_works_unpaired() {
  blePairingConnected();
  sendTestHello(protocolBleSession);
  std::vector<Bytes> frames = kissDecode(ble.out);
  TEST_ASSERT_EQUAL_UINT32(1, frames.size());
  TEST_ASSERT_EQUAL_INT8(7, helloState(frames[0]).memoryId);
  hostSend(ble, bleParser, vendor(COMMAND_HOST_DESIRED_STATE, Bytes(sizeof(HostDesiredState), 0)));
  hostSend(ble, bleParser, Bytes{KISS_CMD_DATA, 1, 2, 3});
  TEST_ASSERT_EQUAL_INT(1, commandCount);
  TEST_ASSERT_EQUAL_INT(1, ax25Count);
}

static void test_required_pairing_blocks_unpaired_ble() {
  blePairing.requirePairing = true;
  blePairingConnected();
  sendTestHello(protocolBleSession);
  std::vector<Bytes> frames = kissDecode(ble.out);
  ble.out.clear();
  DeviceState st = helloState(frames[0]);
  TEST_ASSERT_EQUAL_UINT8(DEVICE_STATE_ERROR_PAIRING_REQUIRED, st.lastError);
  TEST_ASSERT_EQUAL_INT32(-1, st.memoryId);
  TEST_ASSERT_TRUE(st.freq_rx == 0.0f);
  // Commands and packets from it are ignored; radio data isn't sent to it.
  hostSend(ble, bleParser, vendor(COMMAND_HOST_DESIRED_STATE, Bytes(sizeof(HostDesiredState), 0)));
  hostSend(ble, bleParser, Bytes{KISS_CMD_DATA, 1, 2, 3});
  TEST_ASSERT_EQUAL_INT(0, commandCount);
  TEST_ASSERT_EQUAL_INT(0, ax25Count);
  ble.out.clear();
  uint8_t audio[4] = {1, 2, 3, 4};
  sendKv4pVendorFrame(ble, COMMAND_RX_AUDIO, audio, sizeof(audio));
  sendKissDataFrame(ble, audio, sizeof(audio));
  TEST_ASSERT_EQUAL_UINT32(0, ble.out.size());
  // It can still ask why.
  hostSend(ble, bleParser, vendor(COMMAND_HOST_SECURITY, {SECURITY_OP_GET}));
  std::vector<Bytes> r = securityReplies(ble);
  TEST_ASSERT_EQUAL_UINT32(1, r.size());
  TEST_ASSERT_EQUAL_UINT8(SECURITY_STATUS_OK, r[0][1]);
  TEST_ASSERT_EQUAL_UINT8(SECURITY_FLAG_REQUIRE_PAIRING, r[0][2]);
}

static void test_required_pairing_lets_paired_ble_and_usb_through() {
  blePairing.requirePairing = true;
  blePairingConnected();
  blePairingAuthComplete(true);
  sendTestHello(protocolBleSession);
  TEST_ASSERT_EQUAL_INT8(7, helloState(kissDecode(ble.out)[0]).memoryId);
  hostSend(ble, bleParser, vendor(COMMAND_HOST_DESIRED_STATE, Bytes(sizeof(HostDesiredState), 0)));
  hostSend(usb, usbParser, vendor(COMMAND_HOST_DESIRED_STATE, Bytes(sizeof(HostDesiredState), 0)));
  TEST_ASSERT_EQUAL_INT(2, commandCount);
}

static void test_required_pairing_blocks_bluetooth_classic() {
  blePairing.requirePairing = true;
  hostSend(bt, btParser, vendor(COMMAND_HOST_DESIRED_STATE, Bytes(sizeof(HostDesiredState), 0)));
  TEST_ASSERT_EQUAL_INT(0, commandCount);
}

// ---- COMMAND_HOST_SECURITY ----

static void test_security_get_reports_flags_and_bonds() {
  blePairingOpenWindow(nativeMillis());
  hostSend(usb, usbParser, vendor(COMMAND_HOST_SECURITY, {SECURITY_OP_GET}));
  std::vector<Bytes> r = securityReplies(usb);
  TEST_ASSERT_EQUAL_UINT8(SECURITY_OP_GET, r[0][0]);
  TEST_ASSERT_EQUAL_UINT8(SECURITY_STATUS_OK, r[0][1]);
  TEST_ASSERT_EQUAL_UINT8(SECURITY_FLAG_SESSION_TRUSTED | SECURITY_FLAG_WINDOW_OPEN, r[0][2]);
  TEST_ASSERT_EQUAL_UINT8(2, r[0][3]);
}

static void test_settings_need_a_trusted_session() {
  blePairingConnected();
  for (uint8_t op : {SECURITY_OP_SET_REQUIRE, SECURITY_OP_FORGET_ALL, SECURITY_OP_OPEN_WINDOW}) {
    Bytes p = {op};
    if (op == SECURITY_OP_SET_REQUIRE) p.push_back(1);
    hostSend(ble, bleParser, vendor(COMMAND_HOST_SECURITY, p));
    TEST_ASSERT_EQUAL_UINT8(SECURITY_STATUS_NOT_AUTHORIZED, securityReplies(ble)[0][1]);
    hostSend(bt, btParser, vendor(COMMAND_HOST_SECURITY, p));
    TEST_ASSERT_EQUAL_UINT8(SECURITY_STATUS_NOT_AUTHORIZED, securityReplies(bt)[0][1]);
  }
  TEST_ASSERT_FALSE(blePairing.requirePairing);
  TEST_ASSERT_FALSE(blePairing.windowOpen);
  blePairingLoop(false, true);
  TEST_ASSERT_EQUAL_INT(0, forgetCalls);
}

static void test_set_require_from_paired_phone_and_usb() {
  blePairingConnected();
  blePairingAuthComplete(true);
  hostSend(ble, bleParser, vendor(COMMAND_HOST_SECURITY, {SECURITY_OP_SET_REQUIRE, 1}));
  std::vector<Bytes> r = securityReplies(ble);
  TEST_ASSERT_EQUAL_UINT8(SECURITY_STATUS_OK, r[0][1]);
  TEST_ASSERT_TRUE(blePairing.requirePairing);
  TEST_ASSERT_TRUE(savedRequire);
  TEST_ASSERT_EQUAL_UINT8(SECURITY_FLAG_REQUIRE_PAIRING | SECURITY_FLAG_SESSION_TRUSTED, r[0][2]);
  hostSend(usb, usbParser, vendor(COMMAND_HOST_SECURITY, {SECURITY_OP_SET_REQUIRE, 0}));
  TEST_ASSERT_EQUAL_UINT8(SECURITY_STATUS_OK, securityReplies(usb)[0][1]);
  TEST_ASSERT_FALSE(blePairing.requirePairing);
  saveFails = true;
  hostSend(usb, usbParser, vendor(COMMAND_HOST_SECURITY, {SECURITY_OP_SET_REQUIRE, 1}));
  TEST_ASSERT_EQUAL_UINT8(SECURITY_STATUS_STORAGE_ERROR, securityReplies(usb)[0][1]);
  TEST_ASSERT_FALSE(blePairing.requirePairing);
  hostSend(usb, usbParser, vendor(COMMAND_HOST_SECURITY, {SECURITY_OP_SET_REQUIRE, 2}));
  TEST_ASSERT_EQUAL_UINT8(SECURITY_STATUS_BAD_REQUEST, securityReplies(usb)[0][1]);
}

static void test_forget_all_runs_after_reply() {
  hostSend(usb, usbParser, vendor(COMMAND_HOST_SECURITY, {SECURITY_OP_FORGET_ALL}));
  TEST_ASSERT_EQUAL_UINT8(SECURITY_STATUS_OK, securityReplies(usb)[0][1]);
  TEST_ASSERT_EQUAL_INT(0, forgetCalls);
  blePairingLoop(false, true);
  TEST_ASSERT_EQUAL_INT(1, forgetCalls);
  blePairingLoop(false, true);
  TEST_ASSERT_EQUAL_INT(1, forgetCalls);
}

static void test_open_window_from_paired_phone() {
  blePairingConnected();
  blePairingAuthComplete(true);
  hostSend(ble, bleParser, vendor(COMMAND_HOST_SECURITY, {SECURITY_OP_OPEN_WINDOW}));
  std::vector<Bytes> r = securityReplies(ble);
  TEST_ASSERT_EQUAL_UINT8(SECURITY_STATUS_OK, r[0][1]);
  TEST_ASSERT_TRUE(blePairing.windowOpen);
  TEST_ASSERT_TRUE((r[0][2] & SECURITY_FLAG_WINDOW_OPEN) != 0);
}

// ---- sha256.h, used to check firmware images ----

static void test_sha256_vectors() {
  uint8_t out[32];
  const uint8_t abc[] = {'a', 'b', 'c'};
  kv4psha::sha256(abc, 3, out);
  const uint8_t expectAbc[32] = {
    0xba, 0x78, 0x16, 0xbf, 0x8f, 0x01, 0xcf, 0xea, 0x41, 0x41, 0x40, 0xde, 0x5d, 0xae, 0x22, 0x23,
    0xb0, 0x03, 0x61, 0xa3, 0x96, 0x17, 0x7a, 0x9c, 0xb4, 0x10, 0xff, 0x61, 0xf2, 0x00, 0x15, 0xad};
  TEST_ASSERT_EQUAL_UINT8_ARRAY(expectAbc, out, 32);
  // Two blocks, fed in uneven pieces.
  const char *msg = "abcdbcdecdefdefgefghfghighijhijkijkljklmklmnlmnomnopnopq";
  kv4psha::Sha256 s;
  kv4psha::sha256Begin(s);
  for (size_t i = 0; msg[i] != 0; i += 5) {
    size_t n = strlen(msg + i) < 5 ? strlen(msg + i) : 5;
    kv4psha::sha256Update(s, (const uint8_t *)msg + i, n);
  }
  kv4psha::sha256Finish(s, out);
  const uint8_t expectTwo[32] = {
    0x24, 0x8d, 0x6a, 0x61, 0xd2, 0x06, 0x38, 0xb8, 0xe5, 0xc0, 0x26, 0x93, 0x0c, 0x3e, 0x60, 0x39,
    0xa3, 0x3c, 0xe4, 0x59, 0x64, 0xff, 0x21, 0x67, 0xf6, 0xec, 0xed, 0xd4, 0x19, 0xdb, 0x06, 0xc1};
  TEST_ASSERT_EQUAL_UINT8_ARRAY(expectTwo, out, 32);
}

static int runTests() {
  UNITY_BEGIN();
  RUN_TEST(test_passkey_digits_and_blinks);
  RUN_TEST(test_led_blinks_each_digit_then_pauses);
  RUN_TEST(test_led_shows_passkey_only_while_window_open);
  RUN_TEST(test_window_has_fresh_passkey_and_expires);
  RUN_TEST(test_pairing_requests_only_accepted_while_open);
  RUN_TEST(test_successful_pairing_trusts_link_and_closes_window);
  RUN_TEST(test_bonded_phone_reconnecting_leaves_window_open);
  RUN_TEST(test_three_failed_attempts_close_window);
  RUN_TEST(test_button_hold_opens_window_only_with_no_host);
  RUN_TEST(test_without_require_everything_works_unpaired);
  RUN_TEST(test_required_pairing_blocks_unpaired_ble);
  RUN_TEST(test_required_pairing_lets_paired_ble_and_usb_through);
  RUN_TEST(test_required_pairing_blocks_bluetooth_classic);
  RUN_TEST(test_security_get_reports_flags_and_bonds);
  RUN_TEST(test_settings_need_a_trusted_session);
  RUN_TEST(test_set_require_from_paired_phone_and_usb);
  RUN_TEST(test_forget_all_runs_after_reply);
  RUN_TEST(test_open_window_from_paired_phone);
  RUN_TEST(test_sha256_vectors);
  return UNITY_END();
}

#ifdef PIO_NATIVE_TEST
int main(int, char **) {
  return runTests();
}
#else
void setup() {
  runTests();
}

void loop() {}
#endif
