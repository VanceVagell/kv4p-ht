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

#include <Arduino.h>
#include <type_traits>
#include "globals.h"
#include "blePairing.h"

#define REQUIRE_TRIVIALLY_COPYABLE(T) static_assert(std::is_trivially_copyable<T>::value, #T " must be trivially copyable!")

// KV4P KISS transport. Standard KISS DATA frames carry AX.25 packets.
// kv4p-specific commands are carried in KISS SETHARDWARE vendor frames:
// FEND 0x06 "KV4P" 0x01 <kv4pCommand> <payload...> FEND.
static constexpr uint8_t KISS_FEND = 0xC0;
static constexpr uint8_t KISS_FESC = 0xDB;
static constexpr uint8_t KISS_TFEND = 0xDC;
static constexpr uint8_t KISS_TFESC = 0xDD;
static constexpr uint8_t KISS_CMD_DATA = 0x00;
static constexpr uint8_t KISS_CMD_TXDELAY = 0x01;
static constexpr uint8_t KISS_CMD_PERSIST = 0x02;
static constexpr uint8_t KISS_CMD_SLOTTIME = 0x03;
static constexpr uint8_t KISS_CMD_SETHARDWARE = 0x06;
static constexpr uint8_t KISS_PORT_0 = 0x00;
static constexpr uint8_t KV4P_PROTOCOL_VERSION = 0x01;
static constexpr size_t KV4P_VENDOR_HEADER_LEN = 6; // "KV4P" + version + kv4pCommand
static constexpr size_t KISS_MAX_FRAME_SIZE = PROTO_MTU + 1 + KV4P_VENDOR_HEADER_LEN;
static constexpr uint8_t KV4P_VENDOR_PREFIX[] = {'K', 'V', '4', 'P'};

// Incoming commands (Android -> ESP32)
enum RcvCommand {
  COMMAND_RCV_UNKNOWN    = 0x00,
  COMMAND_HOST_TX_AUDIO  = 0x0C, // [COMMAND_HOST_TX_AUDIO(uint8_t[])]
  COMMAND_HOST_DESIRED_STATE = 0x0D, // [COMMAND_HOST_DESIRED_STATE(HostDesiredState)]
  COMMAND_HOST_TX_DIGITAL = 0x0E, // [COMMAND_HOST_TX_DIGITAL(7-byte Codec2 1300 frame)]
  COMMAND_HOST_TX_AX25 = 0x0F, // [float freqTx, uint8 bw, uint8 ctcssTx, AX.25 bytes]
  COMMAND_HOST_SECURITY = 0x10, // [op, ...] pairing settings (see blePairing.h)
  COMMAND_HOST_OTA = 0x11, // [op, ...] firmware update; trusted sessions only (see otaUpdate.h)
};

// Outgoing commands (ESP32 -> Android)
enum SndCommand {
  COMMAND_SND_UNKNOWN    = 0x00,
  COMMAND_DEBUG_INFO     = 0x01, // [COMMAND_DEBUG_INFO(char[])]
  COMMAND_DEBUG_ERROR    = 0x02, // [COMMAND_DEBUG_ERROR(char[])]
  COMMAND_DEBUG_WARN     = 0x03, // [COMMAND_DEBUG_WARN(char[])]
  COMMAND_DEBUG_DEBUG    = 0x04, // [COMMAND_DEBUG_DEBUG(char[])]
  COMMAND_DEBUG_TRACE    = 0x05, // [COMMAND_DEBUG_TRACE(char[])]
  COMMAND_HELLO          = 0x06, // [COMMAND_HELLO(Hello)]
  COMMAND_RX_AUDIO       = 0x0C, // [COMMAND_RX_AUDIO(int8_t[])]
  COMMAND_WINDOW_UPDATE  = 0x09,
  COMMAND_DEVICE_STATE   = 0x0B, // [COMMAND_DEVICE_STATE(DeviceState)]
  COMMAND_RX_DIGITAL     = 0x0E, // [COMMAND_RX_DIGITAL(7-byte Codec2 1300 frame)]
  COMMAND_SECURITY       = 0x10, // [op, status, flags, bondCount] (see blePairing.h)
  COMMAND_OTA            = 0x11, // [op, status, ...] firmware update replies (see otaUpdate.h)
};

