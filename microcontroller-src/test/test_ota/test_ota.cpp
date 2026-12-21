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

// End-to-end tests of firmware updates over the link (otaUpdate.h): the test plays
// the phone byte for byte against an in-memory flash.

#include <Arduino.h>
#include <unity.h>
#include <algorithm>
#include <cstdio>
#include <vector>

#include "protocol.h"

using namespace kv4psha;
typedef std::vector<uint8_t> Bytes;

static_assert(COMMAND_HOST_OTA == 0x11 && COMMAND_OTA == 0x11, "must match the apps");

bool freeDv2400bEnabled() { return false; }

static int commandCount;
static RcvCommand lastCommand;
static Bytes lastParams;
static int ax25Count;
static Bytes lastAx25;
void handleCommands(ProtocolSession &, RcvCommand command, uint8_t *params, size_t len) {
  commandCount++;
  lastCommand = command;
  lastParams.assign(params, params + len);
}

void handleAx25Data(uint8_t *ax25, size_t len) {
  ax25Count++;
  lastAx25.assign(ax25, ax25 + len);
}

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

static int vendorCommandOf(const std::vector<uint8_t> &f) {
  if (f.size() < 7 || f[0] != KISS_CMD_SETHARDWARE || memcmp(f.data() + 1, "KV4P", 4) != 0) return -1;
  return f[6];
}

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

void setUp() {
  usb.in.clear(); usb.pos = 0; usb.out.clear();
  bt.in.clear(); bt.pos = 0; bt.out.clear();
  protocolUsbSession.stream = &usb;
  protocolUsbSession.connected = true;
  protocolBtSession.stream = &bt;
  protocolBtSession.connected = true;
  ble.in.clear(); ble.pos = 0; ble.out.clear();
  protocolBleSession.stream = &ble;
  protocolBleSession.connected = true;
  usbParser.reset();
  btParser.reset();
  bleParser.reset();
  blePairing = BlePairingState{};
  commandCount = 0; ax25Count = 0;
  lastParams.clear(); lastAx25.clear();
  nativeMillis() = 1000;
  otaReset();
  ota.restartScheduled = false;
  otaFlashImage.clear();
  otaFlashFailWrite = false;
  otaFlashBootSwitched = false;
  otaRestartRequested = false;
  otaNativeBoot = {false, 0, false};
  otaBootPending = false;
  otaTransmitting = nullptr;
}

void tearDown() {}

// A fake ESP32 app image: 0xE9 header and the esp_app_desc_t magic at offset 32.
static Bytes fakeImage(size_t size) {
  Bytes img(size);
  for (size_t i = 0; i < size; i++) img[i] = (uint8_t)(i * 7 + 3);
  img[0] = 0xE9;
  img[32] = 0x32; img[33] = 0x54; img[34] = 0xCD; img[35] = 0xAB;
  return img;
}

static Bytes u32(uint32_t v) { return {(uint8_t)v, (uint8_t)(v >> 8), (uint8_t)(v >> 16), (uint8_t)(v >> 24)}; }

static Bytes otaFrame(uint8_t op, const Bytes &data = {}) {
  Bytes p = {op};
  p.insert(p.end(), data.begin(), data.end());
  return vendor(COMMAND_HOST_OTA, p);
}

static std::vector<Bytes> otaReplies(PipeStream &s) {
  std::vector<Bytes> out;
  for (const Bytes &f : kissDecode(s.out)) {
    if (vendorCommandOf(f) == COMMAND_OTA) out.push_back(Bytes(f.begin() + 7, f.end()));
  }
  s.out.clear();
  return out;
}

static Bytes beginPayload(const Bytes &img) {
  Bytes p = u32((uint32_t)img.size());
  uint8_t digest[SHA256_LEN];
  kv4psha::sha256(img.data(), img.size(), digest);
  p.insert(p.end(), digest, digest + SHA256_LEN);
  return p;
}

// Sends the whole image over the USB session (always authorized), chunk by chunk.
static uint8_t sendImage(const Bytes &img, size_t chunk = OTA_MAX_CHUNK) {
  hostSend(usb, usbParser, otaFrame(OTA_OP_BEGIN, beginPayload(img)));
  std::vector<Bytes> r = otaReplies(usb);
  if (r.empty() || r[0][1] != OTA_STATUS_OK) return r.empty() ? 0xFF : r[0][1];
  for (size_t off = 0; off < img.size(); off += chunk) {
    size_t n = std::min(chunk, img.size() - off);
    Bytes d = u32((uint32_t)off);
    d.insert(d.end(), img.begin() + off, img.begin() + off + n);
    hostSend(usb, usbParser, otaFrame(OTA_OP_DATA, d));
    r = otaReplies(usb);
    if (r[0][1] != OTA_STATUS_OK) return r[0][1];
    TEST_ASSERT_EQUAL_UINT32(off + n, otaReadU32(r[0].data() + 2));
  }
  hostSend(usb, usbParser, otaFrame(OTA_OP_FINISH));
  r = otaReplies(usb);
  return r[0][1];
}

