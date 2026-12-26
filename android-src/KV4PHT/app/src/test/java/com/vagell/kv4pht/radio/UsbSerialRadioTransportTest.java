package com.vagell.kv4pht.radio;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import android.hardware.usb.UsbEndpoint;
import android.os.Handler;
import android.os.Looper;

import com.hoho.android.usbserial.driver.UsbSerialPort;
import com.vagell.kv4pht.firmware.UsbFlasherTransport;

import org.dkaukov.esp32.protocol.EspFlasherProtocol;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.Shadows;
import org.robolectric.annotation.Config;
import org.robolectric.util.ReflectionHelpers;

import java.io.IOException;
import java.lang.reflect.Proxy;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 28)
public class UsbSerialRadioTransportTest {
    private final BlockingQueue<byte[]> replies = new LinkedBlockingQueue<>();
    private volatile boolean closed;
    private int radioPackets;
    private Exception error;

    private final UsbSerialPort port = (UsbSerialPort) Proxy.newProxyInstance(
            UsbSerialPort.class.getClassLoader(), new Class<?>[]{UsbSerialPort.class},
            (proxy, method, args) -> {
                switch (method.getName()) {
                    case "getReadEndpoint":
                        return ReflectionHelpers.newInstance(UsbEndpoint.class);
                    case "setReadQueue":
                        assertEquals(32, args[0]);
                        assertEquals(1024, args[1]);
                        break;
                    case "read":
                        byte[] buffer = (byte[]) args[0];
                        assertEquals(1024, buffer.length);
                        assertEquals(0, args[1]);
                        byte[] data = replies.take();
                        if (closed) throw new IOException("USB closed");
                        System.arraycopy(data, 0, buffer, 0, data.length);
                        return data.length;
                    case "write":
                        // A ROM SYNC reply split across USB reads, followed by silence.
                        replies.add(new byte[]{(byte) 0xc0, 1, 8, 4, 0});
                        replies.add(new byte[]{0, 0, 0, 0, 0, 0, 0, 0, (byte) 0xc0});
                        break;
                    case "close":
                        closed = true;
                        replies.add(new byte[0]);
                        break;
                    case "isOpen":
                        return !closed;
                }
                return null;
            });

    @Test(timeout = 5000)
    public void flasherSyncUsesExistingQueuedReader() {
        UsbSerialRadioTransport radio = new UsbSerialRadioTransport(port,
                new Handler(Looper.getMainLooper()), "usb", "USB");
        try {
            radio.start(new RadioTransport.Listener() {
                @Override public void onReady() {}
                @Override public void onBytes(byte[] bytes) { radioPackets++; }
                @Override public void onError(Exception e) { error = e; }
                @Override public void onDisconnected() {}
            });
            assertTrue(radio.isReady());
            assertTrue(radio.prepareForFirmwareFlashing());
            assertFalse(radio.isReady());
            new EspFlasherProtocol(radio.getFlasherTransport()).sync();
            Shadows.shadowOf(Looper.getMainLooper()).idle();
            assertNull(error);
            assertEquals(0, radioPackets);
            assertFalse(closed);
        } finally {
            radio.close();
        }
        assertTrue(closed);
    }

    @Test public void partialReadsPreservePacketOrder() throws IOException {
        UsbFlasherTransport flash = new UsbFlasherTransport(port);
        flash.onData(new byte[]{1, 2, 3});
        flash.onData(new byte[]{4, 5});
        byte[] buffer = new byte[2];
        assertEquals(2, flash.read(buffer, 2));
        assertArrayEquals(new byte[]{1, 2}, buffer);
        assertEquals(1, flash.read(buffer, 2));
        assertEquals(3, buffer[0]);
        assertEquals(2, flash.read(buffer, 2));
        assertArrayEquals(new byte[]{4, 5}, buffer);
        assertEquals(0, flash.read(buffer, 2));
        flash.close();
        assertThrows(IOException.class, () -> flash.read(buffer, 2));
        assertThrows(IOException.class, () -> flash.write(buffer, 2));
    }
}