// COMMAND_HELLO parameters: Version + initial DeviceState + device name
struct [[gnu::packed]] Version {
  uint16_t     ver;
  char         radioModuleStatus;
  uint32_t     windowSize;
  RfModuleType rfModuleType;
  float        minRadioFreq;
  float        maxRadioFreq;
  uint8_t      features; 
};
REQUIRE_TRIVIALLY_COPYABLE(Version);
#define FEATURE_HAS_HL      (1 << 0)
#define FEATURE_HAS_PHY_PTT (1 << 1)
#define FEATURE_HAS_ESP32_AFSK (1 << 2)
#define FEATURE_HAS_FREEDV_2400B (1 << 3)
#define FEATURE_HAS_BLE_PAIRING (1 << 4)  // COMMAND_HOST_SECURITY and COMMAND_HOST_OTA
#define FEATURE_HAS_NVS_STATUS (1 << 5)
#define FEATURE_NVS_MISSING    (1 << 6)

inline uint8_t nvsStatusFeatureBits(bool nvsMissing) {
  return FEATURE_HAS_NVS_STATUS | (nvsMissing ? FEATURE_NVS_MISSING : 0);
}

#define HOST_STATE_RADIO_CONFIG_VALID (1 << 0)
#define HOST_STATE_PTT_REQUESTED      (1 << 1)
#define HOST_STATE_RX_AUDIO_OPEN      (1 << 2)
#define HOST_STATE_HIGH_POWER         (1 << 3)
#define HOST_STATE_RSSI_ENABLED       (1 << 4)
#define HOST_STATE_FILTER_PRE         (1 << 5)
#define HOST_STATE_FILTER_HIGH        (1 << 6)
#define HOST_STATE_FILTER_LOW         (1 << 7)
#define HOST_STATE_TX_ALLOWED         (1 << 11)
#define HOST_STATE_ENABLE_STATUS_REPORTS (1 << 12)
#define HOST_STATE_FREEDV_2400B       (1 << 13)
#define HOST_STATE_SQ_OPEN_OVERRIDE   (1 << 15)

#define DEVICE_STATE_RADIO_CONFIG_VALID HOST_STATE_RADIO_CONFIG_VALID
#define DEVICE_STATE_PTT_REQUESTED      HOST_STATE_PTT_REQUESTED
#define DEVICE_STATE_RX_AUDIO_OPEN      HOST_STATE_RX_AUDIO_OPEN
#define DEVICE_STATE_HIGH_POWER         HOST_STATE_HIGH_POWER
#define DEVICE_STATE_RSSI_ENABLED       HOST_STATE_RSSI_ENABLED
#define DEVICE_STATE_FILTER_PRE         HOST_STATE_FILTER_PRE
#define DEVICE_STATE_FILTER_HIGH        HOST_STATE_FILTER_HIGH
#define DEVICE_STATE_FILTER_LOW         HOST_STATE_FILTER_LOW
#define DEVICE_STATE_TX_ALLOWED         HOST_STATE_TX_ALLOWED
#define DEVICE_STATE_ENABLE_STATUS_REPORTS HOST_STATE_ENABLE_STATUS_REPORTS
#define DEVICE_STATE_PHYS_PTT_DOWN      (1 << 8)
#define DEVICE_STATE_TX_ACTIVE          (1 << 9)
#define DEVICE_STATE_SQUELCHED          (1 << 10)
#define DEVICE_STATE_PHYS_PTT2_DOWN     (1 << 14)
#define DEVICE_STATE_SQ_OPEN_OVERRIDE   HOST_STATE_SQ_OPEN_OVERRIDE

