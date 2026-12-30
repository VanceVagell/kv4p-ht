# KV4P-HT Communication Protocol

## Overview

The KV4P-HT protocol defines the communication interface between the microcontroller and external systems. It specifies message structures and command types for data exchange.

## Protocol Changelog

### Unreleased (FW: 19)

* Added `FEATURE_BLE_OTA` and the host-to-ESP32 command `COMMAND_HOST_BOOT_TO_OTA` (`0x10`) for one-shot BLE firmware updates.

### v2.1.0.1 (FW: 19)

* Firmware disables BLE KISS advertising and rejects new BLE connections once a USB host starts talking. USB takes precedence over BLE; switching back to BLE requires a power cycle (unplug/replug), consistent with the one-active-radio policy. Developer builds can compile with `-DKV4P_ALLOW_BLE_WITH_USB=1` to keep BLE enabled alongside USB (see `microcontroller-src/README.md`).
* `COMMAND_HELLO` now includes the device name as a length-prefixed UTF-8 string after the fixed version/status and initial `DeviceState` payload. The name is sent on USB, Bluetooth Classic, and BLE.
* Removed `COMMAND_DEVICE_IDENTITY` (`0x10`) and `FEATURE_HAS_DEVICE_IDENTITY` (`1 << 4`). Hosts should read the name from `COMMAND_HELLO` instead.
* Device names now include the RF band: `kv4p-vhf-XXXXXX` or `kv4p-uhf-XXXXXX`. The same name is used across USB, Bluetooth Classic, and BLE, and Android correlates USB and BLE radios by name.
* Added NVS status reporting to the HELLO feature byte. `FEATURE_HAS_NVS_STATUS` advertises support and `FEATURE_NVS_MISSING` indicates that the hardware configuration was absent when the firmware booted, even if firmware subsequently saved a fallback configuration. Android uses this to offer a combined NVS + firmware flash.
* Live voice audio changed from Opus on command `0x07` to 16 kHz 4-bit ADPCM on command `0x0C`.
* Added Bluetooth Classic and BLE KISS transports. Audio-open, status-report, and squelch-override flags are per-session; radio-control state is shared across transports.
* `HOST_STATE_ENABLE_STATUS_REPORTS` makes `COMMAND_DEVICE_STATE` reporting opt-in per session, so generic KISS TNC hosts can receive only standard KISS DATA frames.
* Streamed voice TX requires continuous host audio frames. The firmware releases host-requested PTT after 100 missing ADPCM frame periods (about 1.56 seconds at 249 samples per frame and 16 kHz).
* Added FreeDV 2400B digital voice negotiation with `FEATURE_HAS_FREEDV_2400B` and `HOST_STATE_FREEDV_2400B`. When enabled, 7-byte Codec2 1300 frames use `COMMAND_HOST_TX_DIGITAL` and `COMMAND_RX_DIGITAL` (`0x0E`) instead of ADPCM audio.
* Added standard KISS `TXDELAY`, `PERSIST`, and `SLOTTIME` controls. Firmware performs CSMA/p-persistence channel access and queues up to two outbound AX.25 KISS DATA frames.
* Added `COMMAND_HOST_TX_AX25` (`0x0F`) for AX.25 transmission with a temporary TX frequency, bandwidth, and CTCSS configuration.
* Added `HOST_STATE_SQ_OPEN_OVERRIDE` (`1 << 15`) to open receive audio without changing the saved squelch level, and `DEVICE_STATE_PHYS_PTT2_DOWN` (`1 << 14`) to report the second physical button. The first button keeps the existing `DEVICE_STATE_PHYS_PTT_DOWN` (`1 << 8`) name; there is no `DEVICE_STATE_PHYS_PTT1_DOWN` flag.

### v2.0.0.0 (FW: 17)

* Serial transport now uses KV4P KISS framing. The old `0xDEADBEEF` delimiter and top-level length field are removed.
* Standard KISS DATA frames carry AX.25 packets directly.
* kv4p-specific commands are carried in KISS SETHARDWARE vendor frames with payload prefix `"KV4P"` and protocol version `1`.
* `COMMAND_HELLO` now carries the version/status payload after firmware radio initialization completes.
* Android now sends `COMMAND_HOST_DESIRED_STATE` snapshots for radio config, filters, PTT, audio-open, high-power, and RSSI state.
* Firmware replies with `COMMAND_DEVICE_STATE` snapshots describing applied state.
* Legacy one-shot control commands were removed.

