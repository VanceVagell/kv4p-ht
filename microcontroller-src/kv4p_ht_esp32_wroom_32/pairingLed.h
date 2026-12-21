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

// How the radio shows its 6-digit Bluetooth passkey without a display: each
// digit is a run of blinks (1-9 blinks, 0 = 10 blinks), with a pause between
// digits and a longer pause before the code repeats. The built-in LED (on
// every board) and the RGB LED (if fitted) blink together. Plain C++ so the
// pattern can be tested natively.

#include <stdint.h>

static constexpr uint8_t PASSKEY_DIGITS = 6;
static constexpr uint32_t PAIR_BLINK_ON_MS = 250;
static constexpr uint32_t PAIR_BLINK_OFF_MS = 250;
static constexpr uint32_t PAIR_DIGIT_GAP_MS = 1500;
static constexpr uint32_t PAIR_CYCLE_PAUSE_MS = 4000;

inline uint8_t passkeyBlinks(uint8_t digit) {
  digit %= 10;
  return digit == 0 ? 10 : digit;
}

// Most significant digit first, as the phone shows and asks for it.
inline void passkeyDigits(uint32_t passkey, uint8_t out[PASSKEY_DIGITS]) {
  passkey %= 1000000;
  for (int i = PASSKEY_DIGITS - 1; i >= 0; i--) {
    out[i] = (uint8_t)(passkey % 10);
    passkey /= 10;
  }
}

inline uint32_t pairingDigitMs(uint8_t digit) {
  return (uint32_t)passkeyBlinks(digit) * (PAIR_BLINK_ON_MS + PAIR_BLINK_OFF_MS) - PAIR_BLINK_OFF_MS;
}

inline uint32_t pairingCycleMs(const uint8_t digits[PASSKEY_DIGITS]) {
  uint32_t cycle = PAIR_CYCLE_PAUSE_MS + (PASSKEY_DIGITS - 1) * PAIR_DIGIT_GAP_MS;
  for (int i = 0; i < PASSKEY_DIGITS; i++) cycle += pairingDigitMs(digits[i]);
  return cycle;
}

// What the LEDs show at time t (ms) into the passkey display.
struct PairingLedFrame {
  int8_t digit;  // index of the digit being shown, or -1 in a pause
  bool on;
};

inline PairingLedFrame pairingLedFrame(const uint8_t digits[PASSKEY_DIGITS], uint32_t t) {
  t %= pairingCycleMs(digits);
  for (int i = 0; i < PASSKEY_DIGITS; i++) {
    uint32_t len = pairingDigitMs(digits[i]);
    if (t < len) {
      return {(int8_t)i, t % (PAIR_BLINK_ON_MS + PAIR_BLINK_OFF_MS) < PAIR_BLINK_ON_MS};
    }
    t -= len;
    if (i < PASSKEY_DIGITS - 1) {
      if (t < PAIR_DIGIT_GAP_MS) return {-1, false};
      t -= PAIR_DIGIT_GAP_MS;
    }
  }
  return {-1, false};  // pause before repeating
}
