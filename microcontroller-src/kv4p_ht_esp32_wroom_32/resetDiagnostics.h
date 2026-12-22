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
#include <stdarg.h>
#include "globals.h"

#include <esp_system.h>
#if CONFIG_ESP_COREDUMP_ENABLE_TO_FLASH && CONFIG_ESP_COREDUMP_DATA_FORMAT_ELF && CONFIG_IDF_TARGET_ESP32
#include <esp_core_dump.h>
#endif

namespace ResetDiagnostics {
static const char *resetReason = "Unknown";
static char dump[384];
static_assert(sizeof(dump) <= PROTO_MTU, "Crash report must fit one frame");

inline void __attribute__((format(printf, 1, 2))) append(const char *format, ...) {
  const size_t used = strlen(dump);
  va_list args;
  va_start(args, format);
  vsnprintf(dump + used, sizeof(dump) - used, format, args);
  va_end(args);
}

inline void appendBacktrace(const uint32_t *addresses, size_t depth, bool corrupted) {
  append("\nStored backtrace%s:", corrupted ? " (corrupted)" : "");
  for (size_t i = 0; i < depth && i < 16; ++i) {
    append(" 0x%08x", (unsigned)addresses[i]);
  }
}

inline const char *resetReasonName(esp_reset_reason_t reason) {
  switch (reason) {
    case ESP_RST_POWERON: return "Power on";
    case ESP_RST_EXT: return "External pin";
    case ESP_RST_SW: return "Software";
    case ESP_RST_PANIC: return "Exception/panic";
    case ESP_RST_INT_WDT: return "Interrupt watchdog";
    case ESP_RST_TASK_WDT: return "Task watchdog";
    case ESP_RST_WDT: return "Other watchdog";
    case ESP_RST_DEEPSLEEP: return "Deep sleep wake";
    case ESP_RST_BROWNOUT: return "Brownout";
    case ESP_RST_SDIO: return "SDIO";
    default: return "Unknown";
  }
}

inline void setupCrashReport() {
  const esp_reset_reason_t reason = esp_reset_reason();
  resetReason = resetReasonName(reason);
  dump[0] = '\0';
  if (reason != ESP_RST_PANIC && reason != ESP_RST_INT_WDT &&
      reason != ESP_RST_TASK_WDT && reason != ESP_RST_WDT) {
    return;
  }

  // The flash image can predate this reset and even the running firmware.
  append("Reset reason: %s\nStored core dump: ", resetReason);
#if CONFIG_ESP_COREDUMP_ENABLE_TO_FLASH && CONFIG_ESP_COREDUMP_DATA_FORMAT_ELF && CONFIG_IDF_TARGET_ESP32
  size_t address, size;
  esp_err_t err = esp_core_dump_image_get(&address, &size);
  if (err == ESP_ERR_NOT_FOUND || (err == ESP_OK && size == 0)) {
    append("none");
    return;
  }
  if (err == ESP_OK) {
    err = esp_core_dump_image_check();
  }
  if (err != ESP_OK) {
    append("invalid or unreadable (%s)", esp_err_to_name(err));
    return;
  }

  esp_core_dump_summary_t summary = {};
  err = esp_core_dump_get_summary(&summary);
  if (err != ESP_OK) {
    append("summary unavailable (%s)", esp_err_to_name(err));
    return;
  }
  append("task=%.16s pc=0x%08x cause=%u vaddr=0x%08x ELF SHA256=%.*s",
         summary.exc_task, (unsigned)summary.exc_pc, (unsigned)summary.ex_info.exc_cause,
         (unsigned)summary.ex_info.exc_vaddr, CONFIG_APP_RETRIEVE_LEN_ELF_SHA,
         (const char *)summary.app_elf_sha256);
  const auto &bt = summary.exc_bt_info;
  if (bt.depth || bt.corrupted) {
    appendBacktrace(bt.bt, bt.depth, bt.corrupted);
  }
#else
  append("unsupported");
#endif
}

}  // namespace ResetDiagnostics
