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
#pragma once

#include "sha256.h"

// Firmware updates over the protocol link (Bluetooth or USB). Included by protocol.h.
//
// Only a trusted session may update: USB, or BLE from a phone bonded with the
// radio (see blePairing.h), so nobody in Bluetooth range can push firmware. The
// image goes into the inactive app slot of the min_spiffs partition table
// (1.875 MB) while the radio keeps running; its SHA-256 and ESP32 image header
// are checked before the radio switches to it. If the new firmware keeps
// crashing before it has run for 30 s, the radio switches back to the old one
// after 3 tries (a software rollback, so it works with any bootloader).
//
//   host   -> COMMAND_HOST_OTA QUERY  []
//   device -> COMMAND_OTA      QUERY  status, maxChunk(u16), slotSize(u32)
//   host   -> COMMAND_HOST_OTA BEGIN  size(u32), sha256[32]
//   device -> COMMAND_OTA      BEGIN  status
//   host   -> COMMAND_HOST_OTA DATA   offset(u32), bytes...    (in order; one at a time)
//   device -> COMMAND_OTA      DATA   status, nextOffset(u32)
//   host   -> COMMAND_HOST_OTA FINISH []
//   device -> COMMAND_OTA      FINISH status                   (OK: restarts in 1 s)
//   host   -> COMMAND_HOST_OTA ABORT  []
// All integers little-endian.

static constexpr uint8_t OTA_OP_QUERY = 0;
static constexpr uint8_t OTA_OP_BEGIN = 1;
static constexpr uint8_t OTA_OP_DATA = 2;
static constexpr uint8_t OTA_OP_FINISH = 3;
static constexpr uint8_t OTA_OP_ABORT = 4;

static constexpr uint8_t OTA_STATUS_OK = 0;
static constexpr uint8_t OTA_STATUS_NOT_AUTHORIZED = 1;  // unpaired Bluetooth: pair first
static constexpr uint8_t OTA_STATUS_BUSY = 2;            // another session is updating, or transmitting
static constexpr uint8_t OTA_STATUS_BAD_REQUEST = 3;
static constexpr uint8_t OTA_STATUS_TOO_LARGE = 4;
static constexpr uint8_t OTA_STATUS_OUT_OF_ORDER = 5;    // resend from nextOffset
static constexpr uint8_t OTA_STATUS_FLASH_ERROR = 6;
static constexpr uint8_t OTA_STATUS_VERIFY_FAILED = 7;   // hash mismatch or not an ESP32 app image
static constexpr uint8_t OTA_STATUS_TIMEOUT = 8;

static constexpr uint16_t OTA_MAX_CHUNK = 1024;
static constexpr uint32_t OTA_IDLE_TIMEOUT_MS = 30000;
static constexpr uint32_t OTA_RESTART_DELAY_MS = 1000;
static constexpr uint32_t OTA_HEALTHY_AFTER_MS = 30000;
static constexpr uint8_t OTA_MAX_BOOT_ATTEMPTS = 3;

// ---- Flash backend: esp_ota_* on the radio, memory in native tests ----

#if defined(PIO_NATIVE_TEST)
#include <vector>
std::vector<uint8_t> otaFlashImage;  // what was written to the inactive slot
uint32_t otaFlashSlotSize = 0x1E0000;
bool otaFlashFailWrite = false;
bool otaFlashBootSwitched = false;
bool otaRestartRequested = false;
struct OtaBootRecord { bool pending; uint8_t attempts; bool rolledBack; } otaNativeBoot = {false, 0, false};

inline uint32_t otaSlotSize() { return otaFlashSlotSize; }
inline bool otaFlashBegin(uint32_t size) {
  if (size > otaFlashSlotSize) return false;
  otaFlashImage.clear();
  otaFlashBootSwitched = false;
  return true;
}
inline bool otaFlashWrite(const uint8_t *data, size_t len) {
  if (otaFlashFailWrite) return false;
  otaFlashImage.insert(otaFlashImage.end(), data, data + len);
  return true;
}
inline bool otaFlashFinish() { return otaFlashBootSwitched = true; }
inline void otaFlashAbort() { otaFlashImage.clear(); }
inline void otaRestart() { otaRestartRequested = true; }
inline void otaSavePending(bool pending, uint8_t attempts) {
  otaNativeBoot.pending = pending;
  otaNativeBoot.attempts = attempts;
}
inline void otaLoadPending(bool &pending, uint8_t &attempts) {
  pending = otaNativeBoot.pending;
  attempts = otaNativeBoot.attempts;
}
inline bool otaRollBack() { return otaNativeBoot.rolledBack = true; }
inline void otaMarkValid() {}
#else
#include <Preferences.h>
#include <esp_ota_ops.h>
#include <esp_partition.h>