static constexpr uint16_t HOST_STATE_SESSION_FLAG_MASK =
  HOST_STATE_RX_AUDIO_OPEN
  | HOST_STATE_ENABLE_STATUS_REPORTS
  | HOST_STATE_SQ_OPEN_OVERRIDE;

static constexpr uint16_t HOST_STATE_GLOBAL_FLAG_MASK =
  HOST_STATE_RADIO_CONFIG_VALID
  | HOST_STATE_PTT_REQUESTED
  | HOST_STATE_HIGH_POWER
  | HOST_STATE_RSSI_ENABLED
  | HOST_STATE_FILTER_PRE
  | HOST_STATE_FILTER_HIGH
  | HOST_STATE_FILTER_LOW
  | HOST_STATE_TX_ALLOWED
  | HOST_STATE_FREEDV_2400B;

struct ProtocolSession {
  Stream *stream;
  bool connected;
  uint16_t flags;
  size_t windowSize;
  // Latched when any complete KISS frame arrives from this session's host. The
  // firmware uses this to detect that a USB host is actively connected (which
  // is not otherwise observable on UART-bridged boards).
  bool hostActivitySeen;
};

bool protocolSessionConnected(const ProtocolSession &session) {
  return session.stream != nullptr && session.connected;
}

ProtocolSession protocolUsbSession = {
  .stream = &Serial,
  .connected = true,
  .flags = 0,
  .windowSize = 0,
};
ProtocolSession protocolBtSession = {
  .stream = nullptr,
  .connected = false,
  .flags = 0,
  .windowSize = 0,
};
ProtocolSession protocolBleSession = {
  .stream = nullptr,
  .connected = false,
  .flags = 0,
  .windowSize = 0,
};

bool protocolHasBtSession() {
  return protocolSessionConnected(protocolBtSession);
}

bool protocolHasBleSession() {
  return protocolSessionConnected(protocolBleSession);
}

ProtocolSession *protocolSessionForStream(const Stream &out) {
  if (protocolUsbSession.stream != nullptr && &out == protocolUsbSession.stream) return &protocolUsbSession;
  if (protocolBtSession.stream != nullptr && &out == protocolBtSession.stream) return &protocolBtSession;
  if (protocolBleSession.stream != nullptr && &out == protocolBleSession.stream) return &protocolBleSession;
  return nullptr;
}

// USB needs physical access, so it is always trusted. BLE is trusted once the
// link is bonded and encrypted (blePairing.h). Bluetooth Classic never is.
bool protocolSessionTrusted(const ProtocolSession &session) {
  if (&session == &protocolUsbSession) return true;
  if (&session == &protocolBleSession) return blePairingLinkTrusted();
  return false;
}

// With "require pairing" on, untrusted Bluetooth sessions may only see a
// redacted HELLO and ask for the security status.
bool protocolSessionBlocked(const ProtocolSession &session) {
  return blePairing.requirePairing && !protocolSessionTrusted(session);
}

bool protocolAnySessionFlag(uint16_t flag) {
  return (protocolSessionConnected(protocolUsbSession) && (protocolUsbSession.flags & flag))
    || (protocolHasBtSession() && (protocolBtSession.flags & flag))
    || (protocolHasBleSession() && (protocolBleSession.flags & flag));
}

enum DeviceMode : uint8_t {
  DEVICE_MODE_TX = 0,
  DEVICE_MODE_RX = 1,
  DEVICE_MODE_STOPPED = 2,
};

enum DeviceStateError : uint8_t {
  DEVICE_STATE_ERROR_NONE = 0,
  DEVICE_STATE_ERROR_RADIO_CONFIG_FAILED = 1,
  DEVICE_STATE_ERROR_FILTERS_FAILED = 2,
  // Sent in a redacted HELLO to a Bluetooth session that must pair first.
  DEVICE_STATE_ERROR_PAIRING_REQUIRED = 3,
};