### v1.9.4 (FW: 14)

* Added `COMMAND_HOST_HL` (`0x08`) and `COMMAND_HOST_RSSI` (`0x09`).
* Changed the `COMMAND_HOST_CONFIG` payload from a radio-type byte to an `isHigh` boolean.
* Replaced the hardware field in the version payload with `rfModuleType` and a `features` bitmask.
* Added feature bits for high/low power control and physical PTT support.

### v1.8.0 (FW: 13)

* Introduced the unified framed host/firmware protocol and core command set in `protocol.h`.
* Frames use the four-byte `0xDEADBEEF` delimiter, a command byte, and a two-byte (`uint16_t`) payload length.
* Added `COMMAND_WINDOW_UPDATE` **(ESP32 → Android)**.
* The version payload includes firmware version, radio status, hardware version, and `windowSize`.
* Live voice audio uses Opus on command `0x07` in both directions.
* Window-based flow control applies to incoming commands.

## Packet Structure

USB, Bluetooth Classic, and BLE carry KV4P KISS frames.

### AX.25 KISS DATA Frames

AX.25 packets are sent as standard KISS DATA frames:

```
FEND 0x00 <escaped AX.25 frame bytes> FEND
```

The AX.25 payload does not include a kv4p command byte, decoder ID, or top-level length field.

### KV4P Vendor Frames

Non-AX.25 kv4p commands are sent as KISS SETHARDWARE vendor frames:

```
FEND 0x06 "KV4P" 0x01 <kv4pCommand> <escaped command payload bytes> FEND
```

The payload prefix is ASCII `"KV4P"`, followed by `uint8 protocolVersion = 1`, the existing kv4p command byte, and the existing command payload bytes.

### Escaping

Inside KISS frame payloads, bytes are escaped as follows:

| Byte | Encoded as |
| ---- | ---------- |
| `0xC0` | `0xDB 0xDC` |
| `0xDB` | `0xDB 0xDD` |

All other bytes are written unchanged. The old `0xDEADBEEF` delimiter and top-level `uint16` length field are no longer present on the wire.

## Incoming KISS Frame Types (Android → ESP32)

| KISS Command | Name                   | Description                       |
| ------------ | ---------------------- | --------------------------------- |
| `0x00`       | KISS DATA frame        | Transmit AX.25 packet bytes       |
| `0x01`       | KISS TXDELAY            | Set TX lead time in 10 ms units   |
| `0x02`       | KISS PERSIST            | Set p-persistence probability     |
| `0x03`       | KISS SLOTTIME           | Set CSMA slot time in 10 ms units |
| `0x06`       | KISS SETHARDWARE frame | Carry a kv4p vendor command frame |

Firmware queues exactly two outbound AX.25 jobs in FIFO order. A job waits for a clear carrier,
then immediately makes a PERSIST decision. A failed decision waits SLOTTIME before sensing again;
a busy channel restarts CSMA without blocking normal firmware work. A third job is dropped, so the
higher-level protocol/application must retry or pace traffic. Adjacent ordinary KISS DATA jobs are
sent under one PTT assertion after winning CSMA; frequency-override jobs are sent separately.
Defaults are TXDELAY 650 ms, PERSIST 63, and SLOTTIME 100 ms. TXDELAY currently uses the modem's
fixed flag preamble plus configurable carrier silence; the bundled esp32-afsk API cannot set a
variable flag preamble at runtime.
TXDELAY and SLOTTIME are one-byte 10 ms values (65 and 10 by default); PERSIST is a
one-byte p-persistence probability value from 0 to 255 (63 by default).

Channel busy is `ourTx || afskDcd || rfCarrierDetected`. `afskDcd` is the qualified AFSK flag
detector. `rfCarrierDetected` is SoftSQ's raw HF-noise decision, independent of CTCSS and UI
squelch settings.

## Incoming KV4P Vendor Commands (Android → ESP32)

Audio command ID `0x07` was used by the historical Opus voice stream. Current firmware uses `0x0C` for 4-bit ADPCM audio so hosts can keep compatibility code for both the old Opus stream and the current ADPCM stream.

