package com.vagell.kv4pht.radio;

import android.os.Handler;
import android.util.Log;

import com.hoho.android.usbserial.driver.UsbSerialPort;
import com.hoho.android.usbserial.util.SerialInputOutputManager;

import java.io.IOException;

final class UsbSerialRadioTransport implements RadioTransport {
    private static final String TAG = UsbSerialRadioTransport.class.getSimpleName();

    interface PortOpener {
        UsbSerialPort open() throws IOException;
    }

    private UsbSerialPort serialPort;
    private final PortOpener reopenPort;
    private final Handler handler;
    private final String deviceId;
    private final String displayName;
    private SerialInputOutputManager ioManager;
    private Listener listener;

    UsbSerialRadioTransport(UsbSerialPort serialPort, PortOpener reopenPort, Handler handler,
            String deviceId, String displayName) {
        this.serialPort = serialPort;
        this.reopenPort = reopenPort;
        this.handler = handler;
        this.deviceId = deviceId;
        this.displayName = displayName;
    }

    @Override
    public void start(Listener listener) {
        this.listener = listener;
        ioManager = new SerialInputOutputManager(serialPort, new SerialInputOutputManager.Listener() {
            @Override
            public void onNewData(byte[] data) {
                byte[] copy = data.clone();
                handler.post(() -> {
                    if (UsbSerialRadioTransport.this.listener != null) {
                        UsbSerialRadioTransport.this.listener.onBytes(copy);
                    }
                });
            }

            @Override
            public void onRunError(Exception error) {
                handler.post(() -> {
                    if (UsbSerialRadioTransport.this.listener != null) {
                        UsbSerialRadioTransport.this.listener.onError(error);
                    }
                });
            }
        });
        ioManager.setWriteBufferSize(90000);
        ioManager.setReadBufferSize(1024);
        ioManager.setReadQueue(32);
        ioManager.start();
        listener.onReady();
    }

    @Override
    public void close() {
        listener = null;
        if (ioManager != null) {
            try {
                ioManager.stop();
            } catch (Exception ignored) {
                // Best-effort teardown.
            }
            ioManager = null;
        }
        try {
            serialPort.close();
        } catch (Exception ignored) {
            // Best-effort teardown.
        }
    }

    @Override
    public boolean isReady() {
        return ioManager != null;
    }

    @Override
    public void writeAsync(byte[] bytes) {
        SerialInputOutputManager manager = ioManager;
        if (manager != null) {
            manager.writeAsync(bytes);
        }
    }

    @Override
    public boolean supportsFirmwareFlashing() {
        return true;
    }

    @Override
    public boolean prepareForFirmwareFlashing() {
        if (ioManager == null) {
            return false;
        }
        // Flash sync needs timed reads. The streaming queue cannot be disabled on an open port.
        Listener streamingListener = listener;
        close();
        try {
            serialPort = reopenPort.open();
            serialPort.setDTR(false);
            serialPort.setRTS(true);
            Thread.sleep(100);
            serialPort.setDTR(true);
            serialPort.setRTS(false);
            Thread.sleep(50);
            serialPort.setDTR(false);
            return true;
        } catch (Exception error) {
            if (error instanceof InterruptedException) {
                Thread.currentThread().interrupt();
            }
            Log.e(TAG, "Error restarting ESP32 for firmware flashing", error);
            close();
            handler.post(() -> streamingListener.onError(error));
            return false;
        }
    }

    UsbSerialPort getSerialPort() {
        return serialPort;
    }

    @Override
    public String getName() {
        return "USB " + displayName;
    }

    @Override
    public String getDeviceId() {
        return deviceId;
    }

    @Override
    public String getDisplayName() {
        return displayName;
    }

    @Override
    public RadioLinkType getLinkType() {
        return RadioLinkType.USB;
    }
}
