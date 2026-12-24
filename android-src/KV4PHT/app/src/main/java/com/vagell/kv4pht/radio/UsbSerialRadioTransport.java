package com.vagell.kv4pht.radio;

import android.os.Handler;
import android.util.Log;

import com.hoho.android.usbserial.driver.UsbSerialPort;
import com.hoho.android.usbserial.util.SerialInputOutputManager;
import com.vagell.kv4pht.firmware.UsbFlasherTransport;

final class UsbSerialRadioTransport implements RadioTransport {
    private static final String TAG = UsbSerialRadioTransport.class.getSimpleName();

    private final UsbSerialPort serialPort;
    private final UsbFlasherTransport flasherTransport;
    private volatile boolean flashing;
    private final Handler handler;
    private final String deviceId;
    private final String displayName;
    private SerialInputOutputManager ioManager;
    private Listener listener;

    UsbSerialRadioTransport(UsbSerialPort serialPort, Handler handler,
            String deviceId, String displayName) {
        this.serialPort = serialPort;
        this.flasherTransport = new UsbFlasherTransport(serialPort);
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
                // The IO manager supplies a fresh array for each completed USB read.
                if (flashing) {
                    flasherTransport.onData(data);
                    return;
                }
                handler.post(() -> {
                    if (!flashing && UsbSerialRadioTransport.this.listener != null) {
                        UsbSerialRadioTransport.this.listener.onBytes(data);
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
        flasherTransport.close();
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
        return ioManager != null && !flashing;
    }

    @Override
    public void writeAsync(byte[] bytes) {
        SerialInputOutputManager manager = ioManager;
        if (manager != null && !flashing) {
            manager.writeAsync(bytes);
        }
    }

    @Override
    public boolean supportsFirmwareFlashing() {
        return true;
    }

    @Override
    public boolean prepareForFirmwareFlashing() {
        if (!isReady()) {
            return false;
        }
        // Keep one USB reader and divert bootloader replies away from the radio parser.
        flashing = true;
        Listener streamingListener = listener;
        try {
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

    UsbFlasherTransport getFlasherTransport() {
        return flasherTransport;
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
