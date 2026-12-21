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

import org.junit.Before;
import org.junit.Test;

import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/** Plays the radio's side of otaUpdate.h against FirmwareOtaController. */
public class FirmwareOtaControllerTest {
    private final List<byte[]> sent = new ArrayList<>();
    private Protocol.Sender sender;
    private FakeHost host;
    private FirmwareOtaController controller;

    private static final class FakeHost implements FirmwareOtaController.Host {
        Protocol.Sender sender;
        Runnable pending;
        final List<Integer> progress = new ArrayList<>();
        boolean finished;
        FirmwareOtaController.Problem failed;
        @Override public Protocol.Sender sender() { return sender; }
        @Override public void postDelayed(Runnable task, long delayMs) { pending = task; }
        @Override public void cancel(Runnable task) { if (pending == task) pending = null; }
        @Override public void onProgress(int percent) { progress.add(percent); }
        @Override public void onFinished() { finished = true; }
        @Override public void onFailed(FirmwareOtaController.Problem problem) { failed = problem; }
    }

    @Before
    public void setUp() {
        sender = new Protocol.Sender(sent::add, false);
        host = new FakeHost();
        host.sender = sender;
        controller = new FirmwareOtaController(host);
    }

    /** Undoes KISS framing and escaping of one encoded frame. */
    static byte[] kissDecode(byte[] wire) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        boolean escape = false;
        for (byte b : wire) {
            int v = b & 0xFF;
            if (v == 0xC0) continue;
            if (escape) {
                out.write(v == 0xDC ? 0xC0 : 0xDB);
                escape = false;
            } else if (v == 0xDB) {
                escape = true;
            } else {
                out.write(v);
            }
        }
        return out.toByteArray();
    }

    private byte[] lastPayload() {
        byte[] frame = kissDecode(sent.get(sent.size() - 1));
        assertEquals(Protocol.SndCommand.COMMAND_HOST_OTA.getValue(), frame[6] & 0xFF);
        return Arrays.copyOfRange(frame, 7, frame.length);
    }

    private void reply(byte... bytes) {
        controller.onReply(ByteBuffer.wrap(bytes), 0, bytes.length);
    }

    private void replyQuery(int chunk, int slot) {
        ByteBuffer b = ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN);
        b.put((byte) FirmwareOtaController.OP_QUERY).put((byte) 0).putShort((short) chunk).putInt(slot);
        reply(b.array());
    }

    private void replyData(int status, int next) {
        ByteBuffer b = ByteBuffer.allocate(6).order(ByteOrder.LITTLE_ENDIAN);
        b.put((byte) FirmwareOtaController.OP_DATA).put((byte) status).putInt(next);
        reply(b.array());
    }

    private static byte[] image(int size) {
        byte[] img = new byte[size];
        for (int i = 0; i < size; i++) img[i] = (byte) (i * 7 + 3);
        return img;
    }

    @Test
    public void sendsWholeImageInOrderAndFinishes() {
        byte[] img = image(2500);
        controller.start(img);
        assertArrayEquals(new byte[] {FirmwareOtaController.OP_QUERY}, lastPayload());
        replyQuery(1024, 0x1E0000);

        byte[] begin = lastPayload();
        assertEquals(FirmwareOtaController.OP_BEGIN, begin[0]);
        ByteBuffer bb = ByteBuffer.wrap(begin).order(ByteOrder.LITTLE_ENDIAN);
        assertEquals(img.length, bb.getInt(1));
        assertArrayEquals(FirmwareOtaController.sha256(img), Arrays.copyOfRange(begin, 5, 37));
        reply((byte) FirmwareOtaController.OP_BEGIN, (byte) 0);

        ByteArrayOutputStream received = new ByteArrayOutputStream();
        while (true) {
            byte[] p = lastPayload();
            if (p[0] == FirmwareOtaController.OP_FINISH) break;
            assertEquals(FirmwareOtaController.OP_DATA, p[0]);
            int offset = ByteBuffer.wrap(p).order(ByteOrder.LITTLE_ENDIAN).getInt(1);
            assertEquals(received.size(), offset);
            received.write(p, 5, p.length - 5);
            replyData(0, received.size());
        }
        assertArrayEquals(img, received.toByteArray());
        reply((byte) FirmwareOtaController.OP_FINISH, (byte) 0);
        assertTrue(host.finished);
        assertNull(host.failed);
        assertFalse(controller.isActive());
        assertEquals(Integer.valueOf(100), host.progress.get(host.progress.size() - 1));
    }

    @Test
    public void resendsFromWhereTheRadioSays() {
        controller.start(image(3000));
        replyQuery(1000, 0x1E0000);
        reply((byte) FirmwareOtaController.OP_BEGIN, (byte) 0);
        replyData(0, 1000);
        replyData(FirmwareOtaController.STATUS_OUT_OF_ORDER, 0);  // the radio lost a chunk
        byte[] p = lastPayload();
        assertEquals(0, ByteBuffer.wrap(p).order(ByteOrder.LITTLE_ENDIAN).getInt(1));
        assertTrue(controller.isActive());
    }

    @Test
    public void timeoutResendsThenGivesUp() {
        controller.start(image(3000));
        replyQuery(1000, 0x1E0000);
        reply((byte) FirmwareOtaController.OP_BEGIN, (byte) 0);
        int before = sent.size();
        host.pending.run();
        assertEquals(before + 1, sent.size());  // same chunk again
        for (int i = 0; i < FirmwareOtaController.MAX_RETRIES; i++) host.pending.run();
        assertEquals(FirmwareOtaController.Problem.TIMEOUT, host.failed);
        assertEquals(FirmwareOtaController.OP_ABORT, lastPayload()[0]);
    }

    @Test
    public void oldFirmwareThatIgnoresQueryIsUnsupported() {
        controller.start(image(1000));
        host.pending.run();
        assertEquals(FirmwareOtaController.Problem.UNSUPPORTED, host.failed);
    }

    @Test
    public void plaintextLinkIsRefused() {
        controller.start(image(1000));
        reply((byte) FirmwareOtaController.OP_QUERY, (byte) FirmwareOtaController.STATUS_NOT_AUTHORIZED);
        assertEquals(FirmwareOtaController.Problem.NOT_AUTHORIZED, host.failed);
    }

    @Test
    public void imageLargerThanSlotIsRefusedBeforeSending() {
        controller.start(image(5000));
        replyQuery(1024, 4000);
        assertEquals(FirmwareOtaController.Problem.TOO_LARGE, host.failed);
    }

    @Test
    public void rejectedImageAndDisconnectAreReported() {
        controller.start(image(1000));
        replyQuery(1024, 0x1E0000);
        reply((byte) FirmwareOtaController.OP_BEGIN, (byte) 0);
        replyData(0, 1000);
        reply((byte) FirmwareOtaController.OP_FINISH, (byte) FirmwareOtaController.STATUS_VERIFY_FAILED);
        assertEquals(FirmwareOtaController.Problem.VERIFY_FAILED, host.failed);

        host.failed = null;
        controller.start(image(1000));
        controller.onDisconnected();
        assertEquals(FirmwareOtaController.Problem.DISCONNECTED, host.failed);
    }
}
