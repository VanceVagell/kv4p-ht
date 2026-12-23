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
#include "board.h"
#include "state.h"

float moduleDefaultRadioFreq();
float clampModuleRadioFreq(float freq);
bool isModuleRadioFreq(float freq);
bool radioConfigReady();

const uint32_t RADIO_STATE_SAVE_DELAY_MS = 1500;
HostDesiredState persistedState = {};
HostDesiredState lastObservedRadioState = {};
uint32_t desiredRadioStateChangedAtMs = 0;

void nvsRadioParamsSetup() {
  prefs.begin("radio", true);
  uint16_t flags = desiredState.flags;
  flags &= ~(HOST_STATE_RADIO_CONFIG_VALID | HOST_STATE_HIGH_POWER | HOST_STATE_RSSI_ENABLED | HOST_STATE_FILTER_PRE | HOST_STATE_FILTER_HIGH | HOST_STATE_FILTER_LOW | HOST_STATE_TX_ALLOWED);
  flags |= HOST_STATE_RADIO_CONFIG_VALID;
  desiredState.bw = prefs.getUChar("bw", 1);
  desiredState.freq_tx = prefs.getFloat("freq_tx", moduleDefaultRadioFreq());
  desiredState.freq_rx = prefs.getFloat("freq_rx", moduleDefaultRadioFreq());
  desiredState.ctcss_tx = prefs.getUChar("ctcss_tx", 0);
  desiredState.squelch = prefs.getUChar("squelch", 0);
  desiredState.ctcss_rx = prefs.getUChar("ctcss_rx", 0);
  desiredState.memoryId = prefs.getInt("memory_id", -1);
  if (!isModuleRadioFreq(desiredState.freq_tx) || !isModuleRadioFreq(desiredState.freq_rx)) {
    desiredState.freq_tx = clampModuleRadioFreq(desiredState.freq_tx);
    desiredState.freq_rx = clampModuleRadioFreq(desiredState.freq_rx);
    desiredState.memoryId = -1;
  }
  if (prefs.getBool("high", true)) {
    flags |= HOST_STATE_HIGH_POWER;
  }
  if (prefs.getBool("rssi", true)) {
    flags |= HOST_STATE_RSSI_ENABLED;
  }
  if (prefs.getBool("flt_pre", false)) {
    flags |= HOST_STATE_FILTER_PRE;
  }
  if (prefs.getBool("flt_high", false)) {
    flags |= HOST_STATE_FILTER_HIGH;
  }
  if (prefs.getBool("flt_low", false)) {
    flags |= HOST_STATE_FILTER_LOW;
  }
  if (prefs.getBool("tx_allowed", false)) {
    flags |= HOST_STATE_TX_ALLOWED;
  }
  desiredState.flags = flags;
  desiredState.sequence = 0;
  desiredState.flags &= ~(HOST_STATE_PTT_REQUESTED | HOST_STATE_SESSION_FLAG_MASK);
  lastObservedRadioState = desiredState;
  persistedState = desiredState;
  prefs.end();
}

uint16_t persistedStateFlags(uint16_t flags) {
  return flags & (HOST_STATE_RADIO_CONFIG_VALID | HOST_STATE_HIGH_POWER | HOST_STATE_RSSI_ENABLED | HOST_STATE_FILTER_PRE | HOST_STATE_FILTER_HIGH | HOST_STATE_FILTER_LOW | HOST_STATE_TX_ALLOWED);
}

bool samePersistedRadioState(const HostDesiredState &a, const HostDesiredState &b) {
  return a.bw == b.bw
    && a.freq_tx == b.freq_tx
    && a.freq_rx == b.freq_rx
    && a.ctcss_tx == b.ctcss_tx
    && a.squelch == b.squelch
    && a.ctcss_rx == b.ctcss_rx
    && a.memoryId == b.memoryId
    && persistedStateFlags(a.flags) == persistedStateFlags(b.flags);
}

void nvsRadioParamsLoop() {
  if (!samePersistedRadioState(lastObservedRadioState, desiredState)) {
    lastObservedRadioState = desiredState;
    desiredRadioStateChangedAtMs = millis();
    return;
  }

  // Coalesce rapid frequency changes before writing flash, including scan steps.
  if (mode == MODE_TX || samePersistedRadioState(persistedState, desiredState) ||
      (uint32_t)(millis() - desiredRadioStateChangedAtMs) < RADIO_STATE_SAVE_DELAY_MS ||
      !radioConfigReady()) {
    return;
  }
  if (!prefs.begin("radio", false)) return;
  if (persistedState.bw != desiredState.bw) prefs.putUChar("bw", desiredState.bw);
  if (persistedState.freq_tx != desiredState.freq_tx) prefs.putFloat("freq_tx", desiredState.freq_tx);
  if (persistedState.freq_rx != desiredState.freq_rx) prefs.putFloat("freq_rx", desiredState.freq_rx);
  if (persistedState.ctcss_tx != desiredState.ctcss_tx) prefs.putUChar("ctcss_tx", desiredState.ctcss_tx);
  if (persistedState.squelch != desiredState.squelch) prefs.putUChar("squelch", desiredState.squelch);
  if (persistedState.ctcss_rx != desiredState.ctcss_rx) prefs.putUChar("ctcss_rx", desiredState.ctcss_rx);
  if (persistedState.memoryId != desiredState.memoryId) prefs.putInt("memory_id", desiredState.memoryId);
  if ((persistedState.flags ^ desiredState.flags) & HOST_STATE_HIGH_POWER)
    prefs.putBool("high", (desiredState.flags & HOST_STATE_HIGH_POWER) != 0);
  if ((persistedState.flags ^ desiredState.flags) & HOST_STATE_RSSI_ENABLED)
    prefs.putBool("rssi", (desiredState.flags & HOST_STATE_RSSI_ENABLED) != 0);
  if ((persistedState.flags ^ desiredState.flags) & HOST_STATE_FILTER_PRE)
    prefs.putBool("flt_pre", (desiredState.flags & HOST_STATE_FILTER_PRE) != 0);
  if ((persistedState.flags ^ desiredState.flags) & HOST_STATE_FILTER_HIGH)
    prefs.putBool("flt_high", (desiredState.flags & HOST_STATE_FILTER_HIGH) != 0);
  if ((persistedState.flags ^ desiredState.flags) & HOST_STATE_FILTER_LOW)
    prefs.putBool("flt_low", (desiredState.flags & HOST_STATE_FILTER_LOW) != 0);
  if ((persistedState.flags ^ desiredState.flags) & HOST_STATE_TX_ALLOWED)
    prefs.putBool("tx_allowed", (desiredState.flags & HOST_STATE_TX_ALLOWED) != 0);
  prefs.end();
  persistedState = desiredState;
}
