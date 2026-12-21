package com.vagell.kv4pht.radio;

interface RadioTransport extends AutoCloseable {
    interface Listener {
        void onBytes(byte[] bytes);
        void onReady();
        void onDisconnected();
        void onError(Exception error);
    }

    void start(Listener listener);

    @Override
    void close();

    boolean isReady();
    void writeAsync(byte[] bytes);
    boolean supportsFirmwareFlashing();
    boolean prepareForFirmwareFlashing();
    String getName();

    /** Whether this link can pair with the radio (BLE to firmware with pairing support). */
    default boolean supportsPairing() {
        return false;
    }

    /** Whether the phone has a Bluetooth bond with this radio. */
    default boolean isPairedWithPhone() {
        return false;
    }

    /**
     * Makes the link to the radio authenticated: pairs (the phone shows its passkey
     * prompt) or, if already paired, encrypts the link with the existing bond.
     * {@code done} runs on the transport's handler with whether it worked.
     */
    default void requestSecureLink(java.util.function.Consumer<Boolean> done) {
        done.accept(false);
    }

    default String getDeviceId() {
        return getName();
    }

    default String getDisplayName() {
        return getName();
    }

    default RadioLinkType getLinkType() {
        return RadioLinkType.NONE;
    }
}