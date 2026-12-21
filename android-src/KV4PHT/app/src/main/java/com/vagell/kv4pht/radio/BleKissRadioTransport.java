package com.vagell.kv4pht.radio;

import android.Manifest;
import android.annotation.SuppressLint;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothGatt;
import android.bluetooth.BluetoothGattCallback;
import android.bluetooth.BluetoothGattCharacteristic;
import android.bluetooth.BluetoothGattDescriptor;
import android.bluetooth.BluetoothGattService;
import android.bluetooth.BluetoothManager;
import android.bluetooth.BluetoothProfile;
import android.content.Context;
import android.content.pm.PackageManager;
import android.os.Build;
import android.os.Handler;
import android.util.Log;

import androidx.core.content.ContextCompat;

import java.util.ArrayDeque;
import java.util.Arrays;
import java.util.UUID;

/**
 * Connects to one specific kv4p BLE KISS radio. Discovery lives in {@link BleRadioScanner} so the
 * user can choose which radio to connect to.
 */
final class BleKissRadioTransport implements RadioTransport {
    private static final String TAG = BleKissRadioTransport.class.getSimpleName();
    private static final UUID SERVICE_UUID = UUID.fromString("00000001-ba2a-46c9-ae49-01b0961f68bb");
    private static final UUID TX_CHAR_UUID = UUID.fromString("00000002-ba2a-46c9-ae49-01b0961f68bb");
    private static final UUID RX_CHAR_UUID = UUID.fromString("00000003-ba2a-46c9-ae49-01b0961f68bb");
    private static final UUID CCCD_UUID = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb");
    /**
     * kv4p extension, readable only over a bonded link with passkey protection. Reading it
     * makes Android pair with the radio (showing its passkey prompt) or, for a phone that
     * is already paired, encrypt the link with the existing bond.
     */
    private static final UUID SECURE_CHAR_UUID = UUID.fromString("00000004-ba2a-46c9-ae49-01b0961f68bb");
    private static final int REQUESTED_MTU = 517;
    private static final int MIN_BATCHED_AUDIO_PAYLOAD = 300;
    private static final int WRITE_RETRY_DELAY_MS = 8;

    private final Context context;
    private final Handler handler;
    private final BluetoothDevice device;
    private final String deviceAddress;
    private final String displayName;
    private Listener listener;
    private final ArrayDeque<byte[]> pendingWrites = new ArrayDeque<>();
    private final ArrayDeque<byte[]> pendingNotifications = new ArrayDeque<>();
    private BluetoothGatt gatt;
    private BluetoothGattCharacteristic txCharacteristic;
    private boolean ready = false;
    private boolean writeInFlight = false;
    private boolean drainScheduled = false;
    private boolean useWriteNoResponse = false;
    private volatile int attPayloadSize = 20;
    private int writeStartFailures = 0;
    private BluetoothGattCharacteristic secureCharacteristic;
    private boolean secureReadPending = false;
    private boolean secureReadInFlight = false;
    private java.util.function.Consumer<Boolean> secureReadDone;

    /**
     * Test-only constructor retained for the MTU batching test. Production code must use the
     * constructor that takes a specific device.
     */
    BleKissRadioTransport(Context context, Handler handler) {
        this(context, handler, null, "00:00:00:00:00:00", "BLE KISS");
    }

    BleKissRadioTransport(Context context, Handler handler, BluetoothDevice device,
            String deviceAddress, String displayName) {
        this.context = context.getApplicationContext();
        this.handler = handler;
        this.device = device;
        this.deviceAddress = deviceAddress;
        this.displayName = displayName == null || displayName.isEmpty()
                ? deviceAddress : displayName;
    }

    @SuppressLint("MissingPermission")
    @Override
    public void start(Listener listener) {
        this.listener = listener;
        if (device == null) {
            listener.onError(new IllegalStateException("No Bluetooth device selected"));
            return;
        }
        if (!hasBluetoothPermissions()) {
            listener.onError(new SecurityException("Missing Bluetooth permissions"));
            return;
        }
        BluetoothManager manager = context.getSystemService(BluetoothManager.class);
        BluetoothAdapter adapter = manager != null ? manager.getAdapter() : null;
        if (adapter == null || !adapter.isEnabled()) {
            listener.onError(new IllegalStateException("Bluetooth is not available or enabled"));
            return;
        }
        try {
            gatt = device.connectGatt(context, false, gattCallback,
                    BluetoothDevice.TRANSPORT_LE);
        } catch (SecurityException error) {
            listener.onError(error);
        }
    }