struct [[gnu::packed]] HostDesiredState {
  uint32_t sequence;
  int32_t memoryId;
  uint16_t flags;
  uint8_t bw;
  float freq_tx;
  float freq_rx;
  uint8_t ctcss_tx;
  uint8_t squelch;
  uint8_t ctcss_rx;
};
REQUIRE_TRIVIALLY_COPYABLE(HostDesiredState);

struct [[gnu::packed]] DeviceState {
  uint32_t appliedSequence;
  int32_t memoryId;
  uint16_t flags;
  uint8_t bw;
  float freq_tx;
  float freq_rx;
  uint8_t ctcss_tx;
  uint8_t squelch;
  uint8_t ctcss_rx;
  char radioModuleStatus;
  uint8_t mode;
  uint8_t lastError;
  uint8_t latestRssi;
};
REQUIRE_TRIVIALLY_COPYABLE(DeviceState);

struct [[gnu::packed]] Hello {
  Version version;
  DeviceState deviceState;
};
REQUIRE_TRIVIALLY_COPYABLE(Hello);

// COMMAND_WINDOW_ACK parameters
struct [[gnu::packed]] WindowUpdate {
  uint32_t size;
};
REQUIRE_TRIVIALLY_COPYABLE(WindowUpdate);

class KissBufferedWriter {
public:
  explicit KissBufferedWriter(Stream &out) : _out(out), _used(0) {}

  void begin(uint8_t command) {
    put(KISS_FEND);
    put(command);
  }

  void writeEscaped(uint8_t b) {
    if (b == KISS_FEND) {
      put(KISS_FESC);
      put(KISS_TFEND);
    } else if (b == KISS_FESC) {
      put(KISS_FESC);
      put(KISS_TFESC);
    } else {
      put(b);
    }
  }

  void end() {
    put(KISS_FEND);
    flush();
  }

private:
  static constexpr size_t BUF_SIZE = 64;

  Stream &_out;
  uint8_t _buf[BUF_SIZE];
  size_t _used;

  void put(uint8_t b) {
    if (_used == BUF_SIZE) {
      flush();
    }
    _buf[_used++] = b;
  }

  void flush() {
    if (_used > 0) {
      _out.write(_buf, _used);
      _used = 0;
    }
  }
};

void sendKissFrame(Stream &out, uint8_t kissCommand, const uint8_t *payload, size_t len) {
  if (len > (PROTO_MTU + KV4P_VENDOR_HEADER_LEN)) {
    len = PROTO_MTU + KV4P_VENDOR_HEADER_LEN;
  }
  ProtocolSession *session = protocolSessionForStream(out);
  if (session != nullptr && protocolSessionBlocked(*session)) {
    return;  // received packets and radio data stay private until paired
  }
  KissBufferedWriter writer(out);
  writer.begin(kissCommand);
  for (size_t i = 0; i < len; i++) {
    writer.writeEscaped(payload[i]);
  }
  writer.end();
}

void inline sendKissFrame(uint8_t kissCommand, const uint8_t *payload, size_t len) {
  sendKissFrame(Serial, kissCommand, payload, len);
}

void inline sendKissDataFrame(Stream &out, const uint8_t *ax25, size_t len) {
  if (ax25 == NULL) {
    len = 0;
  }
  if (len > AX25_MAX_KISS_DATA_LEN) {
    len = AX25_MAX_KISS_DATA_LEN;
  }
  sendKissFrame(out, KISS_CMD_DATA, ax25, len);
}

void inline sendKissDataFrame(const uint8_t *ax25, size_t len) {
  sendKissDataFrame(Serial, ax25, len);
  if (protocolHasBtSession()) {
    sendKissDataFrame(*protocolBtSession.stream, ax25, len);
  }
  if (protocolHasBleSession()) {
    sendKissDataFrame(*protocolBleSession.stream, ax25, len);
  }
}

