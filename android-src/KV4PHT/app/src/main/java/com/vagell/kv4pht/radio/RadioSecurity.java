/*
kv4p HT (see http://kv4p.com)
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
package com.vagell.kv4pht.radio;

import java.nio.ByteBuffer;

import lombok.Value;

/**
 * Pairing with the radio (the firmware's blePairing.h). Pairing is ordinary
 * Bluetooth LE bonding with a passkey: the radio blinks a 6-digit code on its
 * LEDs and the phone's own pairing prompt asks for it. A paired (bonded and
 * encrypted) link, or USB, is "trusted" and may change these settings and
 * update the firmware.
 */
public final class RadioSecurity {
    public static final int OP_GET = 0;
    public static final int OP_SET_REQUIRE = 1;
    public static final int OP_FORGET_ALL = 2;
    public static final int OP_OPEN_WINDOW = 3;

    public static final int STATUS_OK = 0;
    public static final int STATUS_NOT_AUTHORIZED = 1;
    public static final int STATUS_BAD_REQUEST = 2;
    public static final int STATUS_STORAGE_ERROR = 3;

    static final int FLAG_REQUIRE_PAIRING = 1;
    static final int FLAG_SESSION_TRUSTED = 1 << 1;
    static final int FLAG_WINDOW_OPEN = 1 << 2;

    private RadioSecurity() {}

    /** What the radio last said about pairing. */
    @Value
    public static class Status {
        /** The radio refuses unpaired Bluetooth connections. */
        boolean requirePairing;
        /** This connection is paired (or USB), so it may change settings and update firmware. */
        boolean trusted;
        /** The radio is accepting new pairings right now (its LEDs blink the passkey). */
        boolean windowOpen;
        /** How many phones are paired with the radio. */
        int pairedPhones;
    }

    /** One COMMAND_SECURITY reply: [op, status, flags, bondCount]. */
    @Value
    public static class Reply {
        int op;
        int status;
        Status state;

        static Reply parse(ByteBuffer buf, int offset, int len) {
            if (buf == null || len < 4 || offset < 0 || buf.limit() < offset + 4) {
                return null;
            }
            int flags = buf.get(offset + 2) & 0xFF;
            return new Reply(buf.get(offset) & 0xFF, buf.get(offset + 1) & 0xFF,
                new Status((flags & FLAG_REQUIRE_PAIRING) != 0, (flags & FLAG_SESSION_TRUSTED) != 0,
                    (flags & FLAG_WINDOW_OPEN) != 0, buf.get(offset + 3) & 0xFF));
        }
    }

    static byte[] get() {
        return new byte[]{(byte) OP_GET};
    }

    static byte[] setRequire(boolean require) {
        return new byte[]{(byte) OP_SET_REQUIRE, (byte) (require ? 1 : 0)};
    }

    static byte[] forgetAll() {
        return new byte[]{(byte) OP_FORGET_ALL};
    }

    static byte[] openWindow() {
        return new byte[]{(byte) OP_OPEN_WINDOW};
    }
}