    @Override
    @SuppressLint("MissingPermission")
    public void close() {
        ready = false;
        writeInFlight = false;
        drainScheduled = false;
        useWriteNoResponse = false;
        writeStartFailures = 0;
        attPayloadSize = 20;
        handler.removeCallbacks(drainRunnable);
        pendingWrites.clear();
        pendingNotifications.clear();
        txCharacteristic = null;
        secureCharacteristic = null;
        finishSecureRead(false);
        if (gatt != null) {
            try {
                gatt.disconnect();
            } catch (Exception ignored) {
                // Best-effort teardown.
            }
            try {
                gatt.close();
            } catch (Exception ignored) {
                // Best-effort teardown.
            }
            gatt = null;
        }
    }

    @Override
    public boolean isReady() {
        return ready && gatt != null && txCharacteristic != null;
    }

    @Override
    public boolean supportsPairing() {
        return secureCharacteristic != null;
    }

    @Override
    @SuppressLint("MissingPermission")
    public boolean isPairedWithPhone() {
        try {
            return device != null && device.getBondState() == BluetoothDevice.BOND_BONDED;
        } catch (SecurityException e) {
            return false;
        }
    }

    @Override
    public void requestSecureLink(java.util.function.Consumer<Boolean> done) {
        handler.post(() -> {
            if (gatt == null || secureCharacteristic == null) {
                done.accept(false);
                return;
            }
            finishSecureRead(false);  // supersedes an earlier request
            secureReadDone = done;
            secureReadPending = true;
            scheduleDrain(0);
        });
    }

    private void finishSecureRead(boolean ok) {
        secureReadPending = false;
        secureReadInFlight = false;
        java.util.function.Consumer<Boolean> done = secureReadDone;
        secureReadDone = null;
        if (done != null) {
            done.accept(ok);
        }
    }

    boolean supportsBatchedTxAudio() {
        return attPayloadSize >= MIN_BATCHED_AUDIO_PAYLOAD;
    }

    @Override
    public void writeAsync(byte[] bytes) {
        if (bytes == null || bytes.length == 0) {
            return;
        }
        byte[] copy = Arrays.copyOf(bytes, bytes.length);
        handler.post(() -> enqueueWrite(copy));
    }

    @Override
    public boolean supportsFirmwareFlashing() {
        return false;
    }

    @Override
    public boolean prepareForFirmwareFlashing() {
        return false;
    }

    private void enqueueWrite(byte[] bytes) {
        for (int offset = 0; offset < bytes.length; offset += attPayloadSize) {
            int end = Math.min(bytes.length, offset + attPayloadSize);
            pendingWrites.add(Arrays.copyOfRange(bytes, offset, end));
        }
        scheduleDrain(0);
    }

    @Override
    public String getName() {
        return "BLE " + displayName;
    }

    @Override
    public String getDeviceId() {
        return deviceAddress;
    }

    @Override
    public String getDisplayName() {
        return displayName;
    }

    @Override
    public RadioLinkType getLinkType() {
        return RadioLinkType.BLE;
    }

    private final BluetoothGattCallback gattCallback = new BluetoothGattCallback() {
        @Override
        public void onConnectionStateChange(BluetoothGatt gatt, int status, int newState) {
            handler.post(() -> handleConnectionStateChange(gatt, status, newState));
        }

        @Override
        public void onServicesDiscovered(BluetoothGatt gatt, int status) {
            handler.post(() -> handleServicesDiscovered(gatt, status));
        }

        @Override
        public void onMtuChanged(BluetoothGatt gatt, int mtu, int status) {
            handler.post(() -> handleMtuChanged(gatt, mtu, status));
        }

        @Override
        public void onDescriptorWrite(BluetoothGatt gatt, BluetoothGattDescriptor descriptor, int status) {
            handler.post(() -> handleDescriptorWrite(gatt, descriptor, status));
        }

        @Override
        public void onCharacteristicChanged(BluetoothGatt gatt, BluetoothGattCharacteristic characteristic) {
            byte[] value = characteristic.getValue();
            byte[] copy = value != null ? Arrays.copyOf(value, value.length) : new byte[0];
            handler.post(() -> handleNotification(gatt, characteristic.getUuid(), copy));
        }

        @Override
        public void onCharacteristicChanged(
            BluetoothGatt gatt,
            BluetoothGattCharacteristic characteristic,
            byte[] value
        ) {
            byte[] copy = Arrays.copyOf(value, value.length);
            handler.post(() -> handleNotification(gatt, characteristic.getUuid(), copy));
        }

        @Override
        public void onCharacteristicWrite(BluetoothGatt gatt, BluetoothGattCharacteristic characteristic, int status) {
            handler.post(() -> handleCharacteristicWrite(gatt, status));
        }

        @Override
        public void onCharacteristicRead(BluetoothGatt gatt, BluetoothGattCharacteristic characteristic, int status) {
            handler.post(() -> handleCharacteristicRead(gatt, characteristic.getUuid(), status));
        }

        @Override
        public void onCharacteristicRead(BluetoothGatt gatt, BluetoothGattCharacteristic characteristic,
                byte[] value, int status) {
            handler.post(() -> handleCharacteristicRead(gatt, characteristic.getUuid(), status));
        }
    };