static esp_ota_handle_t otaHandle = 0;
static const esp_partition_t *otaTarget = nullptr;

inline uint32_t otaSlotSize() {
  const esp_partition_t *p = esp_ota_get_next_update_partition(nullptr);
  return p ? p->size : 0;
}
inline bool otaFlashBegin(uint32_t size) {
  otaTarget = esp_ota_get_next_update_partition(nullptr);
  if (otaTarget == nullptr || size > otaTarget->size) return false;
  // Sequential writes erase each sector as it's reached, so nothing blocks for seconds.
  return esp_ota_begin(otaTarget, OTA_WITH_SEQUENTIAL_WRITES, &otaHandle) == ESP_OK;
}
inline bool otaFlashWrite(const uint8_t *data, size_t len) {
  return esp_ota_write(otaHandle, data, len) == ESP_OK;
}
inline bool otaFlashFinish() {
  // esp_ota_end checks the image (header, segments, checksum) before it can boot.
  return esp_ota_end(otaHandle) == ESP_OK && esp_ota_set_boot_partition(otaTarget) == ESP_OK;
}
inline void otaFlashAbort() {
  esp_ota_abort(otaHandle);
  otaHandle = 0;
}
inline void otaRestart() { esp_restart(); }

// Boot record for the software rollback: is a new image on probation, how many
// times has it booted, and which slot did it replace.
inline void otaSavePending(bool pending, uint8_t attempts) {
  Preferences prefs;
  if (!prefs.begin("kv4p-ota", false)) return;
  prefs.putBool("pending", pending);
  prefs.putUChar("attempts", attempts);
  if (pending && attempts == 0) {
    const esp_partition_t *running = esp_ota_get_running_partition();
    prefs.putString("previous", running ? running->label : "");
  }
  prefs.end();
}
inline void otaLoadPending(bool &pending, uint8_t &attempts) {
  Preferences prefs;
  pending = false;
  attempts = 0;
  if (!prefs.begin("kv4p-ota", true)) return;
  pending = prefs.getBool("pending", false);
  attempts = prefs.getUChar("attempts", 0);
  prefs.end();
}
inline bool otaRollBack() {
  Preferences prefs;
  String label;
  if (prefs.begin("kv4p-ota", true)) {
    label = prefs.getString("previous", "");
    prefs.end();
  }
  const esp_partition_t *previous = label.length() == 0 ? nullptr
    : esp_partition_find_first(ESP_PARTITION_TYPE_APP, ESP_PARTITION_SUBTYPE_ANY, label.c_str());
  return previous != nullptr && esp_ota_set_boot_partition(previous) == ESP_OK;
}
inline void otaMarkValid() {
  // Only does something if the bootloader was built with rollback support.
  esp_ota_mark_app_valid_cancel_rollback();
}
#endif

// ---- Update state ----

struct OtaState {
  ProtocolSession *session;
  bool active;
  uint32_t size;
  uint32_t written;
  uint8_t expectedSha[kv4psha::SHA256_LEN];
  kv4psha::Sha256 hash;
  uint32_t lastActivityMs;
  uint32_t restartAtMs;
  bool restartScheduled;
};

OtaState ota = {nullptr, false, 0, 0, {0}, {}, 0, 0, false};
bool otaBootPending = false;  // this boot is a new image on probation
// Set in setup(): true while the radio is transmitting (updates wait for that to end).
bool (*otaTransmitting)() = nullptr;

inline void otaReply(ProtocolSession &session, uint8_t op, const uint8_t *data, size_t len) {
  if (session.stream == nullptr) return;
  uint8_t buf[1 + 8];
  buf[0] = op;
  memcpy(buf + 1, data, len);
  sendKv4pVendorFrame(*session.stream, COMMAND_OTA, buf, 1 + len);
}