static void test_query_reports_chunk_and_slot() {
  hostSend(usb, usbParser, otaFrame(OTA_OP_QUERY));
  std::vector<Bytes> r = otaReplies(usb);
  TEST_ASSERT_EQUAL_UINT32(1, r.size());
  TEST_ASSERT_EQUAL_UINT8(OTA_OP_QUERY, r[0][0]);
  TEST_ASSERT_EQUAL_UINT8(OTA_STATUS_OK, r[0][1]);
  TEST_ASSERT_EQUAL_UINT32(OTA_MAX_CHUNK, r[0][2] | (r[0][3] << 8));
  TEST_ASSERT_EQUAL_UINT32(0x1E0000, otaReadU32(r[0].data() + 4));
}

static void test_full_update_writes_verifies_and_restarts() {
  Bytes img = fakeImage(5000);
  TEST_ASSERT_EQUAL_UINT8(OTA_STATUS_OK, sendImage(img));
  TEST_ASSERT_TRUE(otaFlashImage == img);
  TEST_ASSERT_TRUE(otaFlashBootSwitched);
  TEST_ASSERT_TRUE(otaNativeBoot.pending);
  TEST_ASSERT_FALSE(otaRestartRequested);
  nativeMillis() += OTA_RESTART_DELAY_MS;
  otaLoop();
  TEST_ASSERT_TRUE(otaRestartRequested);
}

static void test_bluetooth_classic_is_not_authorized() {
  hostSend(bt, btParser, otaFrame(OTA_OP_BEGIN, beginPayload(fakeImage(1000))));
  std::vector<Bytes> r = otaReplies(bt);
  TEST_ASSERT_EQUAL_UINT8(OTA_STATUS_NOT_AUTHORIZED, r[0][1]);
  TEST_ASSERT_FALSE(ota.active);
}

static void test_unpaired_ble_is_not_authorized() {
  blePairingConnected();
  hostSend(ble, bleParser, otaFrame(OTA_OP_QUERY));
  TEST_ASSERT_EQUAL_UINT8(OTA_STATUS_NOT_AUTHORIZED, otaReplies(ble)[0][1]);
}

static void test_paired_ble_is_authorized() {
  // A bonded phone: pairing (or re-encryption with its bond) completed on this link.
  blePairingConnected();
  blePairingAuthComplete(true);
  hostSend(ble, bleParser, otaFrame(OTA_OP_QUERY));
  TEST_ASSERT_EQUAL_UINT8(OTA_STATUS_OK, otaReplies(ble)[0][1]);
  // Once the link drops, the same session is no longer trusted.
  blePairingDisconnected();
  blePairingConnected();
  hostSend(ble, bleParser, otaFrame(OTA_OP_QUERY));
  TEST_ASSERT_EQUAL_UINT8(OTA_STATUS_NOT_AUTHORIZED, otaReplies(ble)[0][1]);
}

static void test_wrong_hash_is_refused_and_boot_not_switched() {
  Bytes img = fakeImage(3000);
  Bytes p = beginPayload(img);
  p[10] ^= 1;
  hostSend(usb, usbParser, otaFrame(OTA_OP_BEGIN, p));
  otaReplies(usb);
  for (size_t off = 0; off < img.size(); off += 1000) {
    Bytes d = u32((uint32_t)off);
    d.insert(d.end(), img.begin() + off, img.begin() + off + 1000);
    hostSend(usb, usbParser, otaFrame(OTA_OP_DATA, d));
  }
  otaReplies(usb);
  hostSend(usb, usbParser, otaFrame(OTA_OP_FINISH));
  TEST_ASSERT_EQUAL_UINT8(OTA_STATUS_VERIFY_FAILED, otaReplies(usb)[0][1]);
  TEST_ASSERT_FALSE(otaFlashBootSwitched);
  TEST_ASSERT_FALSE(otaNativeBoot.pending);
}

static void test_not_an_app_image_is_refused() {
  Bytes img = fakeImage(2000);
  img[0] = 0x00;
  TEST_ASSERT_EQUAL_UINT8(OTA_STATUS_VERIFY_FAILED, sendImage(img));
  TEST_ASSERT_FALSE(ota.active);
}