void sendKv4pVendorFrame(Stream &out, uint8_t kv4pCommand, const uint8_t *payload, size_t len) {
  if (payload == NULL) {
    len = 0;
  }
  if (len > PROTO_MTU) {
    len = PROTO_MTU;
  }
  ProtocolSession *session = protocolSessionForStream(out);
  if (session != nullptr && protocolSessionBlocked(*session)
      && kv4pCommand != COMMAND_HELLO && kv4pCommand != COMMAND_WINDOW_UPDATE
      && kv4pCommand != COMMAND_SECURITY) {
    return;
  }
  KissBufferedWriter writer(out);
  writer.begin(KISS_CMD_SETHARDWARE);
  for (size_t i = 0; i < sizeof(KV4P_VENDOR_PREFIX); i++) {
    writer.writeEscaped(KV4P_VENDOR_PREFIX[i]);
  }
  writer.writeEscaped(KV4P_PROTOCOL_VERSION);
  writer.writeEscaped(kv4pCommand);
  for (size_t i = 0; i < len; i++) {
    writer.writeEscaped(payload[i]);
  }
  writer.end();
}

void inline sendKv4pVendorFrame(uint8_t kv4pCommand, const uint8_t *payload, size_t len) {
  sendKv4pVendorFrame(Serial, kv4pCommand, payload, len);
  if (protocolHasBtSession()) {
    sendKv4pVendorFrame(*protocolBtSession.stream, kv4pCommand, payload, len);
  }
  if (protocolHasBleSession()) {
    sendKv4pVendorFrame(*protocolBleSession.stream, kv4pCommand, payload, len);
  }
}

void inline sendHello(Stream &out, uint16_t ver, char radioModuleStatus, size_t windowSize, RfModuleType rfModuleType, float minRadioFreq, float maxRadioFreq, uint8_t features, const DeviceState &deviceState, const char *name) {
  Hello params = {
    .version = {
      .ver = ver,
      .radioModuleStatus = radioModuleStatus,
      .windowSize = (uint32_t) windowSize,
      .rfModuleType = rfModuleType,
      .minRadioFreq = minRadioFreq,
      .maxRadioFreq = maxRadioFreq,
      .features = features,
    },
    .deviceState = deviceState,
  };
  // The device name follows the fixed Hello fields as a length-prefixed UTF-8
  // string. The name is not null-terminated on the wire.
  uint8_t payload[sizeof(Hello) + 1 + KV4P_DEVICE_NAME_MAX_LEN];
  memcpy(payload, &params, sizeof(params));
  size_t nameLen = 0;
  if (name != nullptr) {
    while (name[nameLen] != '\0' && nameLen < KV4P_DEVICE_NAME_MAX_LEN) {
      ++nameLen;
    }
  }
  payload[sizeof(Hello)] = (uint8_t)nameLen;
  if (nameLen > 0) {
    memcpy(payload + sizeof(Hello) + 1, name, nameLen);
  }
  sendKv4pVendorFrame(out, COMMAND_HELLO, payload, sizeof(Hello) + 1 + nameLen);
}

void inline sendHello(ProtocolSession &session, uint16_t ver, char radioModuleStatus, RfModuleType rfModuleType, float minRadioFreq, float maxRadioFreq, uint8_t features, const DeviceState &deviceState, const char *name) {
  if (protocolSessionBlocked(session)) {
    // Reveal nothing about the radio's configuration until the phone has paired.
    DeviceState redacted;
    memset(&redacted, 0, sizeof(redacted));
    redacted.memoryId = -1;
    redacted.radioModuleStatus = deviceState.radioModuleStatus;
    redacted.mode = DEVICE_MODE_STOPPED;
    redacted.lastError = DEVICE_STATE_ERROR_PAIRING_REQUIRED;
    sendHello(*session.stream, ver, radioModuleStatus, session.windowSize, rfModuleType, minRadioFreq, maxRadioFreq, features, redacted, name);
    return;
  }
  sendHello(*session.stream, ver, radioModuleStatus, session.windowSize, rfModuleType, minRadioFreq, maxRadioFreq, features, deviceState, name);
}