inline void otaStatus(ProtocolSession &session, uint8_t op, uint8_t status) {
  otaReply(session, op, &status, 1);
}

inline void otaDataReply(ProtocolSession &session, uint8_t status, uint32_t next) {
  uint8_t r[5] = {status, (uint8_t)next, (uint8_t)(next >> 8), (uint8_t)(next >> 16), (uint8_t)(next >> 24)};
  otaReply(session, OTA_OP_DATA, r, sizeof(r));
}

inline uint32_t otaReadU32(const uint8_t *p) {
  return (uint32_t)p[0] | ((uint32_t)p[1] << 8) | ((uint32_t)p[2] << 16) | ((uint32_t)p[3] << 24);
}

inline void otaReset() {
  if (ota.active) otaFlashAbort();
  bool restartScheduled = ota.restartScheduled;
  uint32_t restartAt = ota.restartAtMs;
  ota = {nullptr, false, 0, 0, {0}, {}, 0, restartAt, restartScheduled};
}

inline bool otaAuthorized(ProtocolSession &session) {
  return protocolSessionTrusted(session);
}

inline void otaBegin(ProtocolSession &session, const uint8_t *data, size_t len) {
  if (len != 4 + kv4psha::SHA256_LEN) {
    otaStatus(session, OTA_OP_BEGIN, OTA_STATUS_BAD_REQUEST);
    return;
  }
  if (ota.active && ota.session != &session) {
    otaStatus(session, OTA_OP_BEGIN, OTA_STATUS_BUSY);
    return;
  }
  if (otaTransmitting != nullptr && otaTransmitting()) {
    otaStatus(session, OTA_OP_BEGIN, OTA_STATUS_BUSY);
    return;
  }
  otaReset();
  uint32_t size = otaReadU32(data);
  if (size < 256 || size > otaSlotSize()) {
    otaStatus(session, OTA_OP_BEGIN, size < 256 ? OTA_STATUS_BAD_REQUEST : OTA_STATUS_TOO_LARGE);
    return;
  }
  kv4psha::sha256Begin(ota.hash);
  if (!otaFlashBegin(size)) {
    otaReset();
    otaStatus(session, OTA_OP_BEGIN, OTA_STATUS_FLASH_ERROR);
    return;
  }
  ota.session = &session;
  ota.active = true;
  ota.size = size;
  memcpy(ota.expectedSha, data + 4, kv4psha::SHA256_LEN);
  ota.lastActivityMs = millis();
  otaStatus(session, OTA_OP_BEGIN, OTA_STATUS_OK);
}

// An ESP32 app image starts with 0xE9 and carries esp_app_desc_t (magic
// 0xABCD5432) right after the first segment header, at offset 32.
inline bool otaLooksLikeAppImage(const uint8_t *first, size_t len) {
  return len >= 36 && first[0] == 0xE9
    && first[32] == 0x32 && first[33] == 0x54 && first[34] == 0xCD && first[35] == 0xAB;
}

inline void otaData(ProtocolSession &session, const uint8_t *data, size_t len) {
  if (!ota.active || ota.session != &session || len < 5) {
    otaDataReply(session, OTA_STATUS_BAD_REQUEST, 0);
    return;
  }
  uint32_t offset = otaReadU32(data);
  const uint8_t *chunk = data + 4;
  size_t chunkLen = len - 4;
  if (offset != ota.written) {
    otaDataReply(session, OTA_STATUS_OUT_OF_ORDER, ota.written);
    return;
  }
  if (chunkLen > OTA_MAX_CHUNK || ota.written + chunkLen > ota.size) {
    otaDataReply(session, OTA_STATUS_BAD_REQUEST, ota.written);
    return;
  }
  if (offset == 0 && !otaLooksLikeAppImage(chunk, chunkLen)) {
    otaReset();
    otaDataReply(session, OTA_STATUS_VERIFY_FAILED, 0);
    return;
  }
  if (!otaFlashWrite(chunk, chunkLen)) {
    otaReset();
    otaDataReply(session, OTA_STATUS_FLASH_ERROR, 0);
    return;
  }
  kv4psha::sha256Update(ota.hash, chunk, chunkLen);
  ota.written += chunkLen;
  ota.lastActivityMs = millis();
  otaDataReply(session, OTA_STATUS_OK, ota.written);
}

