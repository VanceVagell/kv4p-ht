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

// Small streaming SHA-256 (FIPS 180-4), used to check firmware images before
// switching to them. Plain C++ so the same code runs in the native tests.

#include <stddef.h>
#include <stdint.h>
#include <string.h>

namespace kv4psha {

static constexpr size_t SHA256_LEN = 32;

struct Sha256 {
  uint32_t state[8];
  uint64_t bitLen;
  uint8_t block[64];
  size_t blockLen;
};

namespace detail {
static constexpr uint32_t K[64] = {
  0x428a2f98, 0x71374491, 0xb5c0fbcf, 0xe9b5dba5, 0x3956c25b, 0x59f111f1, 0x923f82a4, 0xab1c5ed5,
  0xd807aa98, 0x12835b01, 0x243185be, 0x550c7dc3, 0x72be5d74, 0x80deb1fe, 0x9bdc06a7, 0xc19bf174,
  0xe49b69c1, 0xefbe4786, 0x0fc19dc6, 0x240ca1cc, 0x2de92c6f, 0x4a7484aa, 0x5cb0a9dc, 0x76f988da,
  0x983e5152, 0xa831c66d, 0xb00327c8, 0xbf597fc7, 0xc6e00bf3, 0xd5a79147, 0x06ca6351, 0x14292967,
  0x27b70a85, 0x2e1b2138, 0x4d2c6dfc, 0x53380d13, 0x650a7354, 0x766a0abb, 0x81c2c92e, 0x92722c85,
  0xa2bfe8a1, 0xa81a664b, 0xc24b8b70, 0xc76c51a3, 0xd192e819, 0xd6990624, 0xf40e3585, 0x106aa070,
  0x19a4c116, 0x1e376c08, 0x2748774c, 0x34b0bcb5, 0x391c0cb3, 0x4ed8aa4a, 0x5b9cca4f, 0x682e6ff3,
  0x748f82ee, 0x78a5636f, 0x84c87814, 0x8cc70208, 0x90befffa, 0xa4506ceb, 0xbef9a3f7, 0xc67178f2,
};

inline uint32_t rotr(uint32_t x, int n) { return (x >> n) | (x << (32 - n)); }

inline void compress(Sha256 &s, const uint8_t *p) {
  uint32_t w[64];
  for (int i = 0; i < 16; i++) {
    w[i] = ((uint32_t)p[4 * i] << 24) | ((uint32_t)p[4 * i + 1] << 16)
         | ((uint32_t)p[4 * i + 2] << 8) | (uint32_t)p[4 * i + 3];
  }
  for (int i = 16; i < 64; i++) {
    uint32_t s0 = rotr(w[i - 15], 7) ^ rotr(w[i - 15], 18) ^ (w[i - 15] >> 3);
    uint32_t s1 = rotr(w[i - 2], 17) ^ rotr(w[i - 2], 19) ^ (w[i - 2] >> 10);
    w[i] = w[i - 16] + s0 + w[i - 7] + s1;
  }
  uint32_t a = s.state[0], b = s.state[1], c = s.state[2], d = s.state[3];
  uint32_t e = s.state[4], f = s.state[5], g = s.state[6], h = s.state[7];
  for (int i = 0; i < 64; i++) {
    uint32_t t1 = h + (rotr(e, 6) ^ rotr(e, 11) ^ rotr(e, 25)) + ((e & f) ^ (~e & g)) + K[i] + w[i];
    uint32_t t2 = (rotr(a, 2) ^ rotr(a, 13) ^ rotr(a, 22)) + ((a & b) ^ (a & c) ^ (b & c));
    h = g; g = f; f = e; e = d + t1; d = c; c = b; b = a; a = t1 + t2;
  }
  s.state[0] += a; s.state[1] += b; s.state[2] += c; s.state[3] += d;
  s.state[4] += e; s.state[5] += f; s.state[6] += g; s.state[7] += h;
}
}  // namespace detail

inline void sha256Begin(Sha256 &s) {
  static constexpr uint32_t IV[8] = {0x6a09e667, 0xbb67ae85, 0x3c6ef372, 0xa54ff53a,
                                     0x510e527f, 0x9b05688c, 0x1f83d9ab, 0x5be0cd19};
  memcpy(s.state, IV, sizeof(IV));
  s.bitLen = 0;
  s.blockLen = 0;
}

inline void sha256Update(Sha256 &s, const uint8_t *data, size_t len) {
  s.bitLen += (uint64_t)len * 8;
  while (len > 0) {
    size_t n = 64 - s.blockLen;
    if (n > len) n = len;
    memcpy(s.block + s.blockLen, data, n);
    s.blockLen += n;
    data += n;
    len -= n;
    if (s.blockLen == 64) {
      detail::compress(s, s.block);
      s.blockLen = 0;
    }
  }
}

inline void sha256Finish(Sha256 &s, uint8_t out[SHA256_LEN]) {
  uint64_t bitLen = s.bitLen;
  uint8_t pad = 0x80;
  sha256Update(s, &pad, 1);
  uint8_t zero = 0;
  while (s.blockLen != 56) sha256Update(s, &zero, 1);
  uint8_t lenBytes[8];
  for (int i = 0; i < 8; i++) lenBytes[i] = (uint8_t)(bitLen >> (56 - 8 * i));
  sha256Update(s, lenBytes, 8);
  for (int i = 0; i < 8; i++) {
    out[4 * i] = (uint8_t)(s.state[i] >> 24);
    out[4 * i + 1] = (uint8_t)(s.state[i] >> 16);
    out[4 * i + 2] = (uint8_t)(s.state[i] >> 8);
    out[4 * i + 3] = (uint8_t)s.state[i];
  }
}

inline void sha256(const uint8_t *data, size_t len, uint8_t out[SHA256_LEN]) {
  Sha256 s;
  sha256Begin(s);
  sha256Update(s, data, len);
  sha256Finish(s, out);
}

}  // namespace kv4psha
