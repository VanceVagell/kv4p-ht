/*
KV4P-HT (see http://kv4p.com)
Copyright (C) 2025 Vance Vagell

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
#include <Preferences.h>
#include <cmath>
#include <cstdlib>
#include "globals.h"
#include "debug.h"

Preferences prefs;

// An unprovisioned board starts only its host transports.
bool hwConfigMissingAtBoot = false;

bool isHardwareConfigExists() {
  if (!prefs.begin("hwconfig", true)) return false;
  bool exists = prefs.getBool("HWCONFIG", false)
    && prefs.isKey("PIN_RF_RXD") && prefs.isKey("PIN_RF_TXD")
    && prefs.isKey("PIN_AUDIO_OUT") && prefs.isKey("PIN_AUDIO_IN")
    && prefs.isKey("PIN_PTT") && prefs.isKey("PIN_PD")
    && prefs.isKey("PIN_SQ") && prefs.isKey("PIN_PHYS_PTT1")
    && prefs.isKey("PIN_PHYS_PTT2") && prefs.isKey("PIN_PIXELS")
    && prefs.isKey("PIN_LED") && prefs.isKey("PIN_HL")
    && prefs.isKey("ADC_ATTEN") && prefs.isKey("ADC_BIAS")
    && prefs.isKey("STOPPED_COLOR")
    && prefs.isKey("RF_MODULE_TYPE");
  prefs.end();
  return exists;
} 

bool loadHardwareConfig() {
  if (!prefs.begin("hwconfig", true)) return false;
  hw.pins.pinRfModuleRxd   = prefs.getChar("PIN_RF_RXD", -1);
  hw.pins.pinRfModuleTxd   = prefs.getChar("PIN_RF_TXD", -1);
  hw.pins.pinAudioOut      = prefs.getChar("PIN_AUDIO_OUT", -1);
  hw.pins.pinAudioIn       = prefs.getChar("PIN_AUDIO_IN", -1);
  hw.pins.pinPtt           = prefs.getChar("PIN_PTT", -1);
  hw.pins.pinPd            = prefs.getChar("PIN_PD", -1);
  hw.pins.pinSq            = prefs.getChar("PIN_SQ", -1);
  hw.pins.pinPttPhys1      = prefs.getChar("PIN_PHYS_PTT1", -1);
  hw.pins.pinPttPhys2      = prefs.getChar("PIN_PHYS_PTT2", -1);
  hw.pins.pinPixels        = prefs.getChar("PIN_PIXELS", -1);
  hw.pins.pinLed           = prefs.getChar("PIN_LED", -1);
  hw.pins.pinHl            = prefs.getChar("PIN_HL", -1);
  hw.adcAttenuation        = (adc_atten_t) prefs.getChar("ADC_ATTEN", -1);
  String adcBiasText = prefs.getString("ADC_BIAS", "");
  char *end = nullptr;
  hw.adcBias = strtof(adcBiasText.c_str(), &end);
  bool biasValid = end != adcBiasText.c_str() && *end == '\0';
  bool colorValid = prefs.getBytes("STOPPED_COLOR", &hw.stoppedColor, sizeof(RGBColor)) == sizeof(RGBColor);
  // Production v1.x NVS images predate the VOLUME key.
  hw.volume                = prefs.getChar("VOLUME", 8);
  hw.rfModuleType          = (RfModuleType) prefs.getUChar("RF_MODULE_TYPE", RF_MODULE_UNKNOWN);
  prefs.end();
  return biasValid && colorValid;
}

bool validHardwareConfigPin(int8_t pin, bool output, bool optional = false) {
  if (optional && pin == -1) return true;
  return pin >= 0 && pin <= 39 && (pin < 6 || pin > 11)
    && (!output || pin <= 33);
}

bool validHardwareConfig(const HardwareConfigPayload &config) {
  const PinConfig &pins = config.pins;
  return validHardwareConfigPin(pins.pinRfModuleRxd, false)
    && validHardwareConfigPin(pins.pinRfModuleTxd, true)
    && pins.pinAudioOut == 25 && pins.pinAudioIn == 34
    && validHardwareConfigPin(pins.pinPtt, true)
    && validHardwareConfigPin(pins.pinPd, true)
    && validHardwareConfigPin(pins.pinSq, false)
    && validHardwareConfigPin(pins.pinPttPhys1, false, true)
    && validHardwareConfigPin(pins.pinPttPhys2, false, true)
    && validHardwareConfigPin(pins.pinPixels, true)
    && validHardwareConfigPin(pins.pinLed, true)
    && validHardwareConfigPin(pins.pinHl, true, true)
    && std::isfinite(config.adcBias) && config.adcBias >= 0.0f && config.adcBias <= 3.3f
    && config.adcAttenuation <= 3
    && config.volume >= 1 && config.volume <= 8
    && (config.rfModuleType == RF_SA818_VHF || config.rfModuleType == RF_SA818_UHF);
}

bool saveHardwareConfig(const HardwareConfigPayload &config) {
  if (!prefs.begin("hwconfig", false)) return false;
  bool saved = prefs.clear();
  saved &= prefs.putChar("PIN_RF_RXD", config.pins.pinRfModuleRxd) == 1;
  saved &= prefs.putChar("PIN_RF_TXD", config.pins.pinRfModuleTxd) == 1;
  saved &= prefs.putChar("PIN_AUDIO_OUT", config.pins.pinAudioOut) == 1;
  saved &= prefs.putChar("PIN_AUDIO_IN", config.pins.pinAudioIn) == 1;
  saved &= prefs.putChar("PIN_PTT", config.pins.pinPtt) == 1;
  saved &= prefs.putChar("PIN_PD", config.pins.pinPd) == 1;
  saved &= prefs.putChar("PIN_SQ", config.pins.pinSq) == 1;
  saved &= prefs.putChar("PIN_PHYS_PTT1", config.pins.pinPttPhys1) == 1;
  saved &= prefs.putChar("PIN_PHYS_PTT2", config.pins.pinPttPhys2) == 1;
  saved &= prefs.putChar("PIN_PIXELS", config.pins.pinPixels) == 1;
  saved &= prefs.putChar("PIN_LED", config.pins.pinLed) == 1;
  saved &= prefs.putChar("PIN_HL", config.pins.pinHl) == 1;
  saved &= prefs.putChar("ADC_ATTEN", config.adcAttenuation) == 1;
  saved &= prefs.putString("ADC_BIAS", String(config.adcBias, 6)) > 0;
  saved &= prefs.putBytes("STOPPED_COLOR", &config.stoppedColor, sizeof(RGBColor)) == sizeof(RGBColor);
  saved &= prefs.putChar("VOLUME", static_cast<int8_t>(config.volume)) == 1;
  saved &= prefs.putUChar("RF_MODULE_TYPE", config.rfModuleType) == 1;
  if (saved) saved = prefs.putBool("HWCONFIG", true) == 1;
  prefs.end();
  return saved;
}

void inline boardSetup() {
  hwConfigMissingAtBoot = !isHardwareConfigExists();
  if (hwConfigMissingAtBoot) {
    return;
  }
  bool loaded = loadHardwareConfig();
  HardwareConfigPayload config = {
    hw.pins, hw.adcBias, static_cast<uint8_t>(hw.adcAttenuation), hw.volume,
    hw.stoppedColor, static_cast<uint8_t>(hw.rfModuleType)
  };
  hwConfigMissingAtBoot = !loaded || !validHardwareConfig(config);
  if (hwConfigMissingAtBoot) {
    hw.rfModuleType = RF_MODULE_UNKNOWN;
    return;
  }
  // Set up the hardware features
  hw.features.hasHL = (hw.pins.pinHl != -1);
  hw.features.hasPhysPTT = (hw.pins.pinPttPhys1 != -1 || hw.pins.pinPttPhys2 != -1);
}