inline void otaFinish(ProtocolSession &session) {
  if (!ota.active || ota.session != &session || ota.written != ota.size) {
    otaStatus(session, OTA_OP_FINISH, OTA_STATUS_BAD_REQUEST);
    return;
  }
  uint8_t digest[kv4psha::SHA256_LEN];
  kv4psha::sha256Finish(ota.hash, digest);
  if (memcmp(digest, ota.expectedSha, sizeof(digest)) != 0) {
    otaReset();
    otaStatus(session, OTA_OP_FINISH, OTA_STATUS_VERIFY_FAILED);
    return;
  }
  ota.active = false;  // the flash handle is consumed by finish either way
  if (!otaFlashFinish()) {
    otaReset();
    otaStatus(session, OTA_OP_FINISH, OTA_STATUS_VERIFY_FAILED);
    return;
  }
  otaSavePending(true, 0);  // the new image is on probation until it runs for 30 s
  otaReset();
  ota.restartScheduled = true;
  ota.restartAtMs = millis() + OTA_RESTART_DELAY_MS;
  otaStatus(session, OTA_OP_FINISH, OTA_STATUS_OK);
}

inline void otaHandleCommand(ProtocolSession &session, const uint8_t *params, size_t len) {
  if (session.stream == nullptr || len < 1) return;
  uint8_t op = params[0];
  if (!otaAuthorized(session)) {
    if (op == OTA_OP_DATA) {
      otaDataReply(session, OTA_STATUS_NOT_AUTHORIZED, 0);
    } else if (op != OTA_OP_ABORT) {
      otaStatus(session, op, OTA_STATUS_NOT_AUTHORIZED);
    }
    return;
  }
  const uint8_t *data = params + 1;
  size_t dataLen = len - 1;
  switch (op) {
    case OTA_OP_QUERY: {
      uint32_t slot = otaSlotSize();
      uint8_t r[7] = {OTA_STATUS_OK, (uint8_t)OTA_MAX_CHUNK, (uint8_t)(OTA_MAX_CHUNK >> 8),
                      (uint8_t)slot, (uint8_t)(slot >> 8), (uint8_t)(slot >> 16), (uint8_t)(slot >> 24)};
      otaReply(session, OTA_OP_QUERY, r, sizeof(r));
      break;
    }
    case OTA_OP_BEGIN: otaBegin(session, data, dataLen); break;
    case OTA_OP_DATA: otaData(session, data, dataLen); break;
    case OTA_OP_FINISH: otaFinish(session); break;
    case OTA_OP_ABORT:
      if (ota.session == &session) otaReset();
      break;
    default: break;
  }
}

// The session's transport went away: an unfinished update is dropped.
inline void otaSessionClosed(ProtocolSession &session) {
  if (ota.session == &session) otaReset();
}

// Call once early in setup(): counts boots of a new image and rolls back a crashing one.
inline void otaBootCheck() {
  uint8_t attempts = 0;
  otaLoadPending(otaBootPending, attempts);
  if (!otaBootPending) return;
  attempts++;
  if (attempts > OTA_MAX_BOOT_ATTEMPTS) {
    otaSavePending(false, 0);
    otaBootPending = false;
    if (otaRollBack()) otaRestart();
    return;
  }
  otaSavePending(true, attempts);
}

inline void otaLoop() {
  uint32_t now = millis();
  if (ota.active && now - ota.lastActivityMs > OTA_IDLE_TIMEOUT_MS) {
    ProtocolSession *session = ota.session;
    otaReset();
    if (session != nullptr) otaStatus(*session, OTA_OP_DATA, OTA_STATUS_TIMEOUT);
  }
  if (ota.restartScheduled && (int32_t)(now - ota.restartAtMs) >= 0) {
    ota.restartScheduled = false;
    otaRestart();
  }
  if (otaBootPending && now > OTA_HEALTHY_AFTER_MS) {
    otaBootPending = false;
    otaSavePending(false, 0);
    otaMarkValid();
  }
}
