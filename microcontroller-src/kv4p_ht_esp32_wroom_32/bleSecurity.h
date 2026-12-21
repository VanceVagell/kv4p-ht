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

// Connects blePairing.h to Bluedroid: LE Secure Connections with passkey entry
// (the radio is "display only"), bonds kept by Bluedroid in NVS, and the
// "require pairing" setting in NVS. Call bleSecuritySetup() after BLE is up.

#include <BLEDevice.h>
#include <Preferences.h>
#include <esp_gap_ble_api.h>
#include <BLESecurity.h>
#include <esp_system.h>
#include "blePairing.h"

class Kv4pBleSecurityCallbacks : public BLESecurityCallbacks {
public:
  // The radio displays its passkey; it is never asked to enter one.
  uint32_t onPassKeyRequest() override { return 0; }
  void onPassKeyNotify(uint32_t) override { blePairing.pairingInProgress = true; }
  // The phone asked to pair: only while the pairing window is open.
  bool onSecurityRequest() override { return blePairingAcceptRequest(); }
  void onAuthenticationComplete(esp_ble_auth_cmpl_t cmpl) override {
    blePairingAuthComplete(cmpl.success);
  }
  // Numeric comparison isn't used (the radio has no yes/no input).
  bool onConfirmPIN(uint32_t) override { return false; }
};

inline Kv4pBleSecurityCallbacks &bleSecurityCallbacks() {
  static Kv4pBleSecurityCallbacks callbacks;
  return callbacks;
}

inline uint32_t bleSecurityRandom() { return esp_random(); }

inline void bleSecurityApplyPasskey(uint32_t passkey) {
  esp_ble_gap_set_security_param(ESP_BLE_SM_SET_STATIC_PASSKEY, &passkey, sizeof(passkey));
}

inline bool bleSecuritySaveRequire(bool require) {
  Preferences prefs;
  if (!prefs.begin("kv4p-ble", false)) return false;
  bool ok = prefs.putBool("require", require) > 0;
  prefs.end();
  return ok;
}

inline uint8_t bleSecurityBondCount() {
  int n = esp_ble_get_bond_device_num();
  return n < 0 ? 0 : (n > 255 ? 255 : (uint8_t)n);
}

inline void bleSecurityForgetAll() {
  int n = esp_ble_get_bond_device_num();
  if (n <= 0) return;
  esp_ble_bond_dev_t *list = (esp_ble_bond_dev_t *)malloc(sizeof(esp_ble_bond_dev_t) * n);
  if (list == nullptr) return;
  if (esp_ble_get_bond_device_list(&n, list) == ESP_OK) {
    for (int i = 0; i < n; i++) {
      esp_ble_remove_bond_device(list[i].bd_addr);
    }
  }
  free(list);
}

// Bluetooth task: a client connected. With pairing required, ask it to
// encrypt right away; a bonded phone does so silently, any other phone gets
// its pairing prompt (which only succeeds while the window is open).
inline void bleSecurityClientConnected(const uint8_t remoteAddress[6]) {
  blePairingConnected();
  if (blePairing.requirePairing) {
    esp_bd_addr_t addr;
    memcpy(addr, remoteAddress, sizeof(addr));
    esp_ble_set_encryption(addr, ESP_BLE_SEC_ENCRYPT_MITM);
  }
}

inline void bleSecurityClientDisconnected() {
  blePairingDisconnected();
}

inline void bleSecuritySetup() {
  Preferences prefs;
  if (prefs.begin("kv4p-ble", true)) {
    blePairing.requirePairing = prefs.getBool("require", false);
    prefs.end();
  }
  // LE Secure Connections, man-in-the-middle protection, bonding. Pairing
  // without passkey protection ("Just Works") is refused.
  esp_ble_auth_req_t auth = ESP_LE_AUTH_REQ_SC_MITM_BOND;
  esp_ble_io_cap_t ioCap = ESP_IO_CAP_OUT;
  uint8_t keySize = 16;
  uint8_t keys = ESP_BLE_ENC_KEY_MASK | ESP_BLE_ID_KEY_MASK;
  uint8_t onlySpecified = ESP_BLE_ONLY_ACCEPT_SPECIFIED_AUTH_ENABLE;
  esp_ble_gap_set_security_param(ESP_BLE_SM_AUTHEN_REQ_MODE, &auth, sizeof(auth));
  esp_ble_gap_set_security_param(ESP_BLE_SM_IOCAP_MODE, &ioCap, sizeof(ioCap));
  esp_ble_gap_set_security_param(ESP_BLE_SM_MAX_KEY_SIZE, &keySize, sizeof(keySize));
  esp_ble_gap_set_security_param(ESP_BLE_SM_SET_INIT_KEY, &keys, sizeof(keys));
  esp_ble_gap_set_security_param(ESP_BLE_SM_SET_RSP_KEY, &keys, sizeof(keys));
  esp_ble_gap_set_security_param(ESP_BLE_SM_ONLY_ACCEPT_SPECIFIED_SEC_AUTH, &onlySpecified, sizeof(onlySpecified));
  BLEDevice::setSecurityCallbacks(&bleSecurityCallbacks());

  blePairingRandom = &bleSecurityRandom;
  blePairingApplyPasskey = &bleSecurityApplyPasskey;
  blePairingSaveRequire = &bleSecuritySaveRequire;
  blePairingBondCount = &bleSecurityBondCount;
  blePairingForgetAll = &bleSecurityForgetAll;
}
