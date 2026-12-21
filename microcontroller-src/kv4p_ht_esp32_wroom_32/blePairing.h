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

// Pairing phones with the radio, using Bluetooth LE's own bonding (LE Secure
// Connections, passkey entry). Included by protocol.h; the ESP32 glue that
// connects this to Bluedroid is in bleSecurity.h.
//
// The radio has no display, so it acts as a "display only" device and blinks
// its 6-digit passkey on the LEDs (pairingLed.h). The user types it into the
// phone's own Bluetooth pairing prompt. Both sides are then protected against
// someone in the middle, and nobody can bond without seeing the LED.
//
// New bonds are accepted only while the pairing window is open: for 2 minutes
// after power-on, after holding the button for 5 s with no host connected, or
// when a trusted host asks for it. Each window has a new random passkey, and
// closes after a successful pairing or 3 failed attempts.
//
// The controller encrypts a bonded link in hardware, so nothing in our frames
// changes and it costs no CPU here. A BLE link that completed bonding (or
// re-encrypted with an existing bond) is "trusted": it may change these
// settings and update firmware. USB is always trusted. With "require pairing"
// on, untrusted Bluetooth sessions get only a redacted HELLO and the security
// status; everything else they send is ignored. Bluetooth Classic can't show
// a passkey usefully, so it is never trusted and is refused while pairing is
// required.
//
//   host   -> COMMAND_HOST_SECURITY [op, args...]
//   device -> COMMAND_SECURITY      [op, status, flags, bondCount]
//     op 0 GET                 (any session)
//     op 1 SET_REQUIRE  [u8]   (trusted sessions)
//     op 2 FORGET_ALL          (trusted sessions; this link may drop afterwards)
//     op 3 OPEN_WINDOW         (trusted sessions; lets another phone pair)
//     flags: bit0 require pairing, bit1 this session trusted, bit2 window open

#include "pairingLed.h"

static constexpr uint32_t BLE_PAIR_WINDOW_MS = 120000;
static constexpr uint32_t BLE_PAIR_HOLD_MS = 5000;
static constexpr uint32_t BLE_PAIR_WINDOW_FLASH_MS = 1500;
static constexpr uint8_t BLE_PAIR_MAX_FAILURES = 3;

static constexpr uint8_t SECURITY_OP_GET = 0;
static constexpr uint8_t SECURITY_OP_SET_REQUIRE = 1;
static constexpr uint8_t SECURITY_OP_FORGET_ALL = 2;
static constexpr uint8_t SECURITY_OP_OPEN_WINDOW = 3;

static constexpr uint8_t SECURITY_STATUS_OK = 0;
static constexpr uint8_t SECURITY_STATUS_NOT_AUTHORIZED = 1;
static constexpr uint8_t SECURITY_STATUS_BAD_REQUEST = 2;
static constexpr uint8_t SECURITY_STATUS_STORAGE_ERROR = 3;

static constexpr uint8_t SECURITY_FLAG_REQUIRE_PAIRING = 1 << 0;
static constexpr uint8_t SECURITY_FLAG_SESSION_TRUSTED = 1 << 1;
static constexpr uint8_t SECURITY_FLAG_WINDOW_OPEN = 1 << 2;

struct BlePairingState {
  bool requirePairing;           // persisted (bleSecurity.h)
  volatile bool windowOpen;
  uint32_t windowOpenedMs;
  uint32_t windowUntilMs;
  uint32_t flashUntilMs;         // the LED flashes when a window opens
  uint32_t passkey;
  volatile uint8_t failures;
  // The current BLE connection. Set from the Bluetooth task.
  volatile bool linkConnected;
  volatile bool linkSecured;
  volatile bool pairingInProgress;
  volatile bool helloDue;        // link just became trusted: send a full HELLO
  bool forgetPending;            // FORGET_ALL runs after its reply is sent
  bool buttonWasDown;
  uint32_t buttonDownSinceMs;
  bool holdHandled;
};

BlePairingState blePairing = {};

