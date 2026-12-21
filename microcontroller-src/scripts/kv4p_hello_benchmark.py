#!/usr/bin/env python3
"""Measure ESP32 reset-release to a complete USB KISS HELLO frame."""

import argparse
import csv
import datetime
import struct
import time

import serial


def read_hello(port, timeout_s):
    frame = bytearray()
    escaped = False
    bytes_read = 0
    deadline = time.perf_counter() + timeout_s
    while time.perf_counter() < deadline:
        data = port.read(1)
        if not data:
            continue
        bytes_read += 1
        byte = data[0]
        if byte == 0xC0:
            if len(frame) >= 10 and frame[:7] == b"\x06KV4P\x01\x06":
                return struct.unpack_from("<H", frame, 7)[0], frame[9], bytes_read
            frame.clear()
            escaped = False
        elif escaped:
            frame.append(0xC0 if byte == 0xDC else 0xDB if byte == 0xDD else byte)
            escaped = False
        elif byte == 0xDB:
            escaped = True
        else:
            frame.append(byte)
    return None, None, bytes_read


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--port", required=True)
    parser.add_argument("--csv", required=True)
    parser.add_argument("--attempts", type=int, default=100)
    parser.add_argument("--timeout", type=float, default=15.0)
    args = parser.parse_args()

    port = serial.Serial(port=None, baudrate=115200, timeout=0.05)
    port.dtr = False  # GPIO0 stays high, so EN release boots the application.
    port.rts = False
    port.port = args.port
    port.open()
    fields = ["trial", "elapsed_ms", "firmware_ver", "radio_status", "bytes_read", "started_utc"]
    try:
        with open(args.csv, "w", newline="") as output:
            writer = csv.DictWriter(output, fieldnames=fields)
            writer.writeheader()
            for trial in range(1, args.attempts + 1):
                port.rts = True  # Hold EN low.
                time.sleep(0.12)
                port.reset_input_buffer()
                started_utc = datetime.datetime.now(datetime.timezone.utc).isoformat()
                port.rts = False
                start_ns = time.perf_counter_ns()
                version, status, bytes_read = read_hello(port, args.timeout)
                elapsed_ms = (time.perf_counter_ns() - start_ns) / 1_000_000
                row = {
                    "trial": trial,
                    "elapsed_ms": f"{elapsed_ms:.3f}" if version is not None else "",
                    "firmware_ver": version if version is not None else "",
                    "radio_status": chr(status) if status is not None else "",
                    "bytes_read": bytes_read,
                    "started_utc": started_utc,
                }
                writer.writerow(row)
                output.flush()
                print(f"{trial}/{args.attempts}: {row['elapsed_ms'] or 'TIMEOUT'} ms, "
                      f"version={row['firmware_ver']}, radio={row['radio_status']}, "
                      f"bytes={bytes_read}", flush=True)
                time.sleep(0.1)
    finally:
        port.rts = False
        port.close()


if __name__ == "__main__":
    main()
