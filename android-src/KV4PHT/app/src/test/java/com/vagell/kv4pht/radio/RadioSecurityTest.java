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

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/** Matches the firmware's blePairing.h and test_ble_pairing. */
public class RadioSecurityTest {
    @Test
    public void commandIdsMatchFirmware() {
        assertEquals(0x10, Protocol.SndCommand.COMMAND_HOST_SECURITY.getValue());
        assertEquals(0x11, Protocol.SndCommand.COMMAND_HOST_OTA.getValue());
        assertEquals(0x10, Protocol.RcvCommand.COMMAND_SECURITY.getValue());
        assertEquals(0x11, Protocol.RcvCommand.COMMAND_OTA.getValue());
        assertEquals(1 << 4, Protocol.FEATURE_HAS_BLE_PAIRING);
        assertEquals(3, Protocol.DEVICE_STATE_ERROR_PAIRING_REQUIRED);
    }

    @Test
    public void parsesReply() {
        byte[] wire = {9, RadioSecurity.OP_SET_REQUIRE, RadioSecurity.STATUS_OK, 0b111, 3};
        RadioSecurity.Reply r = RadioSecurity.Reply.parse(ByteBuffer.wrap(wire), 1, 4);
        assertEquals(RadioSecurity.OP_SET_REQUIRE, r.getOp());
        assertEquals(RadioSecurity.STATUS_OK, r.getStatus());
        assertTrue(r.getState().isRequirePairing());
        assertTrue(r.getState().isTrusted());
        assertTrue(r.getState().isWindowOpen());
        assertEquals(3, r.getState().getPairedPhones());

        RadioSecurity.Reply none = RadioSecurity.Reply.parse(
            ByteBuffer.wrap(new byte[]{0, 1, 0, 0}), 0, 4);
        assertEquals(RadioSecurity.STATUS_NOT_AUTHORIZED, none.getStatus());
        assertFalse(none.getState().isTrusted());
        assertNull(RadioSecurity.Reply.parse(ByteBuffer.wrap(new byte[]{0, 0, 0}), 0, 3));
    }

    @Test
    public void encodesRequests() {
        assertArrayEquals(new byte[]{0}, RadioSecurity.get());
        assertArrayEquals(new byte[]{1, 1}, RadioSecurity.setRequire(true));
        assertArrayEquals(new byte[]{1, 0}, RadioSecurity.setRequire(false));
        assertArrayEquals(new byte[]{2}, RadioSecurity.forgetAll());
        assertArrayEquals(new byte[]{3}, RadioSecurity.openWindow());

        List<byte[]> sent = new ArrayList<>();
        new Protocol.Sender(sent::add, false).sendSecurity(RadioSecurity.setRequire(true));
        byte[] frame = FirmwareOtaControllerTest.kissDecode(sent.get(0));
        assertArrayEquals(new byte[]{0x06, 'K', 'V', '4', 'P', 1, 0x10, 1, 1}, Arrays.copyOf(frame, 9));
    }
}