    @SuppressWarnings("java:S3398")
    @SuppressLint("MissingPermission")
    private void handleConnectionStateChange(BluetoothGatt callbackGatt, int status, int newState) {
        if (callbackGatt != gatt) {
            return;
        }
        try {
            if (status != BluetoothGatt.GATT_SUCCESS) {
                listener.onError(new IllegalStateException("BLE connection status " + status));
                close();
                return;
            }
            if (newState == BluetoothProfile.STATE_CONNECTED) {
                Log.i(TAG, "BLE KISS connected; discovering services");
                if (!gatt.discoverServices()) {
                    listener.onError(new IllegalStateException("BLE service discovery did not start"));
                }
            } else if (newState == BluetoothProfile.STATE_DISCONNECTED) {
                ready = false;
                listener.onDisconnected();
            }
        } catch (SecurityException error) {
            listener.onError(error);
        }
    }

    @SuppressWarnings("java:S3398")
    @SuppressLint("MissingPermission")
    private void handleServicesDiscovered(BluetoothGatt callbackGatt, int status) {
        if (callbackGatt != gatt) {
            return;
        }
        try {
            if (status != BluetoothGatt.GATT_SUCCESS) {
                listener.onError(new IllegalStateException("BLE service discovery failed: " + status));
                return;
            }
            BluetoothGattService service = callbackGatt.getService(SERVICE_UUID);
            if (service == null) {
                listener.onError(new IllegalStateException("BLE KISS service not found"));
                return;
            }
            txCharacteristic = service.getCharacteristic(TX_CHAR_UUID);
            BluetoothGattCharacteristic rxCharacteristic = service.getCharacteristic(RX_CHAR_UUID);
            if (txCharacteristic == null || rxCharacteristic == null) {
                listener.onError(new IllegalStateException("BLE KISS characteristics not found"));
                return;
            }
            secureCharacteristic = service.getCharacteristic(SECURE_CHAR_UUID);
            useWriteNoResponse = (txCharacteristic.getProperties()
                & BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE) != 0;
            Log.i(TAG, "BLE KISS TX write mode=" + (useWriteNoResponse ? "no-response" : "with-response"));
            if (!callbackGatt.requestMtu(REQUESTED_MTU)) {
                subscribeToRx(callbackGatt, rxCharacteristic);
            }
        } catch (SecurityException error) {
            listener.onError(error);
        }
    }

    @SuppressWarnings("java:S3398")
    private void handleMtuChanged(BluetoothGatt callbackGatt, int mtu, int status) {
        if (callbackGatt != gatt) {
            return;
        }
        if (status == BluetoothGatt.GATT_SUCCESS) {
            attPayloadSize = Math.max(20, Math.min(mtu - 3, 512));
            Log.i(TAG, "BLE KISS MTU=" + mtu + " payload=" + attPayloadSize);
        }
        BluetoothGattService service = callbackGatt.getService(SERVICE_UUID);
        BluetoothGattCharacteristic rxCharacteristic = service != null ? service.getCharacteristic(RX_CHAR_UUID) : null;
        if (rxCharacteristic != null) {
            subscribeToRx(callbackGatt, rxCharacteristic);
        } else {
            listener.onError(new IllegalStateException("BLE KISS RX characteristic missing after MTU"));
        }
    }

    @SuppressWarnings("java:S3398")
    private void handleDescriptorWrite(BluetoothGatt callbackGatt, BluetoothGattDescriptor descriptor, int status) {
        if (callbackGatt != gatt || !CCCD_UUID.equals(descriptor.getUuid())) {
            return;
        }
        if (status == BluetoothGatt.GATT_SUCCESS) {
            ready = true;
            listener.onReady();
            while (!pendingNotifications.isEmpty()) {
                listener.onBytes(pendingNotifications.remove());
            }
            scheduleDrain(0);
        } else {
            listener.onError(new IllegalStateException("BLE notification subscription failed: " + status));
        }
    }

    @SuppressWarnings("java:S3398")
    private void handleNotification(BluetoothGatt callbackGatt, UUID characteristicUuid, byte[] value) {
        if (callbackGatt != gatt || !RX_CHAR_UUID.equals(characteristicUuid)) {
            return;
        }
        if (!ready) {
            pendingNotifications.add(value);
            return;
        }
        listener.onBytes(value);
    }