| Command Code | Name                    | Description                                                    |
| ------------ | ----------------------- | -------------------------------------------------------------- |
| `0x0C`       | `COMMAND_HOST_TX_AUDIO` | Receive Tx 4-bit ADPCM audio data (payload required, flow-controlled) |
| `0x0D`       | `COMMAND_HOST_DESIRED_STATE` | Desired radio/control state snapshot                     |
| `0x0E`       | `COMMAND_HOST_TX_DIGITAL` | Receive one 7-byte Codec2 1300 frame for FreeDV 2400B    |
| `0x0F`       | `COMMAND_HOST_TX_AX25` | Queue an AX.25 job with temporary TX configuration |
| `0x10`       | `COMMAND_HOST_BOOT_TO_OTA` | Restart in BLE OTA mode (no payload, ignored during TX) |

`COMMAND_HOST_TX_AX25` payload is packed as `float freqTx`, `uint8 bw`, `uint8 ctcssTx`, then
the AX.25 bytes. Before CSMA, firmware temporarily tunes both RX and TX to the target frequency,
waits 260 ms for the receiver and carrier detectors to settle, then senses and transmits on that
target. This preparation occurs only while the radio is idle and host TX remains allowed.
After its transmission, firmware restores the latest normal desired radio state.

## Outgoing KISS Frame Types (ESP32 → Android)

| KISS Command | Name                   | Description                         |
| ------------ | ---------------------- | ----------------------------------- |
| `0x00`       | KISS DATA frame        | Received AX.25 packet bytes         |
| `0x06`       | KISS SETHARDWARE frame | Carry a kv4p vendor command frame   |

## Outgoing KV4P Vendor Commands (ESP32 → Android)

Audio command ID `0x07` was used by the historical Opus voice stream. Current firmware uses `0x0C` for 4-bit ADPCM audio so hosts can keep compatibility code for both the old Opus stream and the current ADPCM stream.

| Command Code | Name                    | Description                                 |
| ------------ | ----------------------- | ------------------------------------------- |
| `0x01`       | `COMMAND_DEBUG_INFO`    | Sends debug info message                    |
| `0x02`       | `COMMAND_DEBUG_ERROR`   | Sends debug error message                   |
| `0x03`       | `COMMAND_DEBUG_WARN`    | Sends debug warning message                 |
| `0x04`       | `COMMAND_DEBUG_DEBUG`   | Sends debug debug-level message             |
| `0x05`       | `COMMAND_DEBUG_TRACE`   | Sends debug trace message                   |
| `0x06`       | `COMMAND_HELLO`         | Hello handshake with version/status, initial device state, and device name |
| `0x0C`       | `COMMAND_RX_AUDIO`      | Sends Rx 4-bit ADPCM audio data (payload required) |
| `0x09`       | `COMMAND_WINDOW_UPDATE` | Updates available receive window            |
| `0x0B`       | `COMMAND_DEVICE_STATE`  | Applied radio/control state snapshot         |
| `0x0E`       | `COMMAND_RX_DIGITAL`    | Sends one demodulated 7-byte Codec2 1300 frame |
| `0x11`       | `COMMAND_DEBUG_CRASHDUMP` | UTF-8 stored crash summary or availability status after HELLO, only on panic or watchdog resets |

## Command Parameters

### `COMMAND_HOST_TX_AUDIO` Parameters

The payload supports 1 to 16 consecutive 128-byte IMA ADPCM blocks (up to 2,048 bytes).
If the payload is empty or its length is not a multiple of 128 bytes, the firmware
silently discards the entire batch without resetting the TX audio watchdog.

For BLE TX audio, the Android app batches up to three blocks per command to reduce
the number of BLE writes.

### `COMMAND_HELLO` Parameters

```c
struct version {
  uint16_t     ver;               // 2 bytes
  char         radioModuleStatus; // 1 byte
  uint32_t     windowSize;        // 4 bytes
  uint8_t      rfModuleType;      // 1 byte (enum)
  float        minRadioFreq;      // 4 bytes
  float        maxRadioFreq;      // 4 bytes
  uint8_t      features;          // 1 byte (bitmask)
} __attribute__((__packed__));
typedef struct version Version;

// features bitmask
#define FEATURE_HAS_HL      (1 << 0)
#define FEATURE_HAS_PHY_PTT (1 << 1)
#define FEATURE_HAS_ESP32_AFSK (1 << 2)
#define FEATURE_HAS_FREEDV_2400B (1 << 3)
#define FEATURE_HAS_NVS_STATUS (1 << 5)
#define FEATURE_NVS_MISSING    (1 << 6)
#define FEATURE_BLE_OTA        (1 << 7)

struct hello {
  Version     version;
  DeviceState deviceState;
} __attribute__((__packed__));
typedef struct hello Hello;

// The fixed Hello struct is followed by:
//   uint8_t nameLen;              // 1..24
//   char    name[nameLen];        // UTF-8, not null-terminated
```

