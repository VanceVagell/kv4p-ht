package com.vagell.kv4pht.firmware;

import com.hoho.android.usbserial.driver.UsbSerialPort;
import com.hoho.android.usbserial.driver.UsbSerialPort.ControlLine;

import org.dkaukov.esp32.io.SerialTransport;
import org.dkaukov.esp32.protocol.EspFlasherProtocol;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.EnumSet;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.TimeUnit;

import lombok.SneakyThrows;

/** Bridges the USB reader's packets to the flasher's synchronous byte stream. */
public final class UsbFlasherTransport implements SerialTransport {
    private final UsbSerialPort port;
    private final ArrayBlockingQueue<byte[]> packets = new ArrayBlockingQueue<>(256);
    private ByteBuffer pending = ByteBuffer.allocate(0);
    private volatile boolean closed;

    public UsbFlasherTransport(UsbSerialPort port) {
        this.port = port;
    }

    public void onData(byte[] data) {
        if (!closed && !packets.offer(data)) {
            // Abort through the IO manager's error callback instead of dropping reply bytes.
            throw new IllegalStateException("USB flash input overflow");
        }
    }

    void begin(int baudRate) {
        // Discard boot logs and partial replies from a previous attempt before syncing.
        packets.clear();
        pending = ByteBuffer.allocate(0);
        setBaudRate(baudRate);
    }

    @Override
    public int read(byte[] buffer, int length) throws IOException {
        checkActive();
        if (!pending.hasRemaining()) {
            try {
                // Sync drains replies until silence. Let the protocol check its deadline.
                byte[] data = packets.poll(10, TimeUnit.MILLISECONDS);
                if (data == null) return 0;
                pending = ByteBuffer.wrap(data);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IOException("Flash read interrupted", e);
            }
        }
        int count = Math.min(length, pending.remaining());
        pending.get(buffer, 0, count);
        return count;
    }

    @Override
    public void write(byte[] buffer, int length) throws IOException {
        checkActive();
        port.write(buffer, length, 0);
    }

    @Override
    public void setControlLines(boolean dtr, boolean rts) throws IOException {
        checkActive();
        EnumSet<ControlLine> lines = EnumSet.noneOf(ControlLine.class);
        if (dtr) lines.add(ControlLine.DTR);
        if (rts) lines.add(ControlLine.RTS);
        port.setControlLines(lines);
    }

    @SneakyThrows
    void setBaudRate(int baudRate) {
        checkActive();
        port.setParameters(baudRate, UsbSerialPort.DATABITS_8, UsbSerialPort.STOPBITS_1, UsbSerialPort.PARITY_NONE);
    }

    public void resetAfterCancellation() {
        new EspFlasherProtocol(this).reset();
    }

    public void close() {
        closed = true;
        packets.clear();
    }

    private void checkActive() throws IOException {
        if (closed || Thread.currentThread().isInterrupted()) {
            throw new IOException("USB flashing stopped");
        }
    }
}