    @SuppressWarnings("java:S3398")
    private void handleCharacteristicWrite(BluetoothGatt callbackGatt, int status) {
        if (callbackGatt != gatt) {
            return;
        }
        writeInFlight = false;
        if (status != BluetoothGatt.GATT_SUCCESS) {
            listener.onError(new IllegalStateException("BLE write failed: " + status));
            return;
        }
        scheduleDrain(0);
    }

    @SuppressWarnings("java:S3398")
    private void handleCharacteristicRead(BluetoothGatt callbackGatt, UUID uuid, int status) {
        if (callbackGatt != gatt || !SECURE_CHAR_UUID.equals(uuid)) {
            return;
        }
        Log.i(TAG, "BLE pairing check status=" + status);
        finishSecureRead(status == BluetoothGatt.GATT_SUCCESS);
        scheduleDrain(0);
    }

    @SuppressLint("MissingPermission")
    private void subscribeToRx(BluetoothGatt gatt, BluetoothGattCharacteristic rxCharacteristic) {
        if (!gatt.setCharacteristicNotification(rxCharacteristic, true)) {
            listener.onError(new IllegalStateException("BLE notification enable failed"));
            return;
        }
        BluetoothGattDescriptor descriptor = rxCharacteristic.getDescriptor(CCCD_UUID);
        if (descriptor == null) {
            listener.onError(new IllegalStateException("BLE notification descriptor missing"));
            return;
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            int status = gatt.writeDescriptor(descriptor, BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE);
            if (status != BluetoothGatt.GATT_SUCCESS) {
                listener.onError(new IllegalStateException("BLE descriptor write failed: " + status));
            }
        } else {
            descriptor.setValue(BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE);
            if (!gatt.writeDescriptor(descriptor)) {
                listener.onError(new IllegalStateException("BLE descriptor write did not start"));
            }
        }
    }

    private final Runnable drainRunnable = () -> {
        drainScheduled = false;
        drainWritesOnHandler();
    };

    private void scheduleDrain(int delayMs) {
        if (drainScheduled) {
            return;
        }
        drainScheduled = true;
        if (delayMs <= 0) {
            handler.post(drainRunnable);
        } else {
            handler.postDelayed(drainRunnable, delayMs);
        }
    }

    @SuppressLint("MissingPermission")
    private void drainWritesOnHandler() {
        if (!isReady() || writeInFlight || secureReadInFlight) {
            return;
        }
        if (secureReadPending) {
            startSecureRead();
            return;
        }
        byte[] next = pendingWrites.poll();
        if (next == null) {
            return;
        }
        int writeType = useWriteNoResponse
            ? BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE
            : BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT;
        writeInFlight = !useWriteNoResponse;
        txCharacteristic.setWriteType(writeType);
        boolean started;
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                int status = gatt.writeCharacteristic(txCharacteristic, next, writeType);
                started = status == BluetoothGatt.GATT_SUCCESS;
            } else {
                txCharacteristic.setValue(next);
                started = gatt.writeCharacteristic(txCharacteristic);
            }
        } catch (SecurityException error) {
            writeInFlight = false;
            listener.onError(error);
            return;
        }
        if (!started) {
            writeInFlight = false;
            pendingWrites.addFirst(next);
            writeStartFailures++;
            if (writeStartFailures % 25 == 1) {
                Log.w(TAG, "BLE write did not start; retrying after backoff count=" + writeStartFailures);
            }
            scheduleDrain(WRITE_RETRY_DELAY_MS);
            return;
        }
        writeStartFailures = 0;
        if (useWriteNoResponse) {
            scheduleDrain(0);
        }
    }

    // GATT allows one operation at a time, so the pairing read waits its turn with the writes.
    // While Android pairs (the user typing the passkey), writes queue up behind it.
    @SuppressLint("MissingPermission")
    private void startSecureRead() {
        boolean started;
        try {
            started = gatt.readCharacteristic(secureCharacteristic);
        } catch (SecurityException error) {
            finishSecureRead(false);
            return;
        }
        if (started) {
            secureReadPending = false;
            secureReadInFlight = true;
        } else {
            scheduleDrain(WRITE_RETRY_DELAY_MS);
        }
    }

    private boolean hasBluetoothPermissions() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            return ContextCompat.checkSelfPermission(context, Manifest.permission.BLUETOOTH_SCAN) == PackageManager.PERMISSION_GRANTED
                && ContextCompat.checkSelfPermission(context, Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED;
        }
        return ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED;
    }
}