void inline sendDeviceState(Stream &out, const DeviceState &state) {
  sendKv4pVendorFrame(out, COMMAND_DEVICE_STATE, (const uint8_t*) &state, sizeof(state));
}

void inline sendDeviceState(const DeviceState &state) {
  sendDeviceState(Serial, state);
  if (protocolHasBtSession()) {
    sendDeviceState(*protocolBtSession.stream, state);
  }
  if (protocolHasBleSession()) {
    sendDeviceState(*protocolBleSession.stream, state);
  }
}

void inline sendAudio(const uint8_t *data, size_t len) {
  if (freeDv2400bEnabled()) return;
  if (protocolSessionConnected(protocolUsbSession) && (protocolUsbSession.flags & HOST_STATE_RX_AUDIO_OPEN)) {
    sendKv4pVendorFrame(*protocolUsbSession.stream, COMMAND_RX_AUDIO, data, len);
  }
  if (protocolHasBtSession() && (protocolBtSession.flags & HOST_STATE_RX_AUDIO_OPEN)) {
    sendKv4pVendorFrame(*protocolBtSession.stream, COMMAND_RX_AUDIO, data, len);
  }
  if (protocolHasBleSession() && (protocolBleSession.flags & HOST_STATE_RX_AUDIO_OPEN)) {
    sendKv4pVendorFrame(*protocolBleSession.stream, COMMAND_RX_AUDIO, data, len);
  }
}

void inline sendDigitalFrame(const uint8_t *data, size_t len) {
  if (!freeDv2400bEnabled() || len != 7) return;
  if (protocolSessionConnected(protocolUsbSession) && (protocolUsbSession.flags & HOST_STATE_RX_AUDIO_OPEN)) {
    sendKv4pVendorFrame(*protocolUsbSession.stream, COMMAND_RX_DIGITAL, data, len);
  }
  if (protocolHasBtSession() && (protocolBtSession.flags & HOST_STATE_RX_AUDIO_OPEN)) {
    sendKv4pVendorFrame(*protocolBtSession.stream, COMMAND_RX_DIGITAL, data, len);
  }
  if (protocolHasBleSession() && (protocolBleSession.flags & HOST_STATE_RX_AUDIO_OPEN)) {
    sendKv4pVendorFrame(*protocolBleSession.stream, COMMAND_RX_DIGITAL, data, len);
  }
}

void inline sendAx25Packet(const uint8_t *data, size_t len) {
  sendKissDataFrame(data, len);
}

void inline sendWindowAck(Stream &out, size_t size) {
  WindowUpdate params = {
    .size = (uint32_t) size,
  };
  sendKv4pVendorFrame(out, COMMAND_WINDOW_UPDATE, (uint8_t*) &params, sizeof(params));
}

void inline sendWindowAck(size_t size) {
  sendWindowAck(Serial, size);
}

typedef void (*CommandCallback)(ProtocolSession &session, RcvCommand command, uint8_t *params, size_t param_len);
// Pairing and firmware-update commands, handled here rather than by the sketch.
bool protocolHandleBuiltinCommand(ProtocolSession &session, uint8_t command, const uint8_t *params, size_t len);
typedef void (*Ax25Callback)(uint8_t *ax25, size_t ax25_len);
typedef void (*KissParameterCallback)(uint8_t command, uint8_t value);

class KissParser {
public:
  KissParser(ProtocolSession &session, CommandCallback callback, Ax25Callback ax25Callback,
             KissParameterCallback parameterCallback = nullptr)
    : _session(session), _callback(callback), _ax25Callback(ax25Callback),
      _parameterCallback(parameterCallback), _frameLen(0), _encodedFrameLen(0), _escape(false),
      _dropFrame(false), _inFrame(false) {}