The total Hello payload is 44 to 67 bytes: 43 fixed bytes, one name-length byte, and 1 to 24 name bytes.

Firmware sends `COMMAND_HELLO` after boot-time radio initialization. The payload starts with the fixed `Version` and `DeviceState` fields shown above, followed by the device name. Android validates the version/status fields, adopts `minRadioFreq`/`maxRadioFreq` as the module's usable RX range, seeds its initial radio-module state from the appended `DeviceState`, and uses the name to label the radio. Android also uses `FEATURE_NVS_MISSING` to prompt for a combined NVS and firmware flash when the radio booted without an explicit hardware configuration.

The device name is the same string on USB, Bluetooth Classic, and BLE, and includes the RF band, for example `kv4p-vhf-A1B2C3` or `kv4p-uhf-A1B2C3`. The suffix is the stable 24-bit chip ID. Android uses the name to correlate a USB connection with a previously paired Bluetooth radio so both transports show the same label. Names are limited to 24 UTF-8 bytes so the full name still fits in a BLE scan response.

### `COMMAND_HOST_BOOT_TO_OTA` (experimental)

Check for `FEATURE_BLE_OTA` (`0x80`) in the `COMMAND_HELLO` feature byte before sending this command. Earlier firmware builds also report version 19 but lack OTA support.

Send this complete KISS vendor frame on the active transport, with no payload:

```text
C0 06 4B 56 34 50 01 10 C0
```

The ESP32 ignores the command during TX or if the payload is nonempty. On acceptance it restarts immediately, before sending a `COMMAND_WINDOW_UPDATE`. The current KISS session ends.