static void test_out_of_order_chunk_reports_next_offset() {
  Bytes img = fakeImage(3000);
  hostSend(usb, usbParser, otaFrame(OTA_OP_BEGIN, beginPayload(img)));
  otaReplies(usb);
  Bytes d = u32(1000);
  d.insert(d.end(), img.begin() + 1000, img.begin() + 2000);
  hostSend(usb, usbParser, otaFrame(OTA_OP_DATA, d));
  std::vector<Bytes> r = otaReplies(usb);
  TEST_ASSERT_EQUAL_UINT8(OTA_STATUS_OUT_OF_ORDER, r[0][1]);
  TEST_ASSERT_EQUAL_UINT32(0, otaReadU32(r[0].data() + 2));
  TEST_ASSERT_TRUE(ota.active);
}

static void test_too_large_and_busy_and_transmitting() {
  Bytes p = u32(0x1E0001);
  p.insert(p.end(), SHA256_LEN, 0);
  hostSend(usb, usbParser, otaFrame(OTA_OP_BEGIN, p));
  TEST_ASSERT_EQUAL_UINT8(OTA_STATUS_TOO_LARGE, otaReplies(usb)[0][1]);

  otaTransmitting = []() { return true; };
  hostSend(usb, usbParser, otaFrame(OTA_OP_BEGIN, beginPayload(fakeImage(1000))));
  TEST_ASSERT_EQUAL_UINT8(OTA_STATUS_BUSY, otaReplies(usb)[0][1]);
  otaTransmitting = nullptr;
}

static void test_flash_error_and_idle_timeout_abort() {
  otaFlashFailWrite = true;
  TEST_ASSERT_EQUAL_UINT8(OTA_STATUS_FLASH_ERROR, sendImage(fakeImage(2000)));
  TEST_ASSERT_FALSE(ota.active);
  otaFlashFailWrite = false;

  hostSend(usb, usbParser, otaFrame(OTA_OP_BEGIN, beginPayload(fakeImage(2000))));
  otaReplies(usb);
  TEST_ASSERT_TRUE(ota.active);
  nativeMillis() += OTA_IDLE_TIMEOUT_MS + 1;
  otaLoop();
  TEST_ASSERT_FALSE(ota.active);
  TEST_ASSERT_EQUAL_UINT8(OTA_STATUS_TIMEOUT, otaReplies(usb)[0][1]);
}

static void test_disconnect_drops_unfinished_update() {
  hostSend(usb, usbParser, otaFrame(OTA_OP_BEGIN, beginPayload(fakeImage(2000))));
  otaReplies(usb);
  otaSessionClosed(protocolUsbSession);
  TEST_ASSERT_FALSE(ota.active);
}

static void test_crashing_new_image_rolls_back_after_three_boots() {
  otaNativeBoot = {true, 0, false};
  for (int boot = 1; boot <= OTA_MAX_BOOT_ATTEMPTS; boot++) {
    otaBootCheck();  // boots that crash before 30 s
    TEST_ASSERT_TRUE(otaBootPending);
    TEST_ASSERT_FALSE(otaNativeBoot.rolledBack);
  }
  otaBootCheck();
  TEST_ASSERT_TRUE(otaNativeBoot.rolledBack);
  TEST_ASSERT_TRUE(otaRestartRequested);
  TEST_ASSERT_FALSE(otaNativeBoot.pending);
}

static void test_healthy_new_image_is_kept() {
  otaNativeBoot = {true, 0, false};
  otaBootCheck();
  nativeMillis() = OTA_HEALTHY_AFTER_MS + 1;
  otaLoop();
  TEST_ASSERT_FALSE(otaNativeBoot.pending);
  TEST_ASSERT_FALSE(otaBootPending);
  otaBootCheck();  // next boot is normal
  TEST_ASSERT_FALSE(otaNativeBoot.rolledBack);
}

static int runOtaTests() {
  UNITY_BEGIN();
  RUN_TEST(test_query_reports_chunk_and_slot);
  RUN_TEST(test_full_update_writes_verifies_and_restarts);
  RUN_TEST(test_bluetooth_classic_is_not_authorized);
  RUN_TEST(test_unpaired_ble_is_not_authorized);
  RUN_TEST(test_paired_ble_is_authorized);
  RUN_TEST(test_wrong_hash_is_refused_and_boot_not_switched);
  RUN_TEST(test_not_an_app_image_is_refused);
  RUN_TEST(test_out_of_order_chunk_reports_next_offset);
  RUN_TEST(test_too_large_and_busy_and_transmitting);
  RUN_TEST(test_flash_error_and_idle_timeout_abort);
  RUN_TEST(test_disconnect_drops_unfinished_update);
  RUN_TEST(test_crashing_new_image_rolls_back_after_three_boots);
  RUN_TEST(test_healthy_new_image_is_kept);
  return UNITY_END();
}

#ifdef PIO_NATIVE_TEST
int main(int, char **) {
  return runOtaTests();
}
#else
void setup() {
  runOtaTests();
}

void loop() {}
#endif