  void loop() {
    if (_session.stream == nullptr) {
      return;
    }
    Stream &serial = *_session.stream;
    while (serial.available() > 0) {
      uint8_t b = serial.read();
      if (processByte(b)) {
        return;
      }
    }
  }
private:
  ProtocolSession &_session;
  CommandCallback _callback;
  Ax25Callback _ax25Callback;
  KissParameterCallback _parameterCallback;
  uint8_t _frame[KISS_MAX_FRAME_SIZE];
  size_t _frameLen;
  size_t _encodedFrameLen;
  bool _escape;
  bool _dropFrame;
  bool _inFrame;

  inline bool processByte(uint8_t b) {
    if (b == KISS_FEND) {
      _encodedFrameLen++;
      if (_frameLen > 0 && !_dropFrame) {
        processFrame();
        if (_session.stream != nullptr) {
          sendWindowAck(*_session.stream, _encodedFrameLen);
        }
        resetParser();
        _inFrame = true;
        _encodedFrameLen = 1;
        return true;
      }
      resetParser();
      _inFrame = true;
      _encodedFrameLen = 1;
    } else if (!_inFrame) {
      return false;
    } else if (_dropFrame) {
      _encodedFrameLen++;
      return false;
    } else if (_escape) {
      _encodedFrameLen++;
      if (b == KISS_TFEND) {
        appendByte(KISS_FEND);
      } else if (b == KISS_TFESC) {
        appendByte(KISS_FESC);
      } else {
        // Unknown KISS escape: drop this frame and wait for the next FEND.
        _dropFrame = true;
      }
      _escape = false;
    } else if (b == KISS_FESC) {
      _encodedFrameLen++;
      _escape = true;
    } else {
      _encodedFrameLen++;
      appendByte(b);
    }
    return false;
  }

  void appendByte(uint8_t b) {
    if (_frameLen >= KISS_MAX_FRAME_SIZE) {
      _dropFrame = true;
      return;
    }
    _frame[_frameLen++] = b;
  }

  void processFrame() {
    // Any complete frame proves that a host is actively talking on this
    // transport. Record it before validating the frame so even a KISS client
    // that never performs the kv4p HELLO exchange is detected.
    _session.hostActivitySeen = true;
    uint8_t kissCommandByte = _frame[0];
    uint8_t kissPort = kissCommandByte >> 4;
    uint8_t kissCommand = kissCommandByte & 0x0F;
    uint8_t *payload = _frame + 1;
    size_t payloadLen = _frameLen - 1;

    if (kissPort != KISS_PORT_0) {
      return;
    }
    if (protocolSessionBlocked(_session)) {
      // Only the security status may be asked for before pairing.
      if (kissCommand == KISS_CMD_SETHARDWARE && payloadLen >= KV4P_VENDOR_HEADER_LEN
          && payload[5] == COMMAND_HOST_SECURITY) {
        processVendorFrame(payload, payloadLen);
      }
      return;
    }
    if (kissCommand == KISS_CMD_DATA) {
      if (payloadLen > 0 && payloadLen <= AX25_MAX_KISS_DATA_LEN) {
        _ax25Callback(payload, payloadLen);
      }
    } else if (kissCommand == KISS_CMD_TXDELAY || kissCommand == KISS_CMD_PERSIST || kissCommand == KISS_CMD_SLOTTIME) {
      if (payloadLen == 1 && _parameterCallback != nullptr) {
        _parameterCallback(kissCommand, payload[0]);
      }
    } else if (kissCommand == KISS_CMD_SETHARDWARE) {
      processVendorFrame(payload, payloadLen);
    }
  }

  void processVendorFrame(uint8_t *payload, size_t payloadLen) {
    if (payloadLen < KV4P_VENDOR_HEADER_LEN) {
      return;
    }
    if (memcmp(payload, KV4P_VENDOR_PREFIX, sizeof(KV4P_VENDOR_PREFIX)) != 0) {
      return;
    }
    if (payload[4] != KV4P_PROTOCOL_VERSION) {
      return;
    }
    uint8_t *params = payload + KV4P_VENDOR_HEADER_LEN;
    size_t paramLen = payloadLen - KV4P_VENDOR_HEADER_LEN;
    if (protocolHandleBuiltinCommand(_session, payload[5], params, paramLen)) {
      return;
    }
    RcvCommand command = (RcvCommand)payload[5];
    _callback(_session, command, params, paramLen);
  }

