#pragma once

#include <BLEOTA.h>
#include <esp_bt.h>
#include <esp_ota_ops.h>
#include <esp_rom_sys.h>

// RTC no-init survives esp_restart(), but may contain garbage at power-on.
RTC_NOINIT_ATTR static volatile uint32_t otaRequest;
static constexpr uint32_t OTA_MAGIC = 0x4B564F54;

void restartForOta() {
  otaRequest = OTA_MAGIC;
  ESP.restart();
}

struct OtaTimeout : BLEOTACallbacks {
  uint32_t lastActivity = millis();
  bool transferring = false;

  void beforeStartOTA() override {
    lastActivity = millis();
    transferring = true;
  }
  void beforeStartSPIFFS() override { beforeStartOTA(); }
  void afterStop() override {}
  void afterAbort() override {}
};

void enterOtaIfRequested(const char *name) {
  bool requested = esp_reset_reason() == ESP_RST_SW && otaRequest == OTA_MAGIC;
  otaRequest = 0;
  if (!requested) return;

  // Leave the radio pins high-impedance to keep the module powered down.
  esp_rom_printf("%s in OTA mode on %s\n", name, esp_ota_get_running_partition()->label);
  // Keep Classic Bluetooth memory available for BLEOTA's zlib decoder.
  esp_bt_controller_mem_release(ESP_BT_MODE_CLASSIC_BT);
  esp_bt_controller_config_t config = BT_CONTROLLER_INIT_CONFIG_DEFAULT();
  config.mode = ESP_BT_MODE_BLE;
  if (esp_bt_controller_init(&config) != ESP_OK ||
      esp_bt_controller_enable(ESP_BT_MODE_BLE) != ESP_OK) ESP.restart();

  // Allocate the sector buffer only in OTA mode, off the Arduino task stack.
  auto *ota = new BLEOTAClass();
  BLEDevice::init(name);
  BLEDevice::setMTU(517);
  ota->begin(BLEDevice::createServer());
  OtaTimeout timer;
  ota->setCallbacks(&timer);
  ota->init();
  BLEAdvertising *advertising = BLEDevice::getAdvertising();
  advertising->addServiceUUID(ota->getBLEOTAuuid());
  advertising->setScanResponse(true);
  advertising->start();

  float progress = 0;
  for (;;) {
    ota->process(); // Dispatch callbacks and reboot on success.
    float current = timer.transferring ? ota->progress() : 0;
    if (current != progress) {
      progress = current;
      timer.lastActivity = millis();
    }
    if (millis() - timer.lastActivity >= (timer.transferring ? 30000 : 120000)) ESP.restart();
    delay(50);
  }
}
