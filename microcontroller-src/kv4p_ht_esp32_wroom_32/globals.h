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
#include <driver/adc.h>

// RF module types
enum RfModuleType : uint8_t {
  RF_SA818_VHF = 0,
  RF_SA818_UHF = 1,
};

// Firmware audio hardware stays at 48 kHz. Audio frames on USB are 16 kHz 4-bit ADPCM.
#define AUDIO_SAMPLE_RATE 48000
#define AUDIO_WIRE_SAMPLE_RATE 16000
// IMA WAV ADPCM mono blocks contain an odd sample count. A 128-byte block decodes to 249 samples.
#define AUDIO_FRAME_SAMPLES_WIRE 249
#define AUDIO_FRAME_SAMPLES_48K 747
#define AUDIO_FRAME_BYTES 128
#define AUDIO_RESAMPLE_RATIO 3
#define AUDIO_DSP_ALIGN16 __attribute__((aligned(16)))

static constexpr uint16_t TX_AUDIO_TIMEOUT_FRAMES = 100;
static constexpr uint32_t TX_AUDIO_TIMEOUT_MS =
  (uint32_t)TX_AUDIO_TIMEOUT_FRAMES * AUDIO_FRAME_SAMPLES_WIRE * 1000 / AUDIO_WIRE_SAMPLE_RATE;

// Device names are shared by USB, Bluetooth Classic, and BLE. The longest
// generated name is "kv4p-vhf-XXXXXX" (16 characters), and BLE scan response
// data can carry at most 29 characters, so 24 leaves room without breaking
// advertising.
static constexpr size_t KV4P_DEVICE_NAME_MAX_LEN = 24;

inline uint32_t bluetoothDeviceId() {
  uint64_t mac = ESP.getEfuseMac();
  return (uint32_t)((mac >> 24) & 0xFFFFFF);
}

inline void formatDeviceName(char *out, size_t outSize, RfModuleType rfModuleType) {
  snprintf(out, outSize, "kv4p-%s-%06X",
           rfModuleType == RF_SA818_UHF ? "uhf" : "vhf",
           bluetoothDeviceId());
}

// AX.25 I2S tail lets the final samples drain from the six 512-sample DMA buffers.
static constexpr size_t TX_AFSK_BLOCK_SAMPLES = 256;
static constexpr float TX_AFSK_GAIN = 0.8f;
static constexpr float TX_AFSK_TAIL_SILENCE_MS = 70.0f;

// Maximum length of the frame
#define PROTO_MTU 2048

// KISS DATA carries an AX.25 frame without its on-air FCS.  APRS limits the
// AX.25 information field to 256 octets; the AX.25 address field permits a
// destination, source, and up to eight digipeaters.
static constexpr size_t AX25_MAX_ADDRESS_FIELDS = 10;
static constexpr size_t AX25_ADDRESS_FIELD_LEN = 7;
static constexpr size_t AX25_UI_HEADER_LEN = 2; // Control + PID
static constexpr size_t APRS_MAX_INFORMATION_FIELD_LEN = 256;
static constexpr size_t AX25_MAX_KISS_DATA_LEN =
  AX25_MAX_ADDRESS_FIELDS * AX25_ADDRESS_FIELD_LEN + AX25_UI_HEADER_LEN +
  APRS_MAX_INFORMATION_FIELD_LEN;

// Offset to make up for fact that sampling is slightly slower than requested, and we don't want underruns.
// But if this is set too high, then we get audio skips instead of underruns. So there's a sweet spot.
#define SAMPLING_RATE_OFFSET 0

// I2S audio sampling stuff
#define I2S_ADC_UNIT    ADC_UNIT_1
#define I2S_ADC_CHANNEL ADC1_CHANNEL_6