// Set by bleSecurity.h on the radio, by the tests natively.
uint32_t (*blePairingRandom)() = nullptr;
void (*blePairingApplyPasskey)(uint32_t passkey) = nullptr;
bool (*blePairingSaveRequire)(bool require) = nullptr;
uint8_t (*blePairingBondCount)() = nullptr;
void (*blePairingForgetAll)() = nullptr;

inline void blePairingOpenWindow(uint32_t now) {
  uint32_t r = blePairingRandom != nullptr ? blePairingRandom() : 0;
  blePairing.passkey = r % 1000000;
  if (blePairingApplyPasskey != nullptr) blePairingApplyPasskey(blePairing.passkey);
  blePairing.failures = 0;
  blePairing.windowOpenedMs = now;
  blePairing.windowUntilMs = now + BLE_PAIR_WINDOW_MS;
  blePairing.flashUntilMs = now + BLE_PAIR_WINDOW_FLASH_MS;
  blePairing.windowOpen = true;
}

inline void blePairingCloseWindow() {
  blePairing.windowOpen = false;
}

// Bluetooth task: a phone asked to pair (bond). Only while the window is open.
inline bool blePairingAcceptRequest() {
  if (!blePairing.windowOpen) return false;
  blePairing.pairingInProgress = true;
  return true;
}

// Bluetooth task: pairing or re-encryption with an existing bond finished.
inline void blePairingAuthComplete(bool success) {
  bool wasPairing = blePairing.pairingInProgress;
  blePairing.pairingInProgress = false;
  if (success) {
    bool wasSecured = blePairing.linkSecured;
    blePairing.linkSecured = blePairing.linkConnected;
    if (!wasSecured && blePairing.linkSecured) blePairing.helloDue = true;
    if (wasPairing) blePairingCloseWindow();  // one new phone per window
    return;
  }
  blePairing.linkSecured = false;
  if (wasPairing && ++blePairing.failures >= BLE_PAIR_MAX_FAILURES) {
    blePairingCloseWindow();
  }
}

inline void blePairingConnected() {
  blePairing.linkConnected = true;
  blePairing.linkSecured = false;
  blePairing.pairingInProgress = false;
  blePairing.helloDue = false;
}

inline void blePairingDisconnected() {
  blePairing.linkConnected = false;
  blePairing.linkSecured = false;
  blePairing.pairingInProgress = false;
  blePairing.helloDue = false;
}

inline bool blePairingLinkTrusted() {
  return blePairing.linkConnected && blePairing.linkSecured;
}

// Call every loop. The button only opens the window while no host is connected,
// since a connected host makes it PTT.
inline void blePairingLoop(bool buttonDown, bool anyHostConnected) {
  uint32_t now = millis();
  if (blePairing.windowOpen && (int32_t)(now - blePairing.windowUntilMs) >= 0) {
    blePairingCloseWindow();
  }
  if (buttonDown && !anyHostConnected) {
    if (!blePairing.buttonWasDown) {
      blePairing.buttonDownSinceMs = now;
      blePairing.holdHandled = false;
    } else if (!blePairing.holdHandled && now - blePairing.buttonDownSinceMs >= BLE_PAIR_HOLD_MS) {
      blePairing.holdHandled = true;
      blePairingOpenWindow(now);
    }
  }
  blePairing.buttonWasDown = buttonDown && !anyHostConnected;
  if (blePairing.forgetPending) {
    blePairing.forgetPending = false;
    if (blePairingForgetAll != nullptr) blePairingForgetAll();
  }
}

// What the LEDs show while pairing. Returns false when pairing isn't showing.
inline bool blePairingLedState(uint32_t now, bool &on) {
  if ((int32_t)(blePairing.flashUntilMs - now) > 0) {
    on = (now / 100) % 2 == 0;  // a window just opened: fast blinking
    return true;
  }
  if (!blePairing.windowOpen) return false;
  uint8_t digits[PASSKEY_DIGITS];
  passkeyDigits(blePairing.passkey, digits);
  on = pairingLedFrame(digits, now - blePairing.flashUntilMs).on;
  return true;
}