  void resetParser() {
    _frameLen = 0;
    _encodedFrameLen = 0;
    _escape = false;
    _dropFrame = false;
    _inFrame = false;
  }
public:
  void reset() {
    resetParser();
  }
};

// Forward declaration of handleCommands function
// This function processes incoming commands, taking a session, command type, parameters, and their length.
void handleCommands(ProtocolSession &session, RcvCommand command, uint8_t *params, size_t param_len);
void handleAx25Data(uint8_t *ax25, size_t ax25_len);
void handleKissParameter(uint8_t command, uint8_t value);

// Create a KISS parser and associate it with the existing command handler.
// DATA frames dispatch as AX.25 bytes; KV4P vendor frames dispatch by kv4pCommand.
KissParser parser(protocolUsbSession, &handleCommands, &handleAx25Data, &handleKissParameter);

void inline protocolLoop() {
  parser.loop();
}

#include "otaUpdate.h"

// ---- COMMAND_HOST_SECURITY (see blePairing.h) ----

inline void securityReply(ProtocolSession &session, uint8_t op, uint8_t status) {
  if (session.stream == nullptr) return;
  uint8_t flags = (blePairing.requirePairing ? SECURITY_FLAG_REQUIRE_PAIRING : 0)
    | (protocolSessionTrusted(session) ? SECURITY_FLAG_SESSION_TRUSTED : 0)
    | (blePairing.windowOpen ? SECURITY_FLAG_WINDOW_OPEN : 0);
  uint8_t bonds = blePairingBondCount != nullptr ? blePairingBondCount() : 0;
  uint8_t reply[4] = {op, status, flags, bonds};
  sendKv4pVendorFrame(*session.stream, COMMAND_SECURITY, reply, sizeof(reply));
}

inline void securityHandleCommand(ProtocolSession &session, const uint8_t *params, size_t len) {
  if (len < 1) return;
  uint8_t op = params[0];
  if (op == SECURITY_OP_GET) {
    securityReply(session, op, len == 1 ? SECURITY_STATUS_OK : SECURITY_STATUS_BAD_REQUEST);
    return;
  }
  if (!protocolSessionTrusted(session)) {
    securityReply(session, op, SECURITY_STATUS_NOT_AUTHORIZED);
    return;
  }
  switch (op) {
    case SECURITY_OP_SET_REQUIRE: {
      if (len != 2 || params[1] > 1) {
        securityReply(session, op, SECURITY_STATUS_BAD_REQUEST);
        return;
      }
      bool require = params[1] == 1;
      if (blePairingSaveRequire != nullptr && !blePairingSaveRequire(require)) {
        securityReply(session, op, SECURITY_STATUS_STORAGE_ERROR);
        return;
      }
      blePairing.requirePairing = require;
      securityReply(session, op, SECURITY_STATUS_OK);
      return;
    }
    case SECURITY_OP_FORGET_ALL:
      if (len != 1) break;
      securityReply(session, op, SECURITY_STATUS_OK);
      blePairing.forgetPending = true;  // after the reply: this link may be the one forgotten
      return;
    case SECURITY_OP_OPEN_WINDOW:
      if (len != 1) break;
      blePairingOpenWindow(millis());
      securityReply(session, op, SECURITY_STATUS_OK);
      return;
    default:
      break;
  }
  securityReply(session, op, SECURITY_STATUS_BAD_REQUEST);
}

bool protocolHandleBuiltinCommand(ProtocolSession &session, uint8_t command, const uint8_t *params, size_t len) {
  switch (command) {
    case COMMAND_HOST_SECURITY:
      securityHandleCommand(session, params, len);
      return true;
    case COMMAND_HOST_OTA:
      otaHandleCommand(session, params, len);
      return true;
    default:
      return false;
  }
}