In OTA mode the radio stays powered down. The ESP32 advertises the same device name with the [BLEOTA](https://github.com/gb88/BLEOTA/tree/v1.0.7) service UUID `00008018-0000-1000-8000-00805f9b34fb`. Use the [web updater](https://gb88.github.io/BLEOTA/) or a BLEOTA client to send the raw or zlib-compressed application image. KISS framing and flow control are inactive during the transfer.

BLEOTA writes the alternate app partition and reboots after a successful STOP acknowledgment. A reset, power cycle, 120 seconds without a transfer starting, or 30 seconds without transfer progress also returns the device to normal mode. After reboot, the host reconnects and performs the normal handshake.

### `COMMAND_HOST_DESIRED_STATE` Parameters

```c
struct host_desired_state {
  uint32_t sequence;
  int32_t  memoryId; // -1 means VFO/no memory
  uint16_t flags;
  uint8_t  bw;
  float    freq_tx;
  float    freq_rx;
  uint8_t  ctcss_tx;
  uint8_t  squelch;
  uint8_t  ctcss_rx;
} __attribute__((__packed__));
typedef struct host_desired_state HostDesiredState;

#define HOST_STATE_RADIO_CONFIG_VALID (1 << 0)
#define HOST_STATE_PTT_REQUESTED      (1 << 1)
#define HOST_STATE_RX_AUDIO_OPEN      (1 << 2)
#define HOST_STATE_HIGH_POWER         (1 << 3)
#define HOST_STATE_RSSI_ENABLED       (1 << 4)
#define HOST_STATE_FILTER_PRE         (1 << 5)
#define HOST_STATE_FILTER_HIGH        (1 << 6)
#define HOST_STATE_FILTER_LOW         (1 << 7)
#define HOST_STATE_TX_ALLOWED          (1 << 11)
#define HOST_STATE_ENABLE_STATUS_REPORTS (1 << 12)
#define HOST_STATE_FREEDV_2400B          (1 << 13)
#define HOST_STATE_SQ_OPEN_OVERRIDE       (1 << 15)
```

Android sends the full desired-state snapshot whenever one field changes. Firmware applies changed radio/filter/control fields, derives its mode, and marks device state dirty so `deviceStateLoop()` can report the result with `COMMAND_DEVICE_STATE`.

`HOST_STATE_TX_ALLOWED` is a persisted host-controlled safety flag that defaults off. Firmware only accepts standard KISS DATA AX.25 frames and host PTT requests while this flag is set. Frequency-override AX.25 jobs use the requested frequency instead; the host must validate it before sending.

`HOST_STATE_ENABLE_STATUS_REPORTS` is a non-persisted session flag that defaults off. kv4p HT Android sets it after HELLO so firmware sends `COMMAND_DEVICE_STATE`; generic KISS TNC hosts can leave it off to receive only standard KISS DATA frames.

`HOST_STATE_SQ_OPEN_OVERRIDE` is a transient session flag. While any connected host requests it, RX audio bypasses the squelch mute and `DEVICE_STATE_SQUELCHED` clears. It does not change the saved squelch level. A disconnected Bluetooth session loses its override.

`HOST_STATE_FREEDV_2400B` is a non-persisted global flag. When it and a session's `HOST_STATE_RX_AUDIO_OPEN` flag are set, firmware sends 7-byte Codec2 frames on `COMMAND_RX_DIGITAL` instead of ADPCM audio. During host-requested PTT, the host must continuously send 7-byte `COMMAND_HOST_TX_DIGITAL` frames. Each frame represents 320 speech samples at 8 kHz and 1,920 modem samples at 48 kHz (40 ms).

Android treats `DeviceState.appliedSequence` as the acknowledgement for the latest desired-state snapshot. If received device state does not match the last sent desired snapshot, Android may retry the exact same `HostDesiredState` with the same `sequence`. Retries are bounded; they are not new logical state changes and must not increment `sequence`. The sequence for shared radio-control state is global across transports; a host should read `appliedSequence` before sending its next update. Session flags are applied for the sending session even when the sequence does not advance.

During host-requested voice TX, firmware expects continuous audio frames and releases PTT if they stop. The watchdog uses 100 ADPCM frame periods (`100 * AUDIO_FRAME_SAMPLES_WIRE / AUDIO_WIRE_SAMPLE_RATE`, about 1.56 seconds in FW 19); digital voice frames also reset it. Synchronous AX.25 transmission does not use this voice-frame watchdog. An independent 200-second runaway-TX limit remains in place.

### `COMMAND_DEVICE_STATE` Parameters

```c
struct device_state {
  uint32_t appliedSequence;
  int32_t  memoryId; // -1 means VFO/no memory
  uint16_t flags;
  uint8_t  bw;
  float    freq_tx;
  float    freq_rx;
  uint8_t  ctcss_tx;
  uint8_t  squelch;
  uint8_t  ctcss_rx;
  char     radioModuleStatus;
  uint8_t  mode;
  uint8_t  lastError;
  uint8_t  latestRssi;
} __attribute__((__packed__));
typedef struct device_state DeviceState;

#define DEVICE_STATE_PHYS_PTT_DOWN (1 << 8)  // Physical button 1
#define DEVICE_STATE_TX_ACTIVE     (1 << 9)
#define DEVICE_STATE_SQUELCHED     (1 << 10)
#define DEVICE_STATE_PHYS_PTT2_DOWN (1 << 14) // Physical button 2
#define DEVICE_STATE_TX_ALLOWED     HOST_STATE_TX_ALLOWED
#define DEVICE_STATE_ENABLE_STATUS_REPORTS HOST_STATE_ENABLE_STATUS_REPORTS
#define DEVICE_STATE_SQ_OPEN_OVERRIDE HOST_STATE_SQ_OPEN_OVERRIDE
```

When `HOST_STATE_ENABLE_STATUS_REPORTS` is set, firmware sends `COMMAND_DEVICE_STATE` from `deviceStateLoop()`. State producers such as desired-state reconciliation, RSSI changes, squelch changes, and physical PTT changes set a dirty flag instead of writing serial frames directly. The next loop pass flushes dirty state, so change reports are effectively immediate but still async and coalesced through one sender. Firmware also sends `COMMAND_DEVICE_STATE` every 500 ms as a heartbeat/state refresh while status reports are enabled. RSSI/S-meter data is reported through `latestRssi`; there is no separate S-meter report command.

Scanning remains Android-owned because Android owns the memory list, memory groups, skip-during-scan flags, offsets, and UI selection. Firmware reports the current squelch state with `DEVICE_STATE_SQUELCHED`; Android uses that received state to decide when to advance to the next memory.

Firmware persists stable radio settings in NVS and restores them on startup before sending `COMMAND_HELLO`: memory id, bandwidth, TX/RX frequencies, TX/RX tones, squelch level, high-power preference, RSSI preference, filter flags, and TX allowed. If NVS is empty, firmware loads safe defaults, marks radio config valid, and starts with TX disabled until the host sends an allowed TX frequency. If persisted TX/RX frequencies are outside the configured RF module's range, firmware clamps them into range and clears `memoryId` to `-1` before applying radio config. Transient state is not restored: sequence, PTT requested, RX audio open, status-report enablement, and SQ open override always start clear.

### `COMMAND_WINDOW_UPDATE` Parameters **(ESP32 → Android)**

```c
struct window_update {
  uint32_t windowSize; // 4 bytes
} __attribute__((__packed__));
typedef struct window_update WindowUpdate;
```

## Flow Control

A window-based flow control mechanism, inspired by HTTP/2, regulates data sent from a host to the ESP32. Each USB, Bluetooth Classic, and BLE session has its own window; there is no shared flow-control credit pool.

Flow control works as follows:

1. **Window Size Declaration**:

   * The ESP32 sends that session's initial window size in its `COMMAND_HELLO` payload.
   * USB and Bluetooth Classic use the USB buffer size; BLE advertises its own window size.

2. **Window Consumption**:

   * Each outgoing KISS frame consumes credit equal to its full encoded size, including framing and escapes.
   * This applies to KISS DATA and control frames as well as kv4p vendor commands, not just `COMMAND_HOST_TX_AUDIO`.

3. **Blocking on Exhaustion**:

   * If the next packet does not fit in the remaining window, Android must wait until space is available.
   * Effectively, this blocks transmission when `windowSize < packet size`.

4. **Window Replenishment**:

   * Once the ESP32 finishes processing a KISS frame, it sends `COMMAND_WINDOW_UPDATE` on the same session with the encoded frame size.
   * The host adds that credit to the same session's window, allowing transmission to resume.

5. **Optional Implementation**:

   * Implementing flow control is optional.
   * A compliant implementation may ignore windowSize and COMMAND_WINDOW_UPDATE messages entirely.
   * This is primarily useful when dealing with fast data sources like APRS modems that can generate large amounts of audio data rapidly.
   * When audio is sourced from the ADC, it is inherently flow-controlled by the sampling hardware, making software flow control less necessary.

## Command Handling Strategy

* Android sends complete `COMMAND_HOST_DESIRED_STATE` snapshots instead of separate one-shot control commands.
* Firmware reports the applied runtime state through `COMMAND_DEVICE_STATE` snapshots.
* Firmware state producers mark device state dirty; only `deviceStateLoop()` sends `COMMAND_DEVICE_STATE`.
* Android compares desired and device state. If the device does not acknowledge the latest desired snapshot, Android may resend the same snapshot/sequence a small number of times.
* KISS DATA frames carry AX.25 packets directly, outside the kv4p vendor command namespace.
* Host-to-firmware KISS frames use the sending session's flow-control window.

## Byte Order and Bit Significance

* All multi-byte fields are encoded in little-endian format.
* Bitmask values follow LSB-first ordering (bit 0 is the least significant).

## Notes

By default, USB host activity disables BLE until the next power cycle. To use USB and BLE at the same time, compile with `-DKV4P_ALLOW_BLE_WITH_USB=1`. This flag does not affect Bluetooth Classic.

## Example Packets

### Desired-state update

```
[ 0xC0, 0x06, 'K', 'V', '4', 'P', 0x01, 0x0D, ...state bytes..., 0xC0 ]
```

* `0xC0`: KISS FEND
* `0x06`: KISS SETHARDWARE
* `"KV4P" 0x01`: KV4P vendor prefix and protocol version
* `0x0D`: `COMMAND_HOST_DESIRED_STATE`

### Example Debug Message

```
[ 0xC0, 0x06, 'K', 'V', '4', 'P', 0x01, 0x01, 'E', 'r', 'r', 'o', 'r', 0xC0 ]
```

* `0x06`: KISS SETHARDWARE
* `"KV4P" 0x01`: KV4P vendor prefix and protocol version
* `0x01`: `COMMAND_DEBUG_INFO`
* `'Error'`: Debug message content
