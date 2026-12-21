# Firmware updates over Bluetooth

The app can send new firmware to the radio over its link. It works over Bluetooth or USB, so a radio in a case or on a mast can be updated without a cable.

## Using it

1. Flash firmware that supports updates once, by USB. Older firmware can't receive updates this way.
2. Pair the phone with the radio ([PAIRING.md](../PAIRING.md)), or connect it by USB.
3. In **Settings**, tap **Update firmware over Bluetooth**, then **Update**.

The radio keeps working while the image is sent, which takes a minute or two over BLE. At the end it checks the image and restarts into it.

## Safety

* **Who can update.** Only a paired phone (a bonded BLE link) or USB can. Any other Bluetooth connection gets `NOT_AUTHORIZED`, so nobody else in range can push firmware.
* **Not while transmitting.** The radio answers `BUSY` while it is transmitting or while another session is updating.
* **Checked before use.** The image goes into the inactive app slot (1.875 MB in the `min_spiffs` partition table). The radio switches to it only if its SHA-256 matches and it has a valid ESP32 app header (`0xE9` magic and app descriptor). Otherwise nothing changes.
* **Rollback.** If the new firmware restarts more than 3 times before it has run for 30 seconds, the radio switches back to the previous firmware. This is done in software, so it works with any bootloader.

### Not covered

* Images are not signed. Anyone with a paired phone or a USB cable can install any firmware, as they already can with a USB flasher.
* Rollback relies on the new firmware reaching `setup()`. Firmware that hangs before that, without crashing, stays put until it is reflashed by USB.

## Protocol

Vendor commands `COMMAND_HOST_OTA` (0x11, phone to radio) and `COMMAND_OTA` (0x11, radio to phone). The first payload byte is the operation. All integers are little-endian.

```
host   -> QUERY  (0)  []
device -> QUERY       status, maxChunk(u16), slotSize(u32)
host   -> BEGIN  (1)  size(u32), sha256[32]
device -> BEGIN       status
host   -> DATA   (2)  offset(u32), bytes...    (in order, one chunk at a time)
device -> DATA        status, nextOffset(u32)
host   -> FINISH (3)  []
device -> FINISH      status                   (OK: restarts after 1 s)
host   -> ABORT  (4)  []
```

| Status | Name | Meaning |
| --- | --- | --- |
| 0 | OK | |
| 1 | NOT_AUTHORIZED | Unpaired Bluetooth connection; pair first |
| 2 | BUSY | Transmitting, or another session is updating |
| 3 | BAD_REQUEST | Malformed or out-of-sequence operation |
| 4 | TOO_LARGE | Image is bigger than the slot |
| 5 | OUT_OF_ORDER | Resend from `nextOffset` |
| 6 | FLASH_ERROR | Write to flash failed |
| 7 | VERIFY_FAILED | Hash mismatch or not an ESP32 app image |
| 8 | TIMEOUT | No data for 30 s; the update was abandoned |

`maxChunk` is currently 1024 bytes. The app waits 5 s for each reply and retries a chunk up to 3 times. If QUERY gets no reply, the radio's firmware doesn't support updates.

Implementation: `microcontroller-src/kv4p_ht_esp32_wroom_32/otaUpdate.h` and `android-src/.../radio/FirmwareOtaController.java`. Native tests: `microcontroller-src/test/test_ota`.