// Connections to radio module
#define DEFAULT_PIN_RF_RXD    16
#define DEFAULT_PIN_RF_TXD    17
#define DEFAULT_PIN_AUDIO_OUT 25  // This constant not used, just here for reference. GPIO 25 is implied by use of I2S_DAC_CHANNEL_RIGHT_EN.
#define DEFAULT_PIN_AUDIO_IN  34  // If this is changed, you may need to manually edit adc1_config_channel_atten() below too.
#define DEFAULT_PIN_PTT       18  // Keys up the radio module
#define DEFAULT_PIN_PD        19
#define DEFAULT_PIN_SQ        32  //
#define DEFAULT_PIN_PHYS_PTT1 5   // Optional physical button 1.
#define DEFAULT_PIN_PHYS_PTT2 33  // Optional physical button 2; reported separately.
#define DEFAULT_PIN_LED        2  // Built in LED
#define DEFAULT_PIN_PIXELS    13  // NeoPixel data pin
#define DEFAULT_PIN_HL        -1  // High/Low pin for the radio module. -1 means not used.
#define DEFAULT_VOLUME         8  // Default SA8x8 module audio volume

#define DEFAULT_ADC_BIAS_VOLTAGE     1.75
#define DEFAULT_ADC_ATTENUATION      ADC_ATTEN_DB_12
#define DEFAULT_RF_MODULE_TYPE       RF_SA818_VHF
#define DEFAULT_VOLUME               8
#define DEFAULT_STOPPED_COLOR        {0, 32, 0}

// Mode of the app, which is essentially a state machine
enum Mode {
  MODE_TX,
  MODE_RX,
  MODE_STOPPED
};
Mode mode = MODE_STOPPED;

// Current SQ status
bool squelched = false;
float txAudioLevel = 0.0f;


// Forward declarations
void setMode(Mode newMode);
Mode rxIdleMode();
void sendCurrentDeviceState();
void markDeviceStateDirty();
bool freeDv2400bEnabled();

struct [[gnu::packed]] RGBColor {
  uint8_t red;
  uint8_t green;
  uint8_t blue;
};

struct [[gnu::packed]] PinConfig {
  int8_t pinSq;
  int8_t pinRfModuleRxd;
  int8_t pinRfModuleTxd;
  int8_t pinAudioOut;
  int8_t pinAudioIn;
  int8_t pinPtt;
  int8_t pinPd;
  int8_t pinPttPhys1;
  int8_t pinPttPhys2;
  int8_t pinLed;
  int8_t pinPixels;
  int8_t pinHl;
};

struct [[gnu::packed]] FeatureFlags {
  bool hasHL: 1; // High/Low pin
  bool hasPhysPTT: 1; // PTT pin
};

struct [[gnu::packed]] HWConfig {
  PinConfig pins;
  FeatureFlags features;
  float adcBias;
  adc_atten_t adcAttenuation;
  uint8_t volume;
  RGBColor stoppedColor;
  RfModuleType rfModuleType;
};

HWConfig hw = {
  .pins = {
    .pinSq = DEFAULT_PIN_SQ,
    .pinRfModuleRxd = DEFAULT_PIN_RF_RXD,
    .pinRfModuleTxd = DEFAULT_PIN_RF_TXD,
    .pinAudioOut = DEFAULT_PIN_AUDIO_OUT,
    .pinAudioIn = DEFAULT_PIN_AUDIO_IN,
    .pinPtt = DEFAULT_PIN_PTT,
    .pinPd = DEFAULT_PIN_PD,
    .pinPttPhys1 = DEFAULT_PIN_PHYS_PTT1,
    .pinPttPhys2 = DEFAULT_PIN_PHYS_PTT2,
    .pinLed = DEFAULT_PIN_LED,
    .pinPixels = DEFAULT_PIN_PIXELS,
    .pinHl = DEFAULT_PIN_HL,
  },
  .features = {
    .hasHL = (DEFAULT_PIN_HL != -1),
    .hasPhysPTT = (DEFAULT_PIN_PHYS_PTT1 != -1 || DEFAULT_PIN_PHYS_PTT2 != -1)
  },
  .adcBias = DEFAULT_ADC_BIAS_VOLTAGE,
  .adcAttenuation = DEFAULT_ADC_ATTENUATION,
  .volume = DEFAULT_VOLUME,
  .stoppedColor = DEFAULT_STOPPED_COLOR,
  .rfModuleType = DEFAULT_RF_MODULE_TYPE
};
