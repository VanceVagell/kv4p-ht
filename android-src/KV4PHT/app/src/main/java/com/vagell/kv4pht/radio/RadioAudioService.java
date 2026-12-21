/*
kv4p HT (see http://kv4p.com)
Copyright (C) 2024 Vance Vagell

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

import android.Manifest;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothManager;
import android.bluetooth.BluetoothProfile;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.PackageManager;
import android.content.pm.ServiceInfo;
import android.hardware.usb.UsbDevice;
import android.hardware.usb.UsbDeviceConnection;
import android.hardware.usb.UsbManager;
import android.media.AudioAttributes;
import android.media.AudioDeviceInfo;
import android.media.AudioFocusRequest;
import android.media.AudioFormat;
import android.media.AudioManager;
import android.media.AudioRecord;
import android.media.AudioTrack;
import android.media.MediaRecorder;
import android.os.Binder;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.PowerManager;
import android.util.Log;
import androidx.annotation.NonNull;
import androidx.annotation.RequiresApi;
import androidx.annotation.RequiresPermission;
import androidx.core.app.NotificationCompat;
import androidx.core.content.ContextCompat;
import androidx.lifecycle.LiveData;
import androidx.lifecycle.MutableLiveData;
import com.google.android.gms.common.ConnectionResult;
import com.google.android.gms.common.GoogleApiAvailability;
import com.google.android.gms.location.FusedLocationProviderClient;
import com.google.android.gms.location.LocationServices;
import com.google.android.gms.location.Priority;
import com.google.android.gms.tasks.CancellationToken;
import com.google.android.gms.tasks.CancellationTokenSource;
import com.hoho.android.usbserial.driver.UsbSerialDriver;
import com.hoho.android.usbserial.driver.UsbSerialPort;
import com.hoho.android.usbserial.driver.UsbSerialProber;
import com.vagell.kv4pht.BuildConfig;
import com.vagell.kv4pht.R;
import io.github.dkaukov.aprs.AprsController;
import io.github.dkaukov.aprs.BeaconData;
import io.github.dkaukov.aprs.AprsEvent;
import io.github.dkaukov.aprs.AprsIsClient;
import io.github.dkaukov.aprs.AprsSource;
import com.vagell.kv4pht.ui.APRSIconType;
import io.github.dkaukov.aprs.parser.APRSPacket;
import io.github.dkaukov.aprs.parser.Digipeater;
import io.github.dkaukov.aprs.parser.Parser;
import com.vagell.kv4pht.data.ChannelMemory;
import com.vagell.kv4pht.data.AprsFeedRepository;
import com.vagell.kv4pht.data.AprsFeedRow;
import com.vagell.kv4pht.data.AppDatabase;
import com.vagell.kv4pht.data.PhysicalButtonSetting;
import com.vagell.kv4pht.data.RoomAprsRepository;
import com.vagell.kv4pht.firmware.FirmwareUtils;
import com.vagell.kv4pht.javAX25.ax25.Packet;
import com.vagell.kv4pht.radio.Protocol.KissParser;
import com.vagell.kv4pht.radio.Protocol.RcvCommand;
import com.vagell.kv4pht.radio.Protocol.WindowUpdate;
import com.vagell.kv4pht.ui.MainActivity;
import com.vagell.kv4pht.ui.ToneHelper;
import io.github.dkaukov.codec2.Codec2;
import lombok.Getter;
import lombok.Setter;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.Executors;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Background service that manages the connection to the ESP32 (to control the radio), and
 * handles playing back any audio received from the radio. This frees up the rest of the
 * application to focus primarily on the setup flows and UI, and ensures that the radio audio
 * continues to play even if the phone's screen is off or the user starts another app.
 */
public class RadioAudioService extends Service {
    private static final String MEGAHERTZ = " MHz";
    private static final String MEMORY_FREQUENCY_SUFFIX = MEGAHERTZ + ")";
    private static final String SIMPLEX_PREFIX = "Simplex ";
    private static final String CURRENT_FREQUENCY = "Current";
    private static final String NOTIFICATION_CHANNEL_ID = "KV4P_HT_RADIO_AUDIO";

    // === Constants ===
    private static final String TAG = RadioAudioService.class.getSimpleName();
    private static final String VOICE_CAPTURE_THREAD_NAME = "Radio voice capture";
    private static final String FIRMWARE_TAG = "firmware";
    private static final String APRS_TOCALL = "APKVPA";
    private static final String ACTION_USB_PERMISSION = "com.vagell.kv4pht.USB_PERMISSION";
    private static final int RUNAWAY_TX_TIMEOUT_SEC = 180;
    // Intents this Activity can handle besides the one that starts it in default mode.
    public static final String INTENT_OPEN_CHAT = "com.vagell.kv4pht.OPEN_CHAT_ACTION";
    public static final String ACTION_STOP_SERVICE = "com.vagell.kv4pht.STOP_RADIO_SERVICE";
    public static final String ACTION_SERVICE_STOPPING = "com.vagell.kv4pht.SERVICE_STOPPING";


    // === USB Device Matching ===
    private static final int[] ESP32_VENDOR_IDS = {4292, 6790, 9114};
    private static final int[] ESP32_PRODUCT_IDS = {60000, 29987, 33041};

    // === Audio Constants ===
    public static final int AUDIO_SAMPLE_RATE = 16000;
    private static final int RX_AUDIO_CHANNEL_CONFIG = AudioFormat.CHANNEL_OUT_MONO;
    private static final int RX_AUDIO_FORMAT = AudioFormat.ENCODING_PCM_16BIT;
    public static final int AUDIO_FRAME_SAMPLES = 249; // One 128-byte mono IMA ADPCM audio block at 16kHz
    public static final int AUDIO_FRAME_BYTES = ImaAdpcm.encodedSize(AUDIO_FRAME_SAMPLES);
    private static final int DEFAULT_BLE_TX_INITIAL_FRAMES_TO_SKIP = 25;
    private static final int RX_AUDIO_MIN_BUFFER_SIZE =
            Math.max(AudioTrack.getMinBufferSize(
                    AUDIO_SAMPLE_RATE,
                    RX_AUDIO_CHANNEL_CONFIG,
                    RX_AUDIO_FORMAT),
                    AUDIO_FRAME_SAMPLES * 2);

    // === APRS Constants ===
    public static final int APRS_POSITION_EXACT = 0;
    public static final int APRS_POSITION_APPROX = 1;
    public static final int APRS_BEACON_MINS = 5;
    public static final String MESSAGE_NOTIFICATION_CHANNEL_ID = "aprs_message_notifications";
    public static final int MESSAGE_NOTIFICATION_TO_YOU_ID = 0;
    public static final List<Digipeater> DEFAULT_DIGIPEATERS = List.of(new Digipeater("WIDE1-1"), new Digipeater("WIDE2-1"));
    private static final long SCAN_SQUELCHED_ADVANCE_DELAY_MS = 250L;

    // === Used for the persistent notification ===
    private PowerManager.WakeLock wakeLock;
    private static final int SERVICE_ID = 1;

    // These will be overwritten by user settings
    @Setter
    private float min2mTxFreq = 144.0f;
    @Setter
    private float max2mTxFreq = 148.0f;
    @Setter
    private float min70cmTxFreq = 420.0f;
    @Setter
    private float max70cmTxFreq = 450.0f;

    @Setter
    private float minTxFreq = min2mTxFreq;
    @Setter
    private float maxTxFreq = max2mTxFreq;

    @Setter
    private APRSIconType aprsPositionIcon = APRSIconType.T_PHONE;

    public enum RadioModuleType {UNKNOWN, VHF, UHF}

    // === Audio / 4-bit IMA ADPCM Handling ===
    private final short[] pcm16 = new short[AUDIO_FRAME_SAMPLES];
    private AudioTrack audioTrack;
    private float audioTrackVolume = 0.0f;
    private AudioFocusRequest audioFocusRequest;
    private boolean hasAudioFocus = false;
    private final byte[] txAudioFrame = new byte[AUDIO_FRAME_BYTES * 2];
    private int pendingTxAudioBytes;
    private final ImaAdpcm.Encoder txAudioEncoder = new ImaAdpcm.Encoder();
    private Codec2 codec2;
    private boolean freeDv2400bEnabled;
    private final short[] codec2TxPcm = new short[Codec2.PCM_SAMPLES];
    private final short[] codec2RxPcm = new short[Codec2.PCM_SAMPLES];
    private final short[] codec2PlaybackPcm = new short[Codec2.PCM_SAMPLES * 2];
    private final byte[] codec2Frame = new byte[Codec2.FRAME_BYTES];
    private int codec2TxSamples;
    private boolean codec2HasPendingInput;
    private short codec2PendingInput;
    private final AtomicReference<AudioRecord> audioRecord = new AtomicReference<>();
    private volatile boolean voiceCaptureActive;
    private boolean bluetoothCaptureNegotiating;
    private final AtomicInteger voiceCaptureSession = new AtomicInteger();
    private volatile boolean bluetoothCaptureRouteActive;
    private boolean bluetoothCaptureUsesSco;
    private int previousAudioMode = AudioManager.MODE_NORMAL;
    private volatile int bleTxInitialFramesToSkip = DEFAULT_BLE_TX_INITIAL_FRAMES_TO_SKIP;

    public void setBleTxInitialFramesToSkip(int frames) {
        bleTxInitialFramesToSkip = Math.max(0, frames);
    }

    // === USB / Serial ===
    private UsbManager usbManager;
    private final AtomicReference<RadioTransport> activeTransport = new AtomicReference<>();
    private String pendingUsbPermissionDeviceId;
    private String usbPermissionDeniedDeviceId;
    @Getter
    private Protocol.Sender hostToEsp32;
    @Getter
    private final RadioModuleController radioModule = new RadioModuleController();
    private final KissParser esp32DataStreamParser = new KissParser(this::handleParsedCommand, this::handleEsp32Ax25Packet);
    private int usbConnectAttemptSeq = 0;
    private int activeUsbConnectAttemptId = 0;

    // === Connection management ===
    private static final long BLE_SUPPRESSION_GRACE_MS = 5_000L;
    private static final long CONNECTION_STATE_PUBLISH_DELAY_MS = 150L;
    private final MutableLiveData<RadioConnectionState> connectionState =
            new MutableLiveData<>(RadioConnectionState.empty());
    private final Set<String> suppressedBleAddresses = new HashSet<>();
    private final Map<String, Long> suppressedBleLastSeen = new HashMap<>();
    private final Map<String, FirmwareStatus> firmwareStatusByDevice = new HashMap<>();
    private final Map<String, NvsStatus> nvsStatusByDevice = new HashMap<>();
    private final Map<String, String> radioNameByDeviceId = new HashMap<>();
    private volatile List<PairedRadio> pairedRadios = Collections.emptyList();
    private PairedRadioStore pairedRadioStore;
    private ExecutorService connectionStoreExecutor;
    private BleRadioScanner bleScanner;
    private String connectingDeviceId;
    private RadioLinkType connectingLink = RadioLinkType.NONE;
    private String lastConnectionError;
    private boolean connectionStatePublishScheduled;
    private String lastReconcileLogSummary;

    // === APRS State ===
    private String aprsVhfBeaconFrequency = CURRENT_FREQUENCY;
    private String aprsUhfBeaconFrequency = CURRENT_FREQUENCY;
    // Confined to the ordered APRS worker while submitting one app-scheduled beacon.
    private Float aprsBeaconTxOverrideMhz;
    @Getter
    @Setter
    private int aprsPositionAccuracy = APRS_POSITION_EXACT;
    private AprsIsClient aprsIsClient;
    private boolean aprsIgateEnabled;
    private boolean aprsIsDisplayEnabled;
    private volatile boolean aprsRetryMessagesEnabled = true;
    private boolean aprsRetryMessagesReenablePending;

    // === Protocol Handshake ===
    private static final int HELLO_TIMEOUT_MS = 60000;
    private int handshakeSeq = 0;
    private int activeHandshakeId = 0;
    private boolean waitingForHello = false;
    private Runnable helloTimeoutRunnable;

    // === Radio State ===
    @Getter
    private @NonNull RadioMode mode = RadioMode.STARTUP;
    private @NonNull String callsign = "";
    @Getter
    private @NonNull String activeFrequencyStr = "";
    private int activeMemoryId = -1;
    private String button1Action = PhysicalButtonSetting.PTT;
    private String button2Action = PhysicalButtonSetting.PTT;
    private boolean physicalPttOwned;
    private int scanBaseSquelch = -1;
    private static final int DEFAULT_SCAN_SQUELCH = 7;
    private Runnable pendingScanAdvance;
    private int pendingScanAdvanceMemoryId = -1;
    private MicGainBoost micGainBoost = MicGainBoost.NONE;

    // === Android Components ===
    private final IBinder binder = new RadioBinder();
    private static final RadioAudioServiceCallbacks NO_OP_CALLBACKS = new RadioAudioServiceCallbacks() {};
    @Getter
    private @NonNull RadioAudioServiceCallbacks callbacks = NO_OP_CALLBACKS;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private static final long CONNECT_RETRY_PERIOD_MS = 500L;
    private final ConnectionController connectionController =
        new ConnectionController(handler, CONNECT_RETRY_PERIOD_MS, this::reconcileConnections);
    private boolean radioMissingNotified = false;
    private Runnable txTimeoutHandler;
    private LiveData<List<ChannelMemory>> channelMemoriesLiveData = null;
    private ScheduledExecutorService aprsExecutor;
    private volatile boolean aprsBeaconPosition;
    // Main-handler-owned scheduling preserves GPS and alternate-frequency beaconing.
    private final AprsBeaconSchedule aprsBeaconSchedule = new AprsBeaconSchedule(APRS_BEACON_MINS * 60_000L);
    private AprsController aprsController;
    private RoomAprsRepository aprsRepository;
    private AprsFeedRepository aprsFeedRepository;
    private boolean previousSessionPendingEventsFailed;

    /**
     * Class used for the client Binder. This service always runs in the same process as its clients.
     */
    public class RadioBinder extends Binder {
        public RadioAudioService getService() {
            // Return this instance of RadioService so clients can call public methods.
            return RadioAudioService.this;
        }
    }

    /**
     * Callbacks for the activity to implement, so it can be notified of various events.
     */
    public interface RadioAudioServiceCallbacks {
        default void radioMissing() {}
        default void radioConnected() {}
        default void hideSnackBar() {}
        default void radioModuleHandshake() {}
        default void radioModuleNotFound() {}
        default void audioTrackCreated() {}
        default void startingAprsBeacon(String frequencyStr) {}
        default void scannedToMemory(int memoryId) {}
        default void tunedToFreq(String frequencyStr) {}
        default void incorrectFirmware(int firmwareVer) {}
        default void initialDeviceStateReceived() {}
        default void radioConfigChanged() {}
        default void missingFirmware() {}
        default void nvsConfigMissing() {}
        default void txStarted() {}
        default void txEnded() {}
        default void moduleStateChanged(boolean txActive, boolean squelched) {}
        default void freeDvModeChanged(boolean enabled) {}
        default void chatError(String text) {}
        default void sMeterUpdate(int value) {}
        default void sentAprsBeacon(double latitude, double longitude, String frequencyStr, boolean wasSwitch) {}
        default void unknownLocation() {}
        default void forcedPttStart() {}
        default void forcedPttEnd() {}
        /** The radio only accepts paired phones, and this phone isn't paired with it. */
        default void pairingRequired() {}
        /** The user asked (in Settings) to pair; show the instructions. */
        default void pairingOffered() {}
        default void pairingFinished(boolean paired) {}
        default void radioSecurityChanged(RadioSecurity.Status status) {}
        default void firmwareOtaProgress(int percent) {}
        default void firmwareOtaFinished(boolean ok, String message) {}
        default void beaconNowRequested() {}
        default void setRadioType(RadioModuleType ratioType) {}
        default void showNotification(String notificationChannelId, int notificationTypeId, String title, String message, String tapIntentName) {}
    }

    /**
     * Registers a client and immediately replays connection-derived state that the client may
     * have missed. Activities can be recreated (or the process restarted) while this service keeps
     * running, so a newly bound activity never saw the HELLO that originally selected the band.
     * Without this replay, the band indicator would stay hidden even though the radio is connected.
     */
    public void setCallbacks(@NonNull RadioAudioServiceCallbacks callbacks) {
        this.callbacks = callbacks;
        callbacks.setRadioType(getRadioType());
    }

    @Override
    public IBinder onBind(Intent intent) {
        Bundle bundle = intent.getExtras();
        if (null == bundle) {
            Log.d(TAG, "Warning: RadioAudioService started without parameters, likely in a bad state.");
            return binder;
        }

        // Retrieve necessary parameters from the intent.
        setCallsign(Optional.ofNullable(bundle.getString("callsign")).orElse(""));
        if (bundle.containsKey("squelch")) {
            radioModule.seedDesiredSquelch(bundle.getInt("squelch"));
        }
        activeMemoryId = bundle.getInt("activeMemoryId");
        activeFrequencyStr = Optional.ofNullable(bundle.getString("activeFrequencyStr")).orElse("");
        return binder;
    }

    public void setMicGainBoost(String micGainBoost) {
        this.micGainBoost = MicGainBoost.parse(micGainBoost);
    }

    public void setAprsBeaconPosition(boolean enabled) {
        aprsBeaconPosition = enabled;
        handler.post(() -> aprsBeaconSchedule.setEnabled(enabled));
    }

    public void setAprsVhfBeaconFrequency(String frequency) {
        this.aprsVhfBeaconFrequency = frequency != null ? frequency : CURRENT_FREQUENCY;
    }

    public void setAprsUhfBeaconFrequency(String frequency) {
        this.aprsUhfBeaconFrequency = frequency != null ? frequency : CURRENT_FREQUENCY;
    }

    private String selectedAprsBeaconFrequency() {
        switch (getRadioType()) {
            case VHF:
                return aprsVhfBeaconFrequency;
            case UHF:
                return aprsUhfBeaconFrequency;
            default:
                return CURRENT_FREQUENCY;
        }
    }

    public void setDigipeatPackets(boolean enabled) {
        executeAprs(() -> aprsController.setDigipeatingEnabled(enabled));
    }

    public void setAprsIgateEnabled(boolean enabled) {
        aprsIgateEnabled = enabled;
        executeAprs(() -> aprsController.setIgateEnabled(enabled));
        updateAprsIsConnection();
    }

    public synchronized void setAprsRetryMessagesEnabled(boolean enabled) {
        if (!enabled) {
            aprsRetryMessagesEnabled = false;
            return;
        }
        if (aprsRetryMessagesEnabled || aprsRetryMessagesReenablePending) {
            return;
        }
        aprsRetryMessagesReenablePending = true;
        long reenabledAtMs = System.currentTimeMillis();
        if (aprsExecutor == null) {
            aprsRetryMessagesEnabled = true;
            aprsRetryMessagesReenablePending = false;
            return;
        }
        executeAprs(() -> {
            try {
                failPendingReliableMessagesBefore(reenabledAtMs);
            } finally {
                synchronized (RadioAudioService.this) {
                    // Only messages sent after re-enabling may enter the retry state.
                    aprsRetryMessagesEnabled = true;
                    aprsRetryMessagesReenablePending = false;
                }
            }
        });
    }

    private void failPendingReliableMessagesBefore(long cutoffMs) {
        RoomAprsRepository repository = aprsRepository;
        AprsController controller = aprsController;
        if (repository == null || controller == null) {
            return;
        }
        for (AprsEvent event : repository.loadPendingReliableEvents()) {
            if (event.getFirstSeenMs() < cutoffMs) {
                controller.failPendingMessage(event.getId());
            }
        }
    }

    public void setAprsIsDisplayEnabled(boolean enabled) {
        aprsIsDisplayEnabled = enabled;
        AprsIsClient client = aprsIsClient;
        if (client != null) client.setReceiveEnabled(enabled);
        if (enabled) refreshAprsIsFilterLocation();
        else if (client != null) client.setFilterLocation(null, null);
        updateAprsIsConnection();
    }

    public void setCallsign(@NonNull String callsign) {
        this.callsign = callsign;
        if (aprsController != null) executeAprs(() -> aprsController.setCallsign(callsign));
        if (aprsFeedRepository != null) aprsFeedRepository.refresh();
        AprsIsClient client = aprsIsClient;
        if (client != null) client.setCallsign(callsign);
    }

    private void updateAprsIsConnection() {
        AprsIsClient client = aprsIsClient;
        if (client == null) return;
        client.setCallsign(callsign);
        boolean active = aprsIgateEnabled || aprsIsDisplayEnabled;
        if (!active) {
            client.setEnabled(false);
            client.setTransmitEnabled(false);
            return;
        }
        client.setTransmitEnabled(aprsIgateEnabled);
        client.setEnabled(true);
    }

    private void refreshAprsIsFilterLocation() {
        AprsIsClient client = aprsIsClient;
        if (client == null) return;
        client.setFilterLocation(null, null);
        if (checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION)
                    != PackageManager.PERMISSION_GRANTED
                && checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION)
                    != PackageManager.PERMISSION_GRANTED) return;
        if (GoogleApiAvailability.getInstance().isGooglePlayServicesAvailable(getBaseContext())
                != ConnectionResult.SUCCESS) return;
        FusedLocationProviderClient locationClient =
            LocationServices.getFusedLocationProviderClient(this);
        CancellationToken token = new CancellationTokenSource().getToken();
        locationClient.getCurrentLocation(Priority.PRIORITY_BALANCED_POWER_ACCURACY, token)
            .addOnSuccessListener(location -> {
                if (aprsIsDisplayEnabled && location != null) {
                    updateAprsIsFilterLocation(location.getLatitude(), location.getLongitude());
                }
            });
    }

    private void updateAprsIsFilterLocation(double latitude, double longitude) {
        AprsIsClient client = aprsIsClient;
        if (client != null && aprsIsDisplayEnabled) {
            client.setFilterLocation(latitude, longitude);
        }
    }

    public void setAprsHistoryWindow(String historyWindow) {
        aprsFeedRepository.setHistoryWindow(historyWindow);
    }

    public void setAprsDestinationFilter(String destinationFilter) {
        aprsFeedRepository.setDestinationFilter(destinationFilter);
    }

    public boolean getAprsBeaconPosition() {
        return aprsBeaconPosition;
    }

    public void setMode(RadioMode mode) {
        if (mode == RadioMode.FLASHING) {
            RadioTransport transport = activeTransport.get();
            if (transport == null || !transport.isReady()
                    || !transport.supportsFirmwareFlashing()) {
                Log.w(TAG, "Firmware flashing requires USB serial; current transport is not flash-capable.");
                return;
            }
            radioModule.stop();
            if (audioTrack != null) {
                audioTrack.stop();
            }
            if (!transport.prepareForFirmwareFlashing()) {
                Log.w(TAG, "USB transport could not enter firmware flashing mode.");
                return;
            }
        }

        RadioMode previousMode = this.mode;
        this.mode = mode;
        if (previousMode != mode) {
            syncFirmwareAudioStateForMode(mode);
            if (mode == RadioMode.TX) {
                requestAudioFocus();
            } else if ((mode == RadioMode.RX || mode == RadioMode.SCAN) && radioModule.hasRadioConfig()) {
                updateAudioFocusForSquelch(radioModule.isSquelched());
            } else {
                abandonAudioFocus();
            }
        }
    }

    private void syncFirmwareAudioStateForMode(RadioMode mode) {
        if (!isConnectionReady()) {
            return;
        }
        if (mode == RadioMode.RX || mode == RadioMode.SCAN) {
            openFirmwareAudio();
        } else if (mode == RadioMode.STARTUP || mode == RadioMode.BAD_FIRMWARE || mode == RadioMode.UNKNOWN) {
            radioModule.closeAudio();
        }
    }

    void openFirmwareAudio() {
        if (isConnectionReady()) {
            radioModule.openAudio();
        }
    }

    public void setActiveMemoryId(int activeMemoryId) {
        this.activeMemoryId = activeMemoryId;
        if (activeMemoryId > -1) {
            tuneToMemory(activeMemoryId);
        } else {
            tuneToFreq(activeFrequencyStr);
        }
    }

    public LiveData<List<AprsFeedRow>> getAprsFeed() {
        return aprsFeedRepository.getFeed();
    }

    @Override
    public void onCreate() {
        super.onCreate();
        initializePairedRadios();
        ContextCompat.registerReceiver(this, usbPermissionReceiver,
                new IntentFilter(ACTION_USB_PERMISSION), ContextCompat.RECEIVER_NOT_EXPORTED);
        aprsExecutor = Executors.newSingleThreadScheduledExecutor();
        aprsController = createAprsController();
        aprsIsClient = new AprsIsClient("kv4p-ht", BuildConfig.VERSION_NAME,
            packet -> executeAprs(() -> aprsController.handleAprsIsPacket(packet)));
        aprsIsClient.setServer("rotate.aprs2.net:14580");

        // Keep CPU on while service is running so we can play and process audio
        PowerManager pm = (PowerManager) getSystemService(POWER_SERVICE);
        wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK,
                "RadioAudioService::Playback");
        wakeLock.setReferenceCounted(false);

        // Create channel for the persistent notification user can interact with
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            NotificationChannel chan = new NotificationChannel(
                    NOTIFICATION_CHANNEL_ID,
                    "kv4p HT audio",
                    NotificationManager.IMPORTANCE_DEFAULT);
            chan.setSound(null, null); // no sound for the notification itself
            chan.setShowBadge(false);

            NotificationManager nm = getSystemService(NotificationManager.class);
            nm.createNotificationChannel(chan);
        }
        // Missed ticks do not accumulate: wait after each execution on the ordered APRS worker.
        aprsExecutor.scheduleWithFixedDelay(this::tickAprsController, 0, 500, TimeUnit.MILLISECONDS);
    }

    private void tickAprsController() {
        try {
            if (!previousSessionPendingEventsFailed) {
                // A message still awaiting acknowledgement from a previous session must not be
                // retransmitted after the app restarts. Fail it before the controller can load it.
                aprsRepository.failPendingEventsFromPreviousSession();
                previousSessionPendingEventsFailed = true;
            }
            aprsController.tick(System.currentTimeMillis());
        } catch (RuntimeException e) {
            // Unhandled exceptions cancel future executions of a scheduled periodic task.
            Log.w(TAG, "APRS housekeeping tick failed; later ticks remain scheduled", e);
        }
    }

    private AprsController createAprsController() {
        AppDatabase database = AppDatabase.getInstance(getApplicationContext());
        aprsFeedRepository = new AprsFeedRepository(database.aprsEventDao(), aprsExecutor,
            () -> callsign);
        aprsRepository = new RoomAprsRepository(database, aprsFeedRepository);
        AprsController controller = new AprsController(
            aprsRepository, new ServiceAprsCallbacks());
        controller.setCallsign(callsign);
        controller.setTxDestination(APRS_TOCALL);
        controller.setTxPath(DEFAULT_DIGIPEATERS);
        return controller;
    }

    /** Keeps synchronous controller storage off UI/transport threads and preserves arrival order. */
    private void executeAprs(Runnable operation) {
        ExecutorService executor = aprsExecutor;
        if (executor == null) return;
        try {
            executor.execute(operation);
        } catch (java.util.concurrent.RejectedExecutionException e) {
            Log.d(TAG, "Ignoring APRS work after service shutdown", e);
        }
    }

    /** Uses the existing connection tick; GPS and frequency switching stay asynchronous. */
    private void tickPositionBeacon() {
        long now = System.currentTimeMillis();
        if (!aprsBeaconSchedule.isDue(now)) return;
        if (checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION)
                != PackageManager.PERMISSION_GRANTED
                || checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION)
                != PackageManager.PERMISSION_GRANTED) {
            callbacks.unknownLocation();
            return;
        }
        try {
            if (wakeLock != null && !wakeLock.isHeld()) wakeLock.acquire(20_000);
            sendPositionBeacon();
        } finally {
            if (wakeLock != null && wakeLock.isHeld()) wakeLock.release();
        }
    }

    private final class ServiceAprsCallbacks implements AprsController.Callbacks {
        @Override public void onIncomingMessage(AprsEvent event, boolean forLocal) {
            if (!forLocal) return;
            handler.post(() -> callbacks.showNotification(MESSAGE_NOTIFICATION_CHANNEL_ID,
                MESSAGE_NOTIFICATION_TO_YOU_ID, event.getFromCallsign() + " messaged you",
                event.getBody(), INTENT_OPEN_CHAT));
        }

        @Override public AprsController.RfTransmission submitRf(APRSPacket packet, Long requestedFrequencyHz,
                AprsController.RfTransmissionPurpose purpose) {
            if (purpose == AprsController.RfTransmissionPurpose.RELIABLE_MESSAGE_RETRY
                    && !aprsRetryMessagesEnabled) {
                // The user disabled retries: keep the initial send, but never retransmit.
                return AprsController.RfTransmission.builder().retryAllowed(false).build();
            }
            if (!canTransmitAprs()) {
                return null;
            }
            Long selectedTxHz = activeTxFrequencyHz();
            if (AprsRfFrequencyPolicy.isTerminalMismatch(requestedFrequencyHz, selectedTxHz, purpose)) {
                Log.d(TAG, "Rejecting APRS RF submission: requested " + requestedFrequencyHz
                    + " Hz, selected TX frequency " + selectedTxHz + " Hz, purpose " + purpose);
                // The app does not automatically retune to the original message frequency.
                return AprsController.RfTransmission.builder().retryAllowed(false).build();
            }
            Long targetHz = requestedFrequencyHz;
            if (purpose == AprsController.RfTransmissionPurpose.POSITION_BEACON
                    && aprsBeaconTxOverrideMhz != null) {
                targetHz = AprsRfFrequencyPolicy.toHz(aprsBeaconTxOverrideMhz);
            }
            Long frequencyHz = AprsRfFrequencyPolicy.transmissionFrequency(targetHz, selectedTxHz, purpose);
            if (frequencyHz == null) return null;
            AprsController.Transmission transmission = transmitAprsPacketOnFrequency(packet,
                frequencyHz, (float) (frequencyHz / 1_000_000d));
            return AprsController.RfTransmission.builder().transmission(transmission).build();
        }

        @Override public BeaconData getBeaconData() {
            // Beacon scheduling is app-owned: location and frequency changes are asynchronous.
            return null;
        }

        @Override public boolean submitAprsIs(String tnc2, Runnable onSuccess) {
            AprsIsClient client = aprsIsClient;
            return client != null && client.send(callsign, tnc2,
                () -> executeAprs(onSuccess));
        }

        private boolean canTransmitAprs() {
            return AprsRfFrequencyPolicy.allowsMode(getMode())
                && hostToEsp32 != null;
        }

        private AprsController.Transmission transmitAprsPacketOnFrequency(
            APRSPacket packet, Long frequencyHz, float txFrequencyMhz) {
            byte[] rawAx25 = packet.toAX25Frame();
            return txAX25PacketOnFrequency(new Packet(rawAx25), txFrequencyMhz)
                ? AprsController.Transmission.builder().packet(packet).frequencyHz(frequencyHz)
                    .rawAx25(rawAx25).build() : null;
        }
    }

    /**
     * Bound activities should call this when they're done providing any data (via setters), including the several
     * necessary callback handlers.
     */
    public void start() {
        usbManager = (UsbManager) getSystemService(Context.USB_SERVICE);
        // A freshly bound UI needs its own missing-radio notification even if the service
        // already notified a previous activity instance (for example, after a rotation).
        radioMissingNotified = false;
        if (bleScanner == null) {
            bleScanner = new BleRadioScanner(this, handler, new BleRadioScanner.Listener() {
                @Override
                public void onScanResultsChanged(List<BleRadioScanner.ScanEntry> entries) {
                    scheduleConnectionStatePublish();
                }

                @Override
                public void onScanStateChanged(boolean enabled, boolean activelyScanning,
                        String error) {
                    scheduleConnectionStatePublish();
                }
            });
        }
        createNotificationChannels();
        initAudioTrack();
        connectionController.start();
        scheduleConnectionStatePublish();
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent != null && ACTION_STOP_SERVICE.equals(intent.getAction())) {
            Intent stopIntent = new Intent(ACTION_SERVICE_STOPPING);
            stopIntent.setPackage(getPackageName());
            sendBroadcast(stopIntent); // NOSONAR S5320: package-scoped and received only by this app.
            stopForeground(STOP_FOREGROUND_REMOVE);
            stopSelf();
            return START_NOT_STICKY;
        }

        Notification notification = buildForegroundNotification();

        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                startForeground(
                        SERVICE_ID,
                        notification,
                        ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION
                                | ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK
                                | ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
                );
            } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                startForeground(
                        SERVICE_ID,
                        notification,
                        ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION
                                | ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK
                );
            } else {
                startForeground(SERVICE_ID, notification);
            }
        } catch (SecurityException e) {
            Log.e(TAG, "Unable to start foreground radio service.", e);
            stopSelf();
            return START_NOT_STICKY;
        }

        // Make the service sticky so it is restarted if the process dies
        return START_STICKY;
    }

    @RequiresApi(api = Build.VERSION_CODES.O)
    private Notification buildForegroundNotification() {
        Intent openApp = new Intent(this, MainActivity.class);
        PendingIntent pi = PendingIntent.getActivity(
                this, 0, openApp, PendingIntent.FLAG_IMMUTABLE);

        // Create an Intent that will be sent when the user swipes the notification away.
        Intent stopSelf = new Intent(this, RadioAudioService.class);
        stopSelf.setAction(ACTION_STOP_SERVICE);
        PendingIntent pStopSelf = PendingIntent.getService(this, 0, stopSelf, PendingIntent.FLAG_CANCEL_CURRENT | PendingIntent.FLAG_IMMUTABLE);

        return new NotificationCompat.Builder(this, NOTIFICATION_CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_radio)
                .setContentTitle("kv4p HT")
                .setContentText("Starting up...")
                .setContentIntent(pi)
                .setDeleteIntent(pStopSelf)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setVisibility(NotificationCompat.VISIBILITY_PUBLIC) // visible on lock screen
                .build();
    }

    private void updateForegroundNotification(String text) {
        // Create an Intent that will be sent when the user swipes the notification away.
        Intent stopSelf = new Intent(this, RadioAudioService.class);
        stopSelf.setAction(ACTION_STOP_SERVICE);
        PendingIntent pStopSelf = PendingIntent.getService(this, 0, stopSelf, PendingIntent.FLAG_CANCEL_CURRENT | PendingIntent.FLAG_IMMUTABLE);

        Notification notification = new NotificationCompat.Builder(this, NOTIFICATION_CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_radio)
                .setContentTitle("kv4p HT")
                .setContentText(text)
                .setContentIntent(buildPendingIntent())
                .setDeleteIntent(pStopSelf)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setVisibility(NotificationCompat.VISIBILITY_PUBLIC) // visible on lock screen
                .build();

        NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        nm.notify(SERVICE_ID, notification);
    }

    private PendingIntent buildPendingIntent() {
        Intent open = new Intent(this, MainActivity.class);
        return PendingIntent.getActivity(this, 0, open,
                PendingIntent.FLAG_IMMUTABLE);
    }

    /**
     * This must be set before any method that requires channels (like scanning or tuning to a memory) is access, or
     * they will just report an error. And it should also be called whenever the active memories have changed (e.g.
     * user selected a different memory group).
     */
    public void setChannelMemories(LiveData<List<ChannelMemory>> channelMemoriesLiveData) {
        this.channelMemoriesLiveData = channelMemoriesLiveData;
    }

    /**
     * Updates the foreground notification with the current radio state (frequency or memory).
     * This is useful to call after initial connection or when memory definitions change.
     */
    public void updateNotificationFromCurrentState() {
        String text = notificationTextForActiveMemory();
        if (text == null) {
            text = notificationTextForSimplexFrequency();
        }
        if (text != null) {
            updateForegroundNotification(text);
        }
    }

    private String notificationTextForActiveMemory() {
        if (activeMemoryId > -1) {
            List<ChannelMemory> memories = channelMemoriesLiveData == null
                    ? null : channelMemoriesLiveData.getValue();
            if (memories != null) {
                for (ChannelMemory memory : memories) {
                    if (memory.memoryId == activeMemoryId) {
                        return memory.name + " (" + memory.frequency + MEMORY_FREQUENCY_SUFFIX;
                    }
                }
            }
            if (!activeFrequencyStr.isEmpty()) {
                return "Memory " + activeMemoryId + " (" + activeFrequencyStr + MEMORY_FREQUENCY_SUFFIX;
            }
        }
        return null;
    }

    private String notificationTextForSimplexFrequency() {
        if (activeMemoryId == -1 && !activeFrequencyStr.isEmpty()) {
            try {
                float freq = Float.parseFloat(activeFrequencyStr);
                return SIMPLEX_PREFIX + formatFreq(freq) + MEGAHERTZ;
            } catch (NumberFormatException e) {
                return SIMPLEX_PREFIX + activeFrequencyStr + MEGAHERTZ;
            }
        }
        return null;
    }

    @Override
    public void onDestroy() {
        super.onDestroy();
        try {
            unregisterReceiver(usbPermissionReceiver);
        } catch (IllegalArgumentException ignored) {
            // Receiver was already unregistered or never registered.
        }
        if (bleScanner != null) {
            bleScanner.stop();
            bleScanner = null;
        }
        if (connectionStoreExecutor != null) {
            connectionStoreExecutor.shutdownNow();
            connectionStoreExecutor = null;
        }
        tryToStopRadioModule();
        connectionController.stop();
        if (aprsIsClient != null) {
            aprsIsClient.close();
            aprsIsClient = null;
        }
        if (aprsExecutor != null) {
            aprsExecutor.shutdownNow();
        }
        cancelHelloTimeout();

        closePortAndReset();

        if (audioTrack != null) {
            audioTrack.stop();
            audioTrack.release();
            audioTrack = null;
        }
        if (codec2 != null) {
            codec2.close();
            codec2 = null;
        }
        abandonAudioFocus();
        stopVoiceCapture();

        if (wakeLock != null && wakeLock.isHeld()) {
            wakeLock.release();
        }
        wakeLock = null;
        stopForeground(STOP_FOREGROUND_REMOVE);
    }

    private void tryToStopRadioModule() {
        if (isConnectionReady() && (mode == RadioMode.RX || mode == RadioMode.TX || mode == RadioMode.SCAN)) {
            try {
                Log.d(TAG, "Sending stop to ESP32...");
                radioModule.closeAudio();
                Thread.sleep(100);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            } catch (Exception ignored) {
                // Ignore, we are shutting down anyway.
            }
        }
    }

    @Override
    public void onTaskRemoved(Intent rootIntent) {
        super.onTaskRemoved(rootIntent);
        stopSelf();
    }

    private void createNotificationChannels() {
        // Notification channel for APRS text chat messages
        NotificationChannel channel = new NotificationChannel(MESSAGE_NOTIFICATION_CHANNEL_ID,
            "Chat messages", NotificationManager.IMPORTANCE_DEFAULT);
        channel.setDescription("APRS text chat messages addressed to you");
        NotificationManager notificationManager = getSystemService(NotificationManager.class);
        notificationManager.createNotificationChannel(channel);
    }

    /**
     * Determines if transmission (TX) is allowed on the given frequency.
     *
     * @param freq The frequency to check, in MHz.
     * @return true if the frequency is within the allowed transmission range, false otherwise.
     */
    private boolean canTransmitOnFrequency(float freq) {
        final float halfBandwidth = radioModule.getHalfBandwidthMhz();
        return  (freq >= (minTxFreq + halfBandwidth)) && (freq <= (maxTxFreq - halfBandwidth));
    }

    private void updateTxAllowed(float txFrequency) {
        radioModule.setTxAllowed(canTransmitOnFrequency(txFrequency));
    }

    public boolean isTxAllowed() {
        return radioModule.isTxAllowed();
    }

    public boolean canTransmitPositionBeacon() {
        RadioModuleType radioType = getRadioType();
        if (radioType != RadioModuleType.VHF && radioType != RadioModuleType.UHF) {
            return false;
        }

        String beaconFrequency = selectedAprsBeaconFrequency();
        if (CURRENT_FREQUENCY.equals(beaconFrequency)) {
            return canTransmitOnFrequency(radioModule.getDesiredTxFrequency());
        }

        final float frequency;
        try {
            frequency = Float.parseFloat(beaconFrequency.trim());
        } catch (NumberFormatException e) {
            return false;
        }
        if (frequency < getMinRadioFreq() || frequency > getMaxRadioFreq()) {
            return false;
        }
        return canTransmitOnFrequency(frequency);
    }

    public void tuneToFreq(String frequencyStr) {
        if (mode == RadioMode.STARTUP) {
            return; // Not fully loaded and initialized yet, don't tune.
        }
        setMode(RadioMode.RX);
        float freq;
        try {
            freq = Float.parseFloat(makeSafeHamFreq(frequencyStr));
            updateForegroundNotification(SIMPLEX_PREFIX + String.format(Locale.US, "%.4f", freq) + MEGAHERTZ);
        } catch (NumberFormatException e) {
            Log.w(TAG, "Invalid frequency string: " + frequencyStr, e);
            return;
        }
        activeFrequencyStr = frequencyStr;
        activeMemoryId = -1; // Reset active memory ID since we're tuning to a frequency, not a memory.
        callbacks.tunedToFreq(activeFrequencyStr);
        radioModule.beginUpdate();
        try {
            radioModule.setMemoryId(-1);
            radioModule.setTxFrequency(freq);
            radioModule.setRxFrequency(freq);
            radioModule.setTxTone((byte) 0);
            radioModule.setRxTone((byte) 0);
            updateTxAllowed(freq);
        } finally {
            radioModule.endUpdate();
        }
    }

    public String makeSafeHamFreq(String strFreq) {
        try {
            float freq = Float.parseFloat(strFreq);
            // Normalize values like "1467" → "146.7"
            while (freq > 500.0f) {
                freq /= 10;
            }
            return formatFreq(Math.max(getMinRadioFreq(), Math.min(freq, getMaxRadioFreq())));
        } catch (NumberFormatException e) {
            return formatFreq(minTxFreq);
        }
    }

    private static String formatFreq(float freq) {
        return String.format(java.util.Locale.US, "%.4f", freq);
    }

    public String validateFrequency(String tempFrequency) {
        // Resort to the old frequency, the one the user inputted is unsalvageable.
        return makeSafeHamFreq(tempFrequency);
    }

    public void tuneToMemory(int memoryId) {
        Optional.ofNullable(channelMemoriesLiveData)
            .map(LiveData::getValue)
            .orElse(Collections.emptyList())
            .stream()
            .filter(channelMemory -> channelMemory.memoryId == memoryId)
            .findFirst()
            .ifPresent(this::tuneToMemory);
    }

    public void tuneToMemory(ChannelMemory memory) {
        if (memory == null || mode == RadioMode.STARTUP) {
            return;
        }
        activeFrequencyStr = validateFrequency(memory.frequency);
        activeMemoryId = memory.memoryId;
        final float txFreq = Float.parseFloat(getTxFreq(memory.frequency, memory.offset, memory.offsetKhz));
        radioModule.beginUpdate();
        try {
            radioModule.setMemoryId(memory.memoryId);
            radioModule.setTxFrequency(txFreq);
            radioModule.setRxFrequency(Float.parseFloat(makeSafeHamFreq(activeFrequencyStr)));
            radioModule.setTxTone((byte) Math.max(0, ToneHelper.getToneIndex(memory.txTone)));
            radioModule.setRxTone((byte) Math.max(0, ToneHelper.getToneIndex(memory.rxTone)));
            updateTxAllowed(txFreq);
        } finally {
            radioModule.endUpdate();
        }
        updateForegroundNotification(memory.name + " (" + memory.frequency + " MHz)");
        callbacks.scannedToMemory(memory.memoryId);
    }

    private String getTxFreq(String txFreq, int offset, int khz) {
        if (offset == ChannelMemory.OFFSET_NONE) {
            return txFreq;
        } else {
            float freqFloat = Float.parseFloat(txFreq);
            if (offset == ChannelMemory.OFFSET_UP) {
                freqFloat += 0f + (khz / 1000f);
            } else if (offset == ChannelMemory.OFFSET_DOWN) {
                freqFloat -= 0f + (khz / 1000f);
            }
            return makeSafeHamFreq(Float.toString(freqFloat));
        }
    }

    private void checkScanDueToSquelch() {
        if (getMode() != RadioMode.SCAN) {
            cancelPendingScanAdvance();
            return;
        }
        if (radioModule.getMemoryId() == activeMemoryId && radioModule.isSquelched()) {
            scheduleScanAdvance(activeMemoryId);
        } else {
            cancelPendingScanAdvance();
        }
    }

    private void scheduleScanAdvance(int memoryId) {
        if (pendingScanAdvance != null && pendingScanAdvanceMemoryId == memoryId) {
            return;
        }
        cancelPendingScanAdvance();
        pendingScanAdvanceMemoryId = memoryId;
        pendingScanAdvance = () -> {
            pendingScanAdvance = null;
            pendingScanAdvanceMemoryId = -1;
            if (getMode() == RadioMode.SCAN
                && activeMemoryId == memoryId
                && radioModule.getMemoryId() == memoryId
                && radioModule.isSquelched()) {
                nextScan();
            }
        };
        handler.postDelayed(pendingScanAdvance, SCAN_SQUELCHED_ADVANCE_DELAY_MS);
    }

    private void cancelPendingScanAdvance() {
        if (pendingScanAdvance != null) {
            handler.removeCallbacks(pendingScanAdvance);
            pendingScanAdvance = null;
            pendingScanAdvanceMemoryId = -1;
        }
    }

    private void initAudioTrack() {
        if (audioTrack != null) {
            audioTrack.release();
            audioTrack = null;
        }
        AudioAttributes audioAttributes = new AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_MEDIA)
            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
            .build();
        audioFocusRequest = new AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
            .setAudioAttributes(audioAttributes)
            .build();
        audioTrack = new AudioTrack.Builder()
            .setAudioAttributes(audioAttributes)
            .setAudioFormat(new AudioFormat.Builder()
                .setEncoding(RX_AUDIO_FORMAT)
                .setSampleRate(AUDIO_SAMPLE_RATE)
                .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                .build())
            .setTransferMode(AudioTrack.MODE_STREAM)
            .setBufferSizeInBytes(RX_AUDIO_MIN_BUFFER_SIZE)
            .setPerformanceMode(AudioTrack.PERFORMANCE_MODE_LOW_LATENCY)
            .build();
        audioTrack.setVolume(0.0f);
        audioTrackVolume = 0.0f;
        audioTrack.setAuxEffectSendLevel(0.0f);
        callbacks.audioTrackCreated();
    }

    private void setTxRunAwayTimer() {
        // cancel any existing timeout
        if (txTimeoutHandler != null) {
            handler.removeCallbacks(txTimeoutHandler);
        }
        txTimeoutHandler = () -> {
            if (RadioMode.TX.equals(getMode())) {
                Log.d(TAG, "Warning: runaway TX timeout reached, PTT stopped.");
                endPtt();
            }
        };
        handler.postDelayed(txTimeoutHandler, RUNAWAY_TX_TIMEOUT_SEC * 1000L);
    }

    public void startPtt() {
        if (hostToEsp32 == null) {
            Log.e(TAG, "Attempted to start PTT but hostToEsp32 is null. USB connection likely failed.");
            radioMissing();
            return;
        }
        if (mode == RadioMode.RX && isTxAllowed()) {
            synchronized (this) {
                txAudioEncoder.reset();
                pendingTxAudioBytes = 0;
            }
            codec2TxSamples = 0;
            codec2HasPendingInput = false;
            setMode(RadioMode.TX);
            callbacks.sMeterUpdate(0);
            setTxRunAwayTimer();
            audioTrackVolume = 0.0f;
            Optional.ofNullable(audioTrack).ifPresent(t -> t.setVolume(0.0f));
            if (!startVoiceCapture(false)) {
                endPtt();
            }
        } else {
            Log.w(TAG, "Attempted to start PTT when not allowed", new Throwable());
        }
    }

    public void endPtt() {
        if (mode == RadioMode.TX) {
            stopVoiceCapture();
            setMode(RadioMode.RX);
            audioTrackVolume = 0.0f;
            Optional.ofNullable(audioTrack).ifPresent(t -> t.setVolume(0.0f));
            radioModule.pttUp();
            callbacks.txEnded();
        }
    }

    public void setPhysicalButtonAssignments(String button1Action, String button2Action) {
        this.button1Action = button1Action;
        this.button2Action = button2Action;
        handlePhysicalButtons(false, false);
    }

    private void handlePhysicalButtons(boolean button1Pressed, boolean button2Pressed) {
        boolean button1Down = radioModule.isPhysPttDown();
        boolean button2Down = radioModule.isPhysPtt2Down();
        radioModule.setSquelchOpenOverride(
            (button1Down && PhysicalButtonSetting.OPEN_SQ.equals(button1Action))
                || (button2Down && PhysicalButtonSetting.OPEN_SQ.equals(button2Action)));
        boolean pttButtonDown = (button1Down && !PhysicalButtonSetting.OPEN_SQ.equals(button1Action)
            && !PhysicalButtonSetting.BEACON.equals(button1Action))
            || (button2Down && !PhysicalButtonSetting.OPEN_SQ.equals(button2Action)
            && !PhysicalButtonSetting.BEACON.equals(button2Action));
        if ((button1Pressed && PhysicalButtonSetting.BEACON.equals(button1Action))
            || (button2Pressed && PhysicalButtonSetting.BEACON.equals(button2Action))) {
            callbacks.beaconNowRequested();
        }
        if (pttButtonDown && !physicalPttOwned && getMode() == RadioMode.RX && isTxAllowed()) {
            startPtt();
            if (getMode() == RadioMode.TX) {
                physicalPttOwned = true;
                callbacks.forcedPttStart();
            }
        } else if (!pttButtonDown && physicalPttOwned) {
            physicalPttOwned = false;
            endPtt();
            callbacks.forcedPttEnd();
        }
    }

    public boolean isVoiceCaptureActive() {
        return voiceCaptureActive;
    }

    private boolean startVoiceCapture(boolean forceInternalMic) {
        if (voiceCaptureActive || bluetoothCaptureNegotiating
                || checkSelfPermission(Manifest.permission.RECORD_AUDIO)
                != PackageManager.PERMISSION_GRANTED) {
            return false;
        }
        int captureSession = voiceCaptureSession.incrementAndGet();
        releaseAudioRecord();
        AudioManager audioManager = (AudioManager) getSystemService(Context.AUDIO_SERVICE);
        long captureStartedMs = android.os.SystemClock.elapsedRealtime();
        boolean negotiateBluetooth = !forceInternalMic && isBluetoothPlaybackRouteActive(audioManager);
        Log.i(TAG, "PTT input route selected in "
                + (android.os.SystemClock.elapsedRealtime() - captureStartedMs)
                + " ms; bluetooth=" + negotiateBluetooth);
        if (negotiateBluetooth && requestBluetoothCaptureRoute(audioManager)) {
            bluetoothCaptureNegotiating = true;
            new Thread(() -> prepareBluetoothRecorder(audioManager, captureSession),
                    "Bluetooth mic routing").start();
            return true;
        }
        releaseBluetoothCaptureRoute();
        AudioRecord recorder = createPhoneRecorder(audioManager, true);
        if (recorder == null) {
            releaseBluetoothCaptureRoute();
            return false;
        }
        audioRecord.set(recorder);
        voiceCaptureActive = true;
        Log.i(TAG, "PTT recorder started in "
                + (android.os.SystemClock.elapsedRealtime() - captureStartedMs) + " ms");
        radioModule.pttDown();
        callbacks.txStarted();
        startCaptureThread(recorder, captureSession, AUDIO_SAMPLE_RATE, false);
        return true;
    }

    private AudioRecord createPhoneRecorder(AudioManager audioManager, boolean preferInternalMic) {
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            return null;
        }
        int minBufferSize = Math.max(AudioRecord.getMinBufferSize(AUDIO_SAMPLE_RATE,
                AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT),
                AUDIO_FRAME_SAMPLES * 2);
        AudioRecord recorder = new AudioRecord(MediaRecorder.AudioSource.MIC, AUDIO_SAMPLE_RATE,
                AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT,
                minBufferSize);
        if (recorder.getState() != AudioRecord.STATE_INITIALIZED) {
            Log.w(TAG, "AudioRecord initialization failed");
            recorder.release();
            return null;
        }
        if (preferInternalMic) {
            preferBuiltInMic(audioManager, recorder);
        }
        try {
            recorder.startRecording();
        } catch (IllegalStateException | SecurityException e) {
            Log.w(TAG, "Could not start voice capture", e);
            recorder.release();
            return null;
        }
        return recorder;
    }

    private void prepareBluetoothRecorder(AudioManager audioManager, int captureSession) {
        int bluetoothRate = bluetoothCaptureUsesSco ? 8000 : AUDIO_SAMPLE_RATE;
        AudioRecord readyRecorder = waitForBluetoothRecorder(audioManager, captureSession, bluetoothRate);
        handler.post(() -> completeBluetoothRecorder(readyRecorder, captureSession, bluetoothRate));
    }

    private AudioRecord waitForBluetoothRecorder(AudioManager audioManager, int captureSession,
            int bluetoothRate) {
        long deadline = android.os.SystemClock.elapsedRealtime() + 2000;
        AudioRecord recorder = null;
        while (voiceCaptureSession.get() == captureSession
                && android.os.SystemClock.elapsedRealtime() < deadline) {
            if (recorder == null) {
                recorder = createBluetoothRecorder(audioManager, bluetoothRate);
            }
            if (recorder != null && isBluetoothHeadset(recorder.getRoutedDevice())) {
                return recorder;
            }
            if (!waitForBluetoothRoute()) {
                return recorder;
            }
        }
        return recorder;
    }

    private void completeBluetoothRecorder(AudioRecord readyRecorder, int captureSession,
            int bluetoothRate) {
        if (voiceCaptureSession.get() != captureSession
                || !bluetoothCaptureNegotiating || mode != RadioMode.TX) {
            releaseRecorder(readyRecorder);
            return;
        }
        bluetoothCaptureNegotiating = false;
        if (readyRecorder != null && isBluetoothHeadset(readyRecorder.getRoutedDevice())) {
            audioRecord.set(readyRecorder);
            voiceCaptureActive = true;
            Log.i(TAG, "Bluetooth microphone ready; starting PTT");
            radioModule.pttDown();
            callbacks.txStarted();
            startCaptureThread(readyRecorder, captureSession, bluetoothRate, true);
            new Thread(() -> playBluetoothTxReadyBeep(readyRecorder, captureSession),
                    "Bluetooth TX ready beep").start();
        } else {
            releaseRecorder(readyRecorder);
            Log.w(TAG, "Bluetooth microphone unavailable; starting PTT on built-in mic");
            releaseBluetoothCaptureRoute();
            if (!startVoiceCapture(true)) {
                endPtt();
            }
        }
    }

    private void startCaptureThread(AudioRecord recorder, int captureSession, int captureRate,
            boolean requireBluetooth) {
        new Thread(() -> captureVoiceAudio(recorder, captureSession, captureRate, requireBluetooth),
                VOICE_CAPTURE_THREAD_NAME).start();
    }

    private void preferBuiltInMic(AudioManager audioManager, AudioRecord recorder) {
        for (AudioDeviceInfo device : audioManager.getDevices(AudioManager.GET_DEVICES_INPUTS)) {
            if (device.getType() == AudioDeviceInfo.TYPE_BUILTIN_MIC) {
                if (!recorder.setPreferredDevice(device)) {
                    Log.w(TAG, "Could not select built-in microphone");
                }
                return;
            }
        }
        Log.w(TAG, "No built-in microphone available");
    }

    protected AudioRecord createBluetoothRecorder(AudioManager audioManager, int bluetoothRate) {
        AudioDeviceInfo device = findBluetoothInput(audioManager);
        if (device == null || checkSelfPermission(Manifest.permission.RECORD_AUDIO)
                != PackageManager.PERMISSION_GRANTED) {
            return null;
        }
        int bufferSize = Math.max(AudioRecord.getMinBufferSize(bluetoothRate,
                AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT),
                AUDIO_FRAME_SAMPLES * 2);
        AudioRecord recorder = new AudioRecord(MediaRecorder.AudioSource.VOICE_COMMUNICATION,
                bluetoothRate, AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT, bufferSize);
        if (recorder.getState() != AudioRecord.STATE_INITIALIZED
                || !recorder.setPreferredDevice(device)) {
            recorder.release();
            return null;
        }
        try {
            recorder.startRecording();
            return recorder;
        } catch (IllegalStateException | SecurityException e) {
            Log.w(TAG, "Could not start Bluetooth voice capture", e);
            recorder.release();
            return null;
        }
    }

    private AudioDeviceInfo findBluetoothInput(AudioManager audioManager) {
        for (AudioDeviceInfo device : audioManager.getDevices(AudioManager.GET_DEVICES_INPUTS)) {
            if (isBluetoothHeadset(device)) {
                return device;
            }
        }
        return null;
    }

    private boolean waitForBluetoothRoute() {
        try {
            Thread.sleep(50);
            return true;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        }
    }

    private boolean isBluetoothHeadset(AudioDeviceInfo device) {
        return device != null && (device.getType() == AudioDeviceInfo.TYPE_BLUETOOTH_SCO
                || Build.VERSION.SDK_INT >= Build.VERSION_CODES.S
                && device.getType() == AudioDeviceInfo.TYPE_BLE_HEADSET);
    }

    private boolean isBluetoothMediaOutput(AudioDeviceInfo device) {
        return device != null && (device.getType() == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP
                || Build.VERSION.SDK_INT >= Build.VERSION_CODES.S
                && device.getType() == AudioDeviceInfo.TYPE_BLE_HEADSET);
    }

    private boolean isBluetoothPlaybackRouteActive(AudioManager audioManager) {
        boolean headsetConnected = false;
        for (AudioDeviceInfo device : audioManager.getDevices(AudioManager.GET_DEVICES_OUTPUTS)) {
            if (isBluetoothMediaOutput(device)) {
                headsetConnected = true;
                break;
            }
        }
        if (!headsetConnected) {
            return false;
        }
        AudioDeviceInfo routedDevice = audioTrack == null ? null : audioTrack.getRoutedDevice();
        return routedDevice == null || isBluetoothMediaOutput(routedDevice);
    }

    private boolean isHandsFreeProfileConnected() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S
                && checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT)
                != PackageManager.PERMISSION_GRANTED) {
            return false;
        }
        BluetoothManager bluetoothManager = getSystemService(BluetoothManager.class);
        BluetoothAdapter adapter = bluetoothManager == null ? null : bluetoothManager.getAdapter();
        return adapter != null && adapter.getProfileConnectionState(BluetoothProfile.HEADSET)
                == BluetoothAdapter.STATE_CONNECTED;
    }

    private boolean requestBluetoothCaptureRoute(AudioManager audioManager) {
        if (!isBluetoothPlaybackRouteActive(audioManager)) {
            return false;
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            return requestModernBluetoothRoute(audioManager);
        }
        return requestLegacyBluetoothRoute(audioManager);
    }

    @RequiresApi(api = Build.VERSION_CODES.S)
    private boolean requestModernBluetoothRoute(AudioManager audioManager) {
        AudioDeviceInfo scoDevice = null;
        for (AudioDeviceInfo device : audioManager.getAvailableCommunicationDevices()) {
            if (device.getType() == AudioDeviceInfo.TYPE_BLE_HEADSET
                    && selectBluetoothCaptureRoute(audioManager, device)) {
                return true;
            }
            if (device.getType() == AudioDeviceInfo.TYPE_BLUETOOTH_SCO) {
                scoDevice = device;
            }
        }
        return scoDevice != null && isHandsFreeProfileConnected()
                && selectBluetoothCaptureRoute(audioManager, scoDevice);
    }

    private boolean requestLegacyBluetoothRoute(AudioManager audioManager) {
        if (!isHandsFreeProfileConnected()) {
            return false;
        }
        for (AudioDeviceInfo device : audioManager.getDevices(AudioManager.GET_DEVICES_OUTPUTS)) {
            if (isBluetoothHeadset(device)) {
                previousAudioMode = audioManager.getMode();
                audioManager.setMode(AudioManager.MODE_IN_COMMUNICATION);
                audioManager.startBluetoothSco();
                bluetoothCaptureRouteActive = true;
                bluetoothCaptureUsesSco = true;
                return true;
            }
        }
        return false;
    }

    @RequiresApi(api = Build.VERSION_CODES.S)
    private boolean selectBluetoothCaptureRoute(AudioManager audioManager, AudioDeviceInfo device) {
        if (!audioManager.setCommunicationDevice(device)) {
            return false;
        }
        bluetoothCaptureRouteActive = true;
        bluetoothCaptureUsesSco = device.getType() == AudioDeviceInfo.TYPE_BLUETOOTH_SCO;
        Log.i(TAG, "Selected Bluetooth microphone type " + device.getType()
                + "; audio mode " + audioManager.getMode());
        return true;
    }

    private void captureVoiceAudio(AudioRecord recorder, int captureSession, int captureRate,
            boolean requireBluetooth) {
        short[] audioBuffer = new short[AUDIO_FRAME_SAMPLES];
        short[] radioFrame = captureRate == AUDIO_SAMPLE_RATE ? audioBuffer
                : new short[AUDIO_FRAME_SAMPLES];
        int frameSamples = 0;
        int configuredFramesToSkip = activeTransport.get() instanceof BleKissRadioTransport
                ? bleTxInitialFramesToSkip : 0;
        int framesToSkip = configuredFramesToSkip;
        int skippedFrames = 0;
        while (isVoiceCaptureSessionActive(recorder, captureSession)) {
            int samples = recorder.read(audioBuffer, 0, AUDIO_FRAME_SAMPLES, AudioRecord.READ_BLOCKING);
            if (requireBluetooth && !isBluetoothHeadset(recorder.getRoutedDevice())) {
                onBluetoothCaptureLost(recorder, captureSession);
                return;
            }
            if (samples > 0) {
                if (framesToSkip > 0) {
                    framesToSkip--;
                    skippedFrames++;
                    logInitialBleFramesSkipped(framesToSkip, skippedFrames);
                } else {
                    frameSamples = sendCapturedAudio(recorder, captureSession, captureRate,
                            audioBuffer, samples, radioFrame, frameSamples);
                }
            }
        }
        if (framesToSkip > 0 && skippedFrames > 0) {
            Log.i(TAG, "BLE TX ended after discarding " + skippedFrames
                    + " of " + configuredFramesToSkip + " initial AudioRecord frames");
        }
    }

    private void logInitialBleFramesSkipped(int framesRemaining, int skippedFrames) {
        if (framesRemaining == 0) {
            Log.i(TAG, "BLE TX discarded " + skippedFrames
                    + " initial AudioRecord frames before sending audio");
        }
    }

    private void playBluetoothTxReadyBeep(AudioRecord recorder, int captureSession) {
        if (!isVoiceCaptureSessionActive(recorder, captureSession)) return;
        AudioManager audioManager = (AudioManager) getSystemService(Context.AUDIO_SERVICE);
        AudioDeviceInfo routedInput = recorder.getRoutedDevice();
        if (!isBluetoothHeadset(routedInput)) return;
        AudioDeviceInfo headset = findBluetoothTxBeepOutput(audioManager, routedInput);
        if (headset == null) {
            Log.w(TAG, "Bluetooth TX ready beep skipped: no output for input type " + routedInput.getType());
            return;
        }
        playBluetoothTxReadyBeepOnOutput(headset);
    }

    private short[] createBluetoothTxReadyBeepSamples() {
        int leadInSamples = AUDIO_SAMPLE_RATE * 300 / 1000;
        int toneSamples = AUDIO_SAMPLE_RATE * 70 / 1000;
        short[] samples = new short[leadInSamples + toneSamples];
        int fadeSamples = AUDIO_SAMPLE_RATE / 200;
        for (int i = 0; i < toneSamples; i++) {
            int fade = Math.min(Math.min(i, toneSamples - 1 - i), fadeSamples);
            double level = 0.10 * fade / fadeSamples;
            samples[leadInSamples + i] = (short) (Short.MAX_VALUE * level
                    * Math.sin(2 * Math.PI * 880 * i / AUDIO_SAMPLE_RATE));
        }
        return samples;
    }

    private void playBluetoothTxReadyBeepOnOutput(AudioDeviceInfo headset) {
        short[] samples = createBluetoothTxReadyBeepSamples();
        AudioTrack beepTrack = null;
        try {
            beepTrack = new AudioTrack.Builder()
                    .setAudioAttributes(new AudioAttributes.Builder()
                            .setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION)
                            .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                            .build())
                    .setAudioFormat(new AudioFormat.Builder()
                            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                            .setSampleRate(AUDIO_SAMPLE_RATE)
                            .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                            .build())
                    .setTransferMode(AudioTrack.MODE_STREAM)
                    .setBufferSizeInBytes(Math.max(samples.length * 2,
                            AudioTrack.getMinBufferSize(AUDIO_SAMPLE_RATE,
                                    AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT)))
                    .build();
            if (beepTrack.getState() != AudioTrack.STATE_INITIALIZED) {
                Log.w(TAG, "Bluetooth TX ready beep track was not initialized");
                return;
            }
            boolean preferred = beepTrack.setPreferredDevice(headset);
            beepTrack.play();
            int written = beepTrack.write(samples, 0, samples.length, AudioTrack.WRITE_BLOCKING);
            Log.i(TAG, "Bluetooth TX ready beep output " + headset.getType()
                    + ", preferred=" + preferred + ", samples written=" + written);
            if (written != samples.length) return;
            AudioTrack track = beepTrack;
            handler.postDelayed(() -> checkBluetoothTxReadyBeepRoute(track), 50);
            handler.postDelayed(track::release, 900);
            beepTrack = null;
        } catch (RuntimeException error) {
            Log.w(TAG, "Could not play Bluetooth TX ready beep", error);
        } finally {
            if (beepTrack != null) beepTrack.release();
        }
    }

    private void checkBluetoothTxReadyBeepRoute(AudioTrack track) {
        AudioDeviceInfo routed = track.getRoutedDevice();
        Log.i(TAG, "Bluetooth TX ready beep routed to "
                + (routed == null ? "unknown" : routed.getType()));
        if (routed != null && !isBluetoothHeadset(routed)) track.stop();
    }

    private AudioDeviceInfo findBluetoothTxBeepOutput(AudioManager audioManager, AudioDeviceInfo routedInput) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            AudioDeviceInfo selected = audioManager.getCommunicationDevice();
            if (selected != null && selected.getType() == routedInput.getType()) return selected;
            for (AudioDeviceInfo device : audioManager.getAvailableCommunicationDevices()) {
                if (device.getType() == routedInput.getType()) {
                    return device;
                }
            }
        }
        for (AudioDeviceInfo device : audioManager.getDevices(AudioManager.GET_DEVICES_OUTPUTS)) {
            if (device.getType() == routedInput.getType()) {
                return device;
            }
        }
        return null;
    }

    private void onBluetoothCaptureLost(AudioRecord recorder, int captureSession) {
        handler.post(() -> {
            if (isVoiceCaptureSessionActive(recorder, captureSession) && mode == RadioMode.TX) {
                Log.w(TAG, "Bluetooth microphone disconnected; returning TX to built-in mic");
                stopVoiceCapture();
                if (!startVoiceCapture(true)) {
                    endPtt();
                }
            }
        });
    }

    private int sendCapturedAudio(AudioRecord recorder, int captureSession, int captureRate,
            short[] audioBuffer, int samples, short[] radioFrame, int frameSamples) {
        if (captureRate == AUDIO_SAMPLE_RATE) {
            if (samples == AUDIO_FRAME_SAMPLES && isVoiceCaptureSessionActive(recorder, captureSession)) {
                sendAudioToESP32(audioBuffer, false);
            }
            return frameSamples;
        }
        for (int i = 0; i < samples && isVoiceCaptureSessionActive(recorder, captureSession); i++) {
            for (int duplicate = 0; duplicate < 2; duplicate++) {
                radioFrame[frameSamples++] = audioBuffer[i];
                if (frameSamples == AUDIO_FRAME_SAMPLES) {
                    sendAudioToESP32(radioFrame, false);
                    frameSamples = 0;
                }
            }
        }
        return frameSamples;
    }

    private boolean isVoiceCaptureSessionActive(AudioRecord recorder, int captureSession) {
        return voiceCaptureActive
                && voiceCaptureSession.get() == captureSession
                && audioRecord.get() == recorder;
    }

    private void stopVoiceCapture() {
        if (!voiceCaptureActive && audioRecord.get() == null && !bluetoothCaptureNegotiating) {
            return;
        }
        voiceCaptureActive = false;
        bluetoothCaptureNegotiating = false;
        voiceCaptureSession.incrementAndGet();
        discardPendingTxAudio();
        releaseAudioRecord();
        releaseBluetoothCaptureRoute();
    }

    private void releaseBluetoothCaptureRoute() {
        if (!bluetoothCaptureRouteActive) {
            return;
        }
        AudioManager audioManager = (AudioManager) getSystemService(Context.AUDIO_SERVICE);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            audioManager.clearCommunicationDevice();
        } else {
            audioManager.stopBluetoothSco();
        }
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S
                && audioManager.getMode() == AudioManager.MODE_IN_COMMUNICATION) {
            audioManager.setMode(previousAudioMode);
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            AudioDeviceInfo currentDevice = audioManager.getCommunicationDevice();
            Log.i(TAG, "Cleared Bluetooth microphone request; audio mode " + audioManager.getMode()
                    + ", communication device type "
                    + (currentDevice == null ? "none" : currentDevice.getType()));
        } else {
            Log.i(TAG, "Stopped Bluetooth SCO; audio mode " + audioManager.getMode());
        }
        bluetoothCaptureRouteActive = false;
        bluetoothCaptureUsesSco = false;
    }

    private void releaseAudioRecord() {
        AudioRecord recorder = audioRecord.getAndSet(null);
        releaseRecorder(recorder);
    }

    private void releaseRecorder(AudioRecord recorder) {
        if (recorder == null) {
            return;
        }
        try {
            recorder.stop();
        } catch (IllegalStateException ignored) {
            // Recorder was never started or was already stopped.
        }
        recorder.release();
    }

    public void reconnectViaUSB() {
        Log.i(TAG, connectLog("reconnectViaUSB(): clearing pending state for next attempt"));
        // Re-plug is an explicit user/device action; allow connection attempts again.
        radioMissingNotified = false;
        usbPermissionDeniedDeviceId = null;
        handler.post(() -> {
            lastConnectionError = null;
            reconcileConnections();
        });
    }

    public void renegotiateAfterFlashing() {
        Log.i(TAG, connectLog("renegotiateAfterFlashing(): closing port and resetting state before renegotiation"));
        closePortAndReset();
        reconnectViaUSB();
    }

    public void onUsbPermissionDenied() {
        handler.post(() -> handleUsbPermissionResult(pendingUsbPermissionDeviceId, false));
    }

    public LiveData<RadioConnectionState> getConnectionState() {
        return connectionState;
    }

    /**
     * Consumes the last connection error. The Connect radio screen shows it once as a transient
     * snackbar, so a stale error must not become the screen's permanent status text.
     */
    public void clearConnectionError() {
        handler.post(() -> {
            if (lastConnectionError != null) {
                lastConnectionError = null;
                scheduleConnectionStatePublish();
            }
        });
    }

    public void setBleScanForeground(boolean foreground) {
        handler.post(() -> {
            if (bleScanner != null) {
                bleScanner.setForeground(foreground);
            }
        });
    }

    public void connectUsb(String deviceId) {
        if (deviceId == null) {
            return;
        }
        handler.post(() -> {
            suppressedBleAddresses.clear();
            suppressedBleLastSeen.clear();
            usbPermissionDeniedDeviceId = null;
            connectUsbInternal(deviceId);
        });
    }

    public void connectBle(String address) {
        if (address == null) {
            return;
        }
        handler.post(() -> {
            suppressedBleAddresses.remove(address);
            suppressedBleLastSeen.remove(address);
            connectBleInternal(address);
        });
    }

    public void pairBle(String address) {
        if (address == null) {
            return;
        }
        handler.post(() -> {
            String name = bleScanner != null ? bleScanner.getDisplayName(address) : address;
            pairedRadios = Collections.unmodifiableList(
                    withPairedRadio(pairedRadios, address, name));
            suppressedBleAddresses.remove(address);
            suppressedBleLastSeen.remove(address);
            persistPairedRadios();
            connectBleInternal(address);
        });
    }

    public void forgetBle(String address) {
        if (address == null) {
            return;
        }
        handler.post(() -> {
            pairedRadios = Collections.unmodifiableList(withoutPairedRadio(pairedRadios, address));
            firmwareStatusByDevice.remove(address);
            nvsStatusByDevice.remove(address);
            persistPairedRadios();
            if (isActiveBle(address)) {
                radioMissing();
            } else {
                scheduleConnectionStatePublish();
            }
        });
    }

    public void disconnectBle() {
        handler.post(() -> {
            RadioTransport transport = activeTransport.get();
            if (transport != null && transport.getLinkType() == RadioLinkType.BLE) {
                suppressedBleAddresses.add(transport.getDeviceId());
                suppressedBleLastSeen.put(transport.getDeviceId(),
                        android.os.SystemClock.elapsedRealtime());
                radioMissing();
            }
        });
    }

    public String getActiveRadioLabel() {
        RadioTransport transport = activeTransport.get();
        if (transport == null) {
            return null;
        }
        return displayNameForTransport(transport)
                + (transport.getLinkType() == RadioLinkType.USB ? " (USB)" : " (BT)");
    }

    private String displayNameForTransport(RadioTransport transport) {
        if (transport == null) {
            return "";
        }
        if (transport.getLinkType() == RadioLinkType.USB) {
            return usbDisplayNameForId(transport.getDeviceId());
        }
        String name = radioNameByDeviceId.get(transport.getDeviceId());
        if (name != null && !name.isEmpty()) {
            return name;
        }
        return transport.getDisplayName();
    }

    private String usbDisplayNameForId(String deviceId) {
        return usbDisplayNameForName(getString(R.string.kv4p_ht),
                radioNameByDeviceId.get(deviceId), pairedRadios);
    }

    static String usbDisplayNameForName(String fallback, String name,
            List<PairedRadio> pairedRadios) {
        if (name == null || name.isEmpty()) {
            return fallback;
        }
        // USB and BLE radios share the same HELLO device name. Reusing a paired BLE
        // radio's stored name keeps the two transports labelled identically.
        PairedRadio paired = pairedRadioForName(pairedRadios, name);
        if (paired != null && !paired.getName().isEmpty()) {
            return paired.getName();
        }
        return name;
    }

    private static PairedRadio pairedRadioForName(List<PairedRadio> radios, String name) {
        if (radios == null || name == null || name.isEmpty()) {
            return null;
        }
        for (PairedRadio radio : radios) {
            if (name.equals(radio.getName())) {
                return radio;
            }
        }
        return null;
    }

    public boolean hasActiveConnection() {
        return activeTransport.get() != null;
    }

    private boolean isConnectionReady() {
        RadioTransport transport = activeTransport.get();
        return hostToEsp32 != null
            && transport != null
            && transport.isReady();
    }

    private void closePortAndReset() {
        if (firmwareOta != null) {
            firmwareOta.onDisconnected();
        }
        radioSupportsPairing = false;
        radioSecurity = null;
        callbacks.radioSecurityChanged(null);
        waitingForHello = false;
        cancelHelloTimeout();
        abandonAudioFocus();
        if (physicalPttOwned) {
            physicalPttOwned = false;
            callbacks.forcedPttEnd();
        }
        radioModule.detachSender();
        hostToEsp32 = null;
        connectingDeviceId = null;
        connectingLink = RadioLinkType.NONE;
        RadioTransport transport = activeTransport.getAndSet(null);
        if (transport != null) {
            radioNameByDeviceId.remove(transport.getDeviceId());
            try {
                transport.close();
            } catch (Exception ignored) {
                // Best-effort cleanup during teardown.
            }
        }
        scheduleConnectionStatePublish();
    }

    private void reconcileConnections() {
        handler.post(this::tickPositionBeacon);
        activeUsbConnectAttemptId = ++usbConnectAttemptSeq;
        pruneBleSuppressions();
        ConnectionPolicy.Input input = buildPolicyInput();
        ConnectionPolicy.Decision decision = ConnectionPolicy.decide(input);
        String summary = connectionStateSummary();
        // This runs every 500 ms; only log when something actually changes so logcat stays usable.
        if (decision.hasAction() || !summary.equals(lastReconcileLogSummary)) {
            Log.d(TAG, connectLog("reconcileConnections(): state=" + summary
                    + ",decision=" + decision.hasAction()));
            lastReconcileLogSummary = summary;
        }
        applyConnectionDecision(decision);
        // With no USB radio and no active connection, tell the UI the radio is missing so it can
        // prompt the user to plug it in. This also covers the initial app launch case.
        if (input.activeDevice == null && !input.connecting
                && (input.usbDevices == null || input.usbDevices.isEmpty())) {
            notifyRadioMissing();
        }
        scheduleConnectionStatePublish();
    }

    private ConnectionPolicy.Input buildPolicyInput() {
        ConnectionPolicy.Input input = new ConnectionPolicy.Input();
        input.bluetoothReady = bleScanner != null && bleScanner.isBluetoothReady();
        input.scanning = bleScanner != null && bleScanner.isEnabled();
        input.connecting = connectingDeviceId != null;
        input.connectingLink = connectingLink;
        RadioDeviceInfo activeDevice = buildActiveDeviceInfo();
        input.activeDevice = activeDevice;
        input.activeDeviceUnusable = activeDevice != null
                && activeDevice.isFirmwareUpdateRequired();
        input.usbDevices = buildUsbDeviceInfos();
        input.visibleBleDevices = buildVisibleBleDeviceInfos();
        input.pairedAddresses = pairedAddresses();
        input.suppressedAddresses = new HashSet<>(suppressedBleAddresses);
        return input;
    }

    private void applyConnectionDecision(ConnectionPolicy.Decision decision) {
        if (!decision.hasAction()) {
            return;
        }
        if (decision.cancelBleAttempt) {
            RadioTransport transport = activeTransport.get();
            if (transport != null && transport.getLinkType() == RadioLinkType.BLE) {
                closePortAndReset();
            }
        }
        if (decision.stopScan && bleScanner != null) {
            bleScanner.stop();
        }
        if (decision.connectUsbId != null) {
            connectUsbInternal(decision.connectUsbId);
            return;
        }
        if (decision.connectBleAddress != null) {
            connectBleInternal(decision.connectBleAddress);
            return;
        }
        if (decision.startScan && bleScanner != null) {
            bleScanner.start();
        }
    }

    private void connectUsbInternal(String deviceId) {
        if (deviceId != null && deviceId.equals(usbPermissionDeniedDeviceId)) {
            // Don't keep re-prompting after the user denied access; wait for a manual retry or
            // a re-plug, both of which clear this marker.
            return;
        }
        UsbSerialDriver driver = findUsbDriver(deviceId);
        if (driver == null) {
            failConnection("USB radio not found");
            return;
        }
        if (usbManager == null || !usbManager.hasPermission(driver.getDevice())) {
            requestUsbPermission(driver);
            return;
        }
        openUsbDriver(driver);
    }

    private void requestUsbPermission(UsbSerialDriver driver) {
        UsbDevice device = driver.getDevice();
        String deviceId = device.getDeviceName();
        pendingUsbPermissionDeviceId = deviceId;
        connectingDeviceId = deviceId;
        connectingLink = RadioLinkType.USB;
        lastConnectionError = null;
        if (bleScanner != null) {
            bleScanner.stop();
        }
        Log.i(TAG, connectLog("requestUsbPermission(): requesting permission for " + deviceId));
        Intent permissionIntent = new Intent(ACTION_USB_PERMISSION)
                .setPackage(getPackageName());
        PendingIntent pendingIntent = PendingIntent.getBroadcast(
            this,
            deviceId.hashCode(),
            permissionIntent,
            PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE
        );
        if (usbManager != null) {
            usbManager.requestPermission(device, pendingIntent);
        }
        scheduleConnectionStatePublish();
    }

    private void openUsbDriver(UsbSerialDriver driver) {
        UsbDevice device = driver.getDevice();
        String deviceId = device.getDeviceName();
        RadioTransport current = activeTransport.get();
        if (current != null) {
            closePortAndReset();
        }
        setMode(RadioMode.STARTUP);
        clearRadioTypeAndLimits();
        lastConnectionError = null;
        connectingDeviceId = deviceId;
        connectingLink = RadioLinkType.USB;
        if (bleScanner != null) {
            bleScanner.stop();
        }
        firmwareStatusByDevice.put(deviceId, FirmwareStatus.UNKNOWN);
        nvsStatusByDevice.put(deviceId, NvsStatus.UNKNOWN);
        UsbDeviceConnection connection = usbManager != null ? usbManager.openDevice(device) : null;
        if (connection == null) {
            failConnection("Could not open USB radio");
            return;
        }
        UsbSerialPort serialPort = driver.getPorts().get(0);
        Log.d(TAG, connectLog("openUsbDriver(): serialPort=" + serialPort));
        try {
            serialPort.open(connection);
            serialPort.setParameters(115200, 8, UsbSerialPort.STOPBITS_1,
                    UsbSerialPort.PARITY_NONE);
        } catch (Exception error) {
            Log.w(TAG, connectLog("openUsbDriver(): couldn't open USB serial port"), error);
            try {
                serialPort.close();
            } catch (Exception ignored) {
                // Best-effort cleanup after a partial open.
            }
            failConnection("Could not open USB radio");
            return;
        }
        try { // These settings needed for better data transfer on Adafruit QT Py ESP32-S2
            serialPort.setRTS(true);
            serialPort.setDTR(true);
        } catch (Exception ignored) {
            // Ignore, may not be supported on all devices.
        }
        RadioTransport transport = new UsbSerialRadioTransport(serialPort, handler, deviceId,
                usbDisplayName(device));
        activeTransport.set(transport);
        transport.start(createTransportListener(transport));
        scheduleConnectionStatePublish();
    }

    private void connectBleInternal(String address) {
        BleRadioScanner.ScanEntry entry = bleScanner != null ? bleScanner.find(address) : null;
        if (entry == null) {
            failConnection("Bluetooth radio not found");
            return;
        }
        RadioTransport current = activeTransport.get();
        if (current != null) {
            closePortAndReset();
        }
        setMode(RadioMode.STARTUP);
        clearRadioTypeAndLimits();
        lastConnectionError = null;
        connectingDeviceId = address;
        connectingLink = RadioLinkType.BLE;
        bleScanner.stop();
        firmwareStatusByDevice.put(address, FirmwareStatus.UNKNOWN);
        nvsStatusByDevice.put(address, NvsStatus.UNKNOWN);
        RadioTransport transport = new BleKissRadioTransport(this, handler,
                entry.getDevice(), address, entry.getName());
        activeTransport.set(transport);
        transport.start(createTransportListener(transport));
        scheduleConnectionStatePublish();
    }

    private void handleUsbPermissionResult(String deviceId, boolean granted) {
        if (deviceId == null || !deviceId.equals(pendingUsbPermissionDeviceId)) {
            return;
        }
        pendingUsbPermissionDeviceId = null;
        if (!granted) {
            usbPermissionDeniedDeviceId = deviceId;
            failConnection("USB permission denied");
            return;
        }
        usbPermissionDeniedDeviceId = null;
        connectUsbInternal(deviceId);
    }

    private void failConnection(String message) {
        connectingDeviceId = null;
        connectingLink = RadioLinkType.NONE;
        lastConnectionError = message;
        radioMissing();
    }

    private final BroadcastReceiver usbPermissionReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            if (!ACTION_USB_PERMISSION.equals(intent.getAction())) {
                return;
            }
            boolean granted = intent.getBooleanExtra(UsbManager.EXTRA_PERMISSION_GRANTED, false);
            UsbDevice device = usbDeviceExtra(intent);
            String deviceId = device != null ? device.getDeviceName()
                    : pendingUsbPermissionDeviceId;
            handleUsbPermissionResult(deviceId, granted);
        }
    };

    @SuppressWarnings("deprecation")
    private UsbDevice usbDeviceExtra(Intent intent) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            return intent.getParcelableExtra(UsbManager.EXTRA_DEVICE, UsbDevice.class);
        }
        return intent.getParcelableExtra(UsbManager.EXTRA_DEVICE);
    }

    private void initializePairedRadios() {
        connectionStoreExecutor = Executors.newSingleThreadExecutor();
        try {
            pairedRadioStore = new RoomPairedRadioStore(
                    AppDatabase.getInstance(getApplicationContext()));
        } catch (RuntimeException error) {
            Log.w(TAG, "Unable to open paired radio storage", error);
            return;
        }
        connectionStoreExecutor.execute(() -> {
            List<PairedRadio> loaded;
            try {
                loaded = pairedRadioStore.getAll();
            } catch (RuntimeException error) {
                Log.w(TAG, "Unable to load paired radios", error);
                return;
            }
            handler.post(() -> {
                pairedRadios = Collections.unmodifiableList(new ArrayList<>(loaded));
                scheduleConnectionStatePublish();
            });
        });
    }

    private void persistPairedRadios() {
        List<PairedRadio> snapshot = new ArrayList<>(pairedRadios);
        PairedRadioStore store = pairedRadioStore;
        ExecutorService executor = connectionStoreExecutor;
        if (store == null || executor == null) {
            return;
        }
        try {
            executor.execute(() -> {
                try {
                    store.saveAll(snapshot);
                } catch (RuntimeException error) {
                    Log.w(TAG, "Unable to save paired radios", error);
                }
            });
        } catch (java.util.concurrent.RejectedExecutionException error) {
            Log.d(TAG, "Ignoring paired radio save after service shutdown", error);
        }
    }

    private List<PairedRadio> withPairedRadio(List<PairedRadio> current, String address,
            String name) {
        List<PairedRadio> result = new ArrayList<>(current);
        for (int i = 0; i < result.size(); i++) {
            PairedRadio existing = result.get(i);
            if (existing.getAddress().equals(address)) {
                String nextName = name == null || name.isEmpty() ? existing.getName() : name;
                result.set(i, new PairedRadio(address, nextName));
                return result;
            }
        }
        result.add(new PairedRadio(address, name));
        return result;
    }

    private List<PairedRadio> withoutPairedRadio(List<PairedRadio> current, String address) {
        List<PairedRadio> result = new ArrayList<>();
        for (PairedRadio radio : current) {
            if (!radio.getAddress().equals(address)) {
                result.add(radio);
            }
        }
        return result;
    }

    private Set<String> pairedAddresses() {
        Set<String> result = new HashSet<>();
        for (PairedRadio radio : pairedRadios) {
            result.add(radio.getAddress());
        }
        return result;
    }

    private boolean isPaired(String address) {
        for (PairedRadio radio : pairedRadios) {
            if (radio.getAddress().equals(address)) {
                return true;
            }
        }
        return false;
    }

    private boolean isActiveBle(String address) {
        RadioTransport transport = activeTransport.get();
        return transport != null
                && transport.getLinkType() == RadioLinkType.BLE
                && transport.getDeviceId().equals(address);
    }

    private boolean isActiveUsb(String deviceId) {
        RadioTransport transport = activeTransport.get();
        return transport != null
                && transport.getLinkType() == RadioLinkType.USB
                && transport.getDeviceId().equals(deviceId);
    }

    private void pruneBleSuppressions() {
        if (suppressedBleAddresses.isEmpty()) {
            return;
        }
        long now = android.os.SystemClock.elapsedRealtime();
        List<String> expired = new ArrayList<>();
        for (String address : suppressedBleAddresses) {
            if (bleScanner != null && bleScanner.find(address) != null) {
                suppressedBleLastSeen.put(address, now);
                continue;
            }
            Long lastSeen = suppressedBleLastSeen.get(address);
            if (lastSeen == null || now - lastSeen > BLE_SUPPRESSION_GRACE_MS) {
                expired.add(address);
            }
        }
        for (String address : expired) {
            suppressedBleAddresses.remove(address);
            suppressedBleLastSeen.remove(address);
        }
    }

    private List<UsbSerialDriver> findSupportedUsbDrivers() {
        UsbManager manager = usbManager;
        if (manager == null) {
            return Collections.emptyList();
        }
        List<UsbSerialDriver> result = new ArrayList<>();
        for (UsbSerialDriver driver : UsbSerialProber.getDefaultProber().findAllDrivers(manager)) {
            if (isESP32Device(driver.getDevice())) {
                result.add(driver);
            }
        }
        return result;
    }

    private UsbSerialDriver findUsbDriver(String deviceId) {
        for (UsbSerialDriver driver : findSupportedUsbDrivers()) {
            if (driver.getDevice().getDeviceName().equals(deviceId)) {
                return driver;
            }
        }
        return null;
    }

    private List<RadioDeviceInfo> buildUsbDeviceInfos() {
        List<RadioDeviceInfo> result = new ArrayList<>();
        for (UsbSerialDriver driver : findSupportedUsbDrivers()) {
            UsbDevice device = driver.getDevice();
            String deviceId = device.getDeviceName();
            boolean connected = isActiveUsb(deviceId);
            boolean connecting = deviceId.equals(connectingDeviceId)
                    && connectingLink == RadioLinkType.USB;
            result.add(new RadioDeviceInfo(RadioDeviceInfo.Kind.USB, deviceId,
                    usbDisplayNameForId(deviceId), usbDetail(device), false, connected, connecting,
                    true, firmwareStatus(deviceId), 0));
        }
        result.sort(java.util.Comparator
                .comparing((RadioDeviceInfo device) -> !device.isConnected())
                .thenComparing(RadioDeviceInfo::getName, String.CASE_INSENSITIVE_ORDER)
                .thenComparing(RadioDeviceInfo::getId));
        return result;
    }

    private List<RadioDeviceInfo> buildVisibleBleDeviceInfos() {
        if (bleScanner == null) {
            return Collections.emptyList();
        }
        List<RadioDeviceInfo> result = new ArrayList<>();
        for (BleRadioScanner.ScanEntry entry : bleScanner.getEntries()) {
            String address = entry.getAddress();
            result.add(new RadioDeviceInfo(RadioDeviceInfo.Kind.BLE, address, entry.getName(),
                    "", isPaired(address), isActiveBle(address),
                    address.equals(connectingDeviceId) && connectingLink == RadioLinkType.BLE,
                    true, firmwareStatus(address), entry.getRssi()));
        }
        return result;
    }

    private List<RadioDeviceInfo> buildPairedBleDeviceInfos() {
        List<RadioDeviceInfo> result = new ArrayList<>();
        for (PairedRadio radio : pairedRadios) {
            String address = radio.getAddress();
            BleRadioScanner.ScanEntry entry = bleScanner != null ? bleScanner.find(address) : null;
            result.add(new RadioDeviceInfo(RadioDeviceInfo.Kind.BLE, address,
                    entry != null ? entry.getName() : radio.getName(), "", true,
                    isActiveBle(address),
                    address.equals(connectingDeviceId) && connectingLink == RadioLinkType.BLE,
                    entry != null, firmwareStatus(address), entry != null ? entry.getRssi() : 0));
        }
        result.sort(java.util.Comparator
                .comparing((RadioDeviceInfo device) -> !device.isConnected())
                .thenComparing(RadioDeviceInfo::getName, String.CASE_INSENSITIVE_ORDER)
                .thenComparing(RadioDeviceInfo::getId));
        return result;
    }

    private List<RadioDeviceInfo> buildDiscoveredBleDeviceInfos() {
        Set<String> paired = pairedAddresses();
        Set<String> included = new HashSet<>();
        List<RadioDeviceInfo> result = new ArrayList<>();
        if (bleScanner != null) {
            for (BleRadioScanner.ScanEntry entry : bleScanner.getEntries()) {
                String address = entry.getAddress();
                if (paired.contains(address)) {
                    continue;
                }
                included.add(address);
                result.add(new RadioDeviceInfo(RadioDeviceInfo.Kind.BLE, address,
                        entry.getName(), "", false, isActiveBle(address),
                        address.equals(connectingDeviceId) && connectingLink == RadioLinkType.BLE,
                        true, firmwareStatus(address), entry.getRssi()));
            }
        }
        // A connected radio may no longer be advertising, but it must stay in the list so the
        // user can disconnect it.
        RadioTransport transport = activeTransport.get();
        if (transport != null && transport.getLinkType() == RadioLinkType.BLE) {
            String address = transport.getDeviceId();
            if (!paired.contains(address) && !included.contains(address)) {
                result.add(new RadioDeviceInfo(RadioDeviceInfo.Kind.BLE, address,
                        displayNameForTransport(transport), "", false, true, false, true,
                        firmwareStatus(address), 0));
            }
        }
        result.sort(java.util.Comparator
                .comparing((RadioDeviceInfo device) -> !device.isConnected())
                .thenComparing(RadioDeviceInfo::getName, String.CASE_INSENSITIVE_ORDER)
                .thenComparing(RadioDeviceInfo::getId));
        return result;
    }

    private RadioDeviceInfo buildActiveDeviceInfo() {
        RadioTransport transport = activeTransport.get();
        if (transport == null) {
            return null;
        }
        RadioDeviceInfo.Kind kind = transport.getLinkType() == RadioLinkType.BLE
                ? RadioDeviceInfo.Kind.BLE : RadioDeviceInfo.Kind.USB;
        String deviceId = transport.getDeviceId();
        String detail = kind == RadioDeviceInfo.Kind.USB ? usbDetailForId(deviceId) : "";
        BleRadioScanner.ScanEntry entry = bleScanner != null ? bleScanner.find(deviceId) : null;
        return new RadioDeviceInfo(kind, deviceId, displayNameForTransport(transport), detail,
                kind == RadioDeviceInfo.Kind.BLE && isPaired(deviceId), true, false, true,
                firmwareStatus(deviceId), entry != null ? entry.getRssi() : 0);
    }

    private FirmwareStatus firmwareStatus(String deviceId) {
        return firmwareStatusByDevice.getOrDefault(deviceId, FirmwareStatus.UNKNOWN);
    }

    private String usbDetailForId(String deviceId) {
        for (UsbSerialDriver driver : findSupportedUsbDrivers()) {
            if (driver.getDevice().getDeviceName().equals(deviceId)) {
                return usbDetail(driver.getDevice());
            }
        }
        return "";
    }

    private String usbDisplayName(UsbDevice device) {
        String serial = safeUsbSerial(device);
        if (serial != null && !serial.isEmpty()) {
            return serial;
        }
        String product = device.getProductName();
        if (product != null && !product.isEmpty()) {
            return product;
        }
        return String.format(Locale.US, "USB %04X:%04X",
                device.getVendorId(), device.getProductId());
    }

    private String usbDetail(UsbDevice device) {
        String serial = safeUsbSerial(device);
        String vidPid = String.format(Locale.US, "%04X:%04X",
                device.getVendorId(), device.getProductId());
        if (serial != null && !serial.isEmpty() && !serial.equals(usbDisplayName(device))) {
            return serial + " · " + vidPid;
        }
        return vidPid;
    }

    private String safeUsbSerial(UsbDevice device) {
        try {
            return device.getSerialNumber();
        } catch (SecurityException error) {
            return null;
        }
    }

    private void scheduleConnectionStatePublish() {
        if (connectionStatePublishScheduled) {
            return;
        }
        connectionStatePublishScheduled = true;
        handler.postDelayed(() -> {
            connectionStatePublishScheduled = false;
            publishConnectionState();
        }, CONNECTION_STATE_PUBLISH_DELAY_MS);
    }

    private void publishConnectionState() {
        RadioConnectionState next = buildConnectionState();
        if (!next.equals(connectionState.getValue())) {
            connectionState.setValue(next);
        }
    }

    private RadioConnectionState buildConnectionState() {
        return new RadioConnectionState(
                buildActiveDeviceInfo(),
                buildUsbDeviceInfos(),
                buildPairedBleDeviceInfos(),
                buildDiscoveredBleDeviceInfos(),
                bleScanner != null && bleScanner.isEnabled(),
                bleScanner != null && bleScanner.isBluetoothReady(),
                bleScanner != null ? bleScanner.getLastError() : null,
                lastConnectionError);
    }

    private boolean isESP32Device(UsbDevice device) {
        int vendorId = device.getVendorId();
        int productId = device.getProductId();
        for (int i = 0; i < ESP32_VENDOR_IDS.length; i++) {
            if (vendorId == ESP32_VENDOR_IDS[i] && productId == ESP32_PRODUCT_IDS[i]) {
                return true;
            }
        }
        return false;
    }

    private RadioTransport.Listener createTransportListener(RadioTransport transport) {
        return new RadioTransport.Listener() {
            @Override
            public void onBytes(byte[] bytes) {
                processRadioBytes(bytes);
            }

            @Override
            public void onReady() {
                if (activeTransport.get() != transport) {
                    return;
                }
                connectingDeviceId = null;
                connectingLink = RadioLinkType.NONE;
                lastConnectionError = null;
                firmwareStatusByDevice.put(transport.getDeviceId(), FirmwareStatus.UNKNOWN);
                nvsStatusByDevice.put(transport.getDeviceId(), NvsStatus.UNKNOWN);
                radioNameByDeviceId.remove(transport.getDeviceId());
                callbacks.hideSnackBar();
                hostToEsp32 = new Protocol.Sender(transport::writeAsync);
                radioModule.attachSender(hostToEsp32);
                Log.i(TAG, connectLog(transport.getName() + " connected; starting handshake"));
                startProtocolHandshake();
                scheduleConnectionStatePublish();
            }

            @Override
            public void onDisconnected() {
                if (activeTransport.get() == transport) {
                    Log.i(TAG, connectLog(transport.getName() + " disconnected"));
                    lastConnectionError = null;
                    radioMissing();
                }
            }

            @Override
            public void onError(Exception error) {
                if (activeTransport.get() == transport) {
                    Log.w(TAG, connectLog(transport.getName() + " transport error"), error);
                    if (audioTrack != null) {
                        audioTrack.stop();
                    }
                    lastConnectionError = "Connection failed";
                    if (transport.getLinkType() == RadioLinkType.BLE) {
                        suppressedBleAddresses.add(transport.getDeviceId());
                        suppressedBleLastSeen.put(transport.getDeviceId(),
                                android.os.SystemClock.elapsedRealtime());
                    }
                    radioMissing();
                }
            }
        };
    }

    private synchronized void processRadioBytes(byte[] data) {
        esp32DataStreamParser.processBytes(data);
    }

    public void radioConnected() {
        Log.i(TAG, connectLog("radioConnected(): handshake complete; state=" + connectionStateSummary()));
        radioMissingNotified = false;
        // Acquire WakeLock if not already held to ensure audio processing continues in background.
        if (wakeLock != null && !wakeLock.isHeld()) {
            wakeLock.acquire();
        }
        callbacks.radioConnected();
    }

    private void startProtocolHandshake() {
        int handshakeId = ++handshakeSeq;
        activeHandshakeId = handshakeId;
        waitingForHello = true;
        callbacks.radioModuleHandshake();
        Log.i(TAG, handshakeLog(handshakeId, "start(): waiting for HELLO(version)"));
        scheduleHelloTimeout(handshakeId);
    }

    private void scheduleHelloTimeout(int handshakeId) {
        cancelHelloTimeout();
        helloTimeoutRunnable = () -> {
            if (!waitingForHello || activeHandshakeId != handshakeId) {
                return;
            }
            waitingForHello = false;
            Log.w(TAG, handshakeLog(handshakeId, "waitForHello(): timed out after " + HELLO_TIMEOUT_MS + "ms"));
            markActiveFirmwareStatus(FirmwareStatus.MISSING);
            setMode(RadioMode.BAD_FIRMWARE);
            callbacks.missingFirmware();
        };
        handler.postDelayed(helloTimeoutRunnable, HELLO_TIMEOUT_MS);
    }

    private void cancelHelloTimeout() {
        if (helloTimeoutRunnable != null) {
            handler.removeCallbacks(helloTimeoutRunnable);
            helloTimeoutRunnable = null;
        }
    }

    private void handleHelloReceived(Optional<Protocol.Hello> hello) {
        int handshakeId;
        if (waitingForHello) {
            waitingForHello = false;
            handshakeId = activeHandshakeId;
            cancelHelloTimeout();
            Log.d(TAG, handshakeLog(handshakeId, "HELLO received: " + hello));
        } else {
            handshakeId = ++handshakeSeq;
            activeHandshakeId = handshakeId;
            Log.i(TAG, handshakeLog(handshakeId, "HELLO received outside active wait; validating firmware state"));
        }
        validateHello(handshakeId, hello);
    }

    private void validateHello(int handshakeId, Optional<Protocol.Hello> hello) {
        if (!hello.isPresent()) {
            Log.e(TAG, handshakeLog(handshakeId, "HELLO missing valid Hello payload; firmware upgrade required"));
            markActiveFirmwareStatus(FirmwareStatus.OUTDATED);
            callbacks.incorrectFirmware(0);
            setMode(RadioMode.BAD_FIRMWARE);
            return;
        }

        Protocol.Hello helloPayload = hello.get();
        Protocol.FirmwareVersion version = helloPayload.getVersion();
        Log.d(TAG, handshakeLog(handshakeId, "hello=" + helloPayload));

        // Our firmware is not backwards or forwards compatible, so ensure radio has
        // the exact required firmware version for this app version.
        if (version.getVer() != FirmwareUtils.PACKAGED_FIRMWARE_VER) {
            markActiveFirmwareStatus(FirmwareStatus.OUTDATED);
            callbacks.incorrectFirmware(version.getVer());
            setMode(RadioMode.BAD_FIRMWARE);
            return;
        }

        radioSupportsPairing = version.isHasBlePairing();
        if (helloPayload.getDeviceState() != null
                && helloPayload.getDeviceState().getLastError() == Protocol.DEVICE_STATE_ERROR_PAIRING_REQUIRED) {
            // The radio refuses unpaired phones and told us nothing else. Once this phone
            // pairs, it sends a full HELLO and setup continues from there.
            Log.i(TAG, handshakeLog(handshakeId, "radio requires pairing"));
            getHostToEsp32().setFlowControlWindow(version.getWindowSize());
            RadioTransport transport = activeTransport.get();
            if (transport != null && transport.supportsPairing() && transport.isPairedWithPhone()) {
                // Paired before: encrypting with the bond is enough (the radio then sends HELLO again).
                transport.requestSecureLink(ok -> {
                    if (!ok) callbacks.pairingRequired();
                });
            } else {
                callbacks.pairingRequired();
            }
            return;
        }

        handleHello(helloPayload);
        if (Protocol.RadioStatus.RADIO_STATUS_NOT_FOUND.equals(version.getRadioModuleStatus())) {
            Log.w(TAG, handshakeLog(handshakeId, "radio module not found"));
            setMode(RadioMode.BAD_FIRMWARE);
            callbacks.radioModuleNotFound();
            return;
        }

        getHostToEsp32().setFlowControlWindow(version.getWindowSize());
        handleInitialDeviceState(helloPayload.getDeviceState());
        markRadioTransportReady();
        Log.i(TAG, handshakeLog(handshakeId, "HELLO version OK; proceeding with radio communication"));
        setMode(RadioMode.RX);
        openFirmwareAudio();
        // Turn off scanning if it was on (e.g. if radio was unplugged briefly and reconnected)
        setScanning(false);
        radioConnected();
        updateNvsStatus(version);
        onConnectedForPairing();
    }

    // === Pairing (see RadioSecurity) ===

    private boolean radioSupportsPairing = false;
    private volatile RadioSecurity.Status radioSecurity;

    /** What the radio last said about pairing, or null if it doesn't support it or isn't connected. */
    public RadioSecurity.Status getRadioSecurity() {
        return radioSecurity;
    }

    /** Whether the connected radio and link can pair (BLE to firmware with pairing support). */
    public boolean canPairWithRadio() {
        RadioTransport transport = activeTransport.get();
        return radioSupportsPairing && transport != null && transport.supportsPairing();
    }

    private void onConnectedForPairing() {
        if (!radioSupportsPairing) {
            return;
        }
        RadioTransport transport = activeTransport.get();
        if (transport != null && transport.supportsPairing() && transport.isPairedWithPhone()) {
            // Already paired: encrypt this link with the bond (no prompt), so it's trusted.
            transport.requestSecureLink(ok -> sendSecurity(RadioSecurity.get()));
        } else {
            sendSecurity(RadioSecurity.get());
        }
    }

    /**
     * Pairs this phone with the radio. The radio must be accepting pairings (just
     * powered on, or opened from a paired phone); the phone shows its own prompt
     * for the passkey that the radio's LEDs blink.
     */
    public void pairWithRadio() {
        RadioTransport transport = activeTransport.get();
        if (transport == null || !transport.supportsPairing()) {
            callbacks.pairingFinished(false);
            return;
        }
        transport.requestSecureLink(ok -> handler.post(() -> {
            callbacks.pairingFinished(ok);
            if (ok) {
                sendSecurity(RadioSecurity.get());
            }
        }));
    }

    /** Shows the pairing instructions on the main screen (see callbacks.pairingOffered). */
    public void offerPairing() {
        callbacks.pairingOffered();
    }

    public void setRequirePairing(boolean require) {
        sendSecurity(RadioSecurity.setRequire(require));
    }

    /** Makes the radio forget every paired phone, this one included. */
    public void forgetAllPairedPhones() {
        sendSecurity(RadioSecurity.forgetAll());
    }

    /** Lets another phone pair for 2 minutes; the radio's LEDs blink a new passkey. */
    public void openPairingWindow() {
        sendSecurity(RadioSecurity.openWindow());
    }

    private void sendSecurity(byte[] payload) {
        Protocol.Sender sender = hostToEsp32;
        if (sender != null && radioSupportsPairing) {
            sender.sendSecurity(payload);
        }
    }

    private void handleSecurityReply(RadioSecurity.Reply reply) {
        if (reply == null) {
            return;
        }
        if (reply.getStatus() != RadioSecurity.STATUS_OK) {
            Log.w(TAG, "Radio security op " + reply.getOp() + " failed: status " + reply.getStatus());
        }
        radioSecurity = reply.getState();
        callbacks.radioSecurityChanged(reply.getState());
    }

    // === Firmware updates over the link (see FirmwareOtaController) ===

    private FirmwareOtaController firmwareOta;

    private synchronized FirmwareOtaController firmwareOta() {
        if (firmwareOta == null) {
            firmwareOta = new FirmwareOtaController(new FirmwareOtaController.Host() {
                @Override public Protocol.Sender sender() { return hostToEsp32; }
                @Override public void postDelayed(Runnable task, long delayMs) { handler.postDelayed(task, delayMs); }
                @Override public void cancel(Runnable task) { handler.removeCallbacks(task); }
                @Override public void onProgress(int percent) { callbacks.firmwareOtaProgress(percent); }
                @Override public void onFinished() {
                    callbacks.firmwareOtaFinished(true, getString(R.string.firmware_ota_done));
                }
                @Override public void onFailed(FirmwareOtaController.Problem problem) {
                    callbacks.firmwareOtaFinished(false, getString(firmwareOtaMessage(problem)));
                }
            });
        }
        return firmwareOta;
    }

    private static int firmwareOtaMessage(FirmwareOtaController.Problem problem) {
        switch (problem) {
            case UNSUPPORTED: return R.string.firmware_ota_unsupported;
            case NOT_AUTHORIZED: return R.string.firmware_ota_not_authorized;
            case BUSY: return R.string.firmware_ota_busy;
            case TOO_LARGE: return R.string.firmware_ota_too_large;
            case FLASH_ERROR: return R.string.firmware_ota_flash_error;
            case TIMEOUT: return R.string.firmware_ota_timeout;
            case DISCONNECTED: return R.string.firmware_ota_disconnected;
            case VERIFY_FAILED:
            default: return R.string.firmware_ota_verify_failed;
        }
    }

    /** Whether the connected radio can be updated over Bluetooth from this phone right now. */
    public boolean canUpdateFirmwareOverLink() {
        RadioSecurity.Status status = radioSecurity;
        return radioSupportsPairing && status != null && status.isTrusted();
    }

    /** Sends the firmware bundled with this app to the connected radio over the link. */
    public void startFirmwareUpdateOverLink() {
        handler.post(() -> {
            if (!canUpdateFirmwareOverLink()) {
                callbacks.firmwareOtaFinished(false, getString(R.string.firmware_ota_not_authorized));
                return;
            }
            byte[] image;
            try {
                image = FirmwareUtils.bundledAppImage(getApplicationContext());
            } catch (RuntimeException e) {
                callbacks.firmwareOtaFinished(false, getString(R.string.firmware_ota_verify_failed));
                return;
            }
            firmwareOta().start(image);
        });
    }

    public void cancelFirmwareUpdate() {
        handler.post(() -> {
            if (firmwareOta != null) firmwareOta.abort();
        });
    }

    public boolean isFirmwareUpdating() {
        FirmwareOtaController c = firmwareOta;
        return c != null && c.isActive();
    }

    private String handshakeLog(int handshakeId, String message) {
        return "handshake#" + handshakeId
            + "/connect#" + getActiveUsbConnectAttemptId()
            + " " + threadTag()
            + " " + message;
    }

    // Called in many situations where radio connection is found to be broken
    private void radioMissing() {
        Log.i(TAG, connectLog("radioMissing(): state=" + connectionStateSummary()));
        stopVoiceCapture();
        closePortAndReset();
        notifyRadioMissing();
        if (wakeLock != null && wakeLock.isHeld()) {
            wakeLock.release(); // Don't keep screen on
        }
        scheduleConnectionStatePublish();
    }

    private void notifyRadioMissing() {
        if (!radioMissingNotified) {
            radioMissingNotified = true;
            callbacks.radioMissing(); // Notify UI only on transition into missing state
        }
    }

    int getActiveUsbConnectAttemptId() {
        return activeUsbConnectAttemptId;
    }

    private String connectLog(String message) {
        return "connect#" + activeUsbConnectAttemptId + " " + threadTag() + " " + message;
    }

    private String connectionStateSummary() {
        RadioTransport transport = activeTransport.get();
        return "mode=" + mode
            + ",hostToEsp32=" + (hostToEsp32 != null)
            + ",activeTransport=" + (transport != null ? transport.getName() : "null")
            + ",activeTransportReady=" + (transport != null && transport.isReady())
            + ",usbPermissionPending=" + (pendingUsbPermissionDeviceId != null)
            + ",connecting=" + connectingDeviceId
            + ",radioMissingNotified=" + radioMissingNotified;
    }

    static String threadTag() {
        Thread thread = Thread.currentThread();
        return "thread=" + thread.getName() + "#" + thread.getId();
    }

    public RadioModuleType getRadioType() {
        Protocol.RfModuleType rfModuleType = radioModule.getRfModuleType();
        if (Protocol.RfModuleType.RF_SA818_UHF.equals(rfModuleType)) {
            return RadioModuleType.UHF;
        }
        if (Protocol.RfModuleType.RF_SA818_VHF.equals(rfModuleType)) {
            return RadioModuleType.VHF;
        }
        return RadioModuleType.UNKNOWN;
    }

    private void clearRadioTypeAndLimits() {
        radioModule.clearFirmwareVersion();
        callbacks.setRadioType(RadioModuleType.UNKNOWN);
    }

    public void handleHello(Protocol.Hello hello) {
        radioModule.seedFirmwareVersion(hello.getVersion());
        markActiveFirmwareStatus(FirmwareStatus.OK);
        callbacks.setRadioType(getRadioType());
        updateTxLimitsForBand();

        String name = hello.getName();
        if (name == null || name.isEmpty()) {
            return;
        }
        RadioTransport transport = activeTransport.get();
        if (transport == null) {
            return;
        }
        String deviceId = transport.getDeviceId();
        radioNameByDeviceId.put(deviceId, name);
        if (transport.getLinkType() == RadioLinkType.BLE && isPaired(deviceId)) {
            List<PairedRadio> updated = withPairedRadio(pairedRadios, deviceId, name);
            if (!updated.equals(pairedRadios)) {
                pairedRadios = Collections.unmodifiableList(updated);
                persistPairedRadios();
            }
        }
        scheduleConnectionStatePublish();
    }

    private void markActiveFirmwareStatus(FirmwareStatus status) {
        RadioTransport transport = activeTransport.get();
        if (transport == null) {
            return;
        }
        firmwareStatusByDevice.put(transport.getDeviceId(), status);
        scheduleConnectionStatePublish();
    }

    private void updateNvsStatus(Protocol.FirmwareVersion version) {
        NvsStatus status = nvsStatusFromVersion(version);
        markActiveNvsStatus(status);
        if (status == NvsStatus.MISSING) {
            callbacks.nvsConfigMissing();
        }
    }

    static NvsStatus nvsStatusFromVersion(Protocol.FirmwareVersion version) {
        if (version == null || !version.isHasNvsStatus()) {
            return NvsStatus.UNKNOWN;
        }
        return version.isNvsMissing() ? NvsStatus.MISSING : NvsStatus.OK;
    }

    private void markActiveNvsStatus(NvsStatus status) {
        RadioTransport transport = activeTransport.get();
        if (transport == null) {
            return;
        }
        nvsStatusByDevice.put(transport.getDeviceId(), status);
        scheduleConnectionStatePublish();
    }

    public void updateTxLimitsForBand() {
        if (RadioModuleType.VHF.equals(getRadioType())) {
            setMinTxFreq(min2mTxFreq);
            setMaxTxFreq(max2mTxFreq);
        } else if (RadioModuleType.UHF.equals(getRadioType())) {
            setMinTxFreq(min70cmTxFreq);
            setMaxTxFreq(max70cmTxFreq);
        }
        Log.d(TAG, "Radio type set to: " + getRadioType());
        Log.d(TAG, "Min radio freq: " + getMinRadioFreq());
        Log.d(TAG, "Max radio freq: " + getMaxRadioFreq());
        Log.d(TAG, "Min tx freq: " + minTxFreq);
        Log.d(TAG, "Max tx freq: " + maxTxFreq);
        float txFrequency = radioModule.getTxFrequency() > 0 ? radioModule.getTxFrequency() : parseActiveFrequencyOrZero();
        updateTxAllowed(txFrequency);
        Log.d(TAG, String.format("Tx allowed: %b (%s)", isTxAllowed(), txFrequency));
    }

    private float parseActiveFrequencyOrZero() {
        if (activeFrequencyStr == null) {
            return 0.0f;
        }
        try {
            return Float.parseFloat(activeFrequencyStr);
        } catch (NumberFormatException e) {
            return 0.0f;
        }
    }

    private Long activeFrequencyHz() {
        try {
            return Math.round(Double.parseDouble(activeFrequencyStr) * 1_000_000d);
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private Long activeTxFrequencyHz() {
        return AprsRfFrequencyPolicy.toHz(radioModule.getDesiredTxFrequency());
    }

    public boolean isHasHighLowPowerSwitch() {
        return radioModule.hasHighLowPowerSwitch();
    }

    public boolean isHasPhysPttButton() {
        return radioModule.hasPhysPttButton();
    }

    public boolean supportsFreeDv2400b() {
        return radioModule.supportsFreeDv2400b();
    }

    public synchronized boolean isFreeDv2400bEnabled() {
        return freeDv2400bEnabled;
    }

    public synchronized void setFreeDv2400bEnabled(boolean enabled) {
        enabled = enabled && supportsFreeDv2400b();
        if (enabled && codec2 == null) codec2 = new Codec2();
        freeDv2400bEnabled = enabled;
        codec2TxSamples = 0;
        codec2HasPendingInput = false;
        radioModule.setFreeDv2400b(enabled);
    }

    public float getMinRadioFreq() {
        return radioModule.getMinRadioFreq();
    }

    public float getMaxRadioFreq() {
        return radioModule.getMaxRadioFreq();
    }

    public void setScanning(boolean scanning, boolean goToRxMode) {
        if (!scanning && mode != RadioMode.SCAN) {
            return;
        }
        if (!scanning) {
            cancelPendingScanAdvance();
            if (scanBaseSquelch >= 0 && scanBaseSquelch != radioModule.getDesiredSquelch()) {
                radioModule.beginUpdate();
                try {
                    radioModule.setSquelch((byte) scanBaseSquelch);
                    if (activeMemoryId > -1) {
                        tuneToMemory(activeMemoryId);
                    } else {
                        tuneToFreq(activeFrequencyStr);
                    }
                } finally {
                    radioModule.endUpdate();
                }
            }
            scanBaseSquelch = -1;
            if (goToRxMode) {
                setMode(RadioMode.RX);
            }
        } else { // Start scanning
            scanBaseSquelch = radioModule.getDesiredSquelch();
            setMode(RadioMode.SCAN);
            nextScan();
        }
    }

    public void setScanning(boolean scanning) {
        setScanning(scanning, true);
    }

    public void nextScan() {
        cancelPendingScanAdvance();
        // Only proceed if actually in SCAN mode.
        if (getMode() != RadioMode.SCAN) {
            return;
        }
        // Make sure channelMemoriesLiveData is set and has items.
        if (channelMemoriesLiveData == null) {
            Log.d(TAG, "Error: attempted nextScan() but channelMemories was never set.");
            return;
        }
        List<ChannelMemory> channelMemories = channelMemoriesLiveData.getValue();
        if (channelMemories == null || channelMemories.isEmpty()) {
            return;
        }
        int currentIndex = indexOfActiveMemory(channelMemories);
        // If we’re in simplex (activeMemoryId == -1), treat it as if
        // the "current index" is -1 so the next index starts at 0.
        int nextIndex = (currentIndex + 1) % channelMemories.size();
        int firstTriedIndex = nextIndex;  // So we know when we've looped around.
        do {
            ChannelMemory candidate = channelMemories.get(nextIndex);
            // If not marked as skipped, and it's in the active band, we tune to it and return.
            if (scanToMemoryIfEligible(candidate)) {
                return;
            }
            // Otherwise, move on to the next memory in the list.
            nextIndex = (nextIndex + 1) % channelMemories.size();
            // Repeat until we loop back to the first tried index.
        } while (nextIndex != firstTriedIndex);
        // If we reach here, all memories are marked skipDuringScan.
        Log.d(TAG, "Warning: All memories are skipDuringScan, no next memory found to scan to.");
    }

    private int indexOfActiveMemory(List<ChannelMemory> channelMemories) {
        for (int i = 0; i < channelMemories.size(); i++) {
            if (channelMemories.get(i).memoryId == activeMemoryId) {
                return i;
            }
        }
        return -1;
    }

    private boolean scanToMemoryIfEligible(ChannelMemory candidate) {
        float frequency;
        try {
            frequency = Float.parseFloat(candidate.frequency);
        } catch (NumberFormatException e) {
            Log.d(TAG, "Memory with id " + candidate.memoryId + " had invalid frequency.");
            return false;
        }
        if (candidate.skipDuringScan || frequency < getMinRadioFreq() || frequency > getMaxRadioFreq()) {
            return false;
        }
        int desiredSquelch = scanBaseSquelch >= 0 ? scanBaseSquelch : radioModule.getDesiredSquelch();
        radioModule.beginUpdate();
        try {
            radioModule.setSquelch((byte) (desiredSquelch > 0 ? desiredSquelch : DEFAULT_SCAN_SQUELCH));
            tuneToMemory(candidate);
        } finally {
            radioModule.endUpdate();
        }
        callbacks.scannedToMemory(candidate.memoryId);
        return true;
    }

    private short[] applyMicGain(short[] audioBuffer, int samples) {
        if (micGainBoost == MicGainBoost.NONE) {
            return audioBuffer; // No gain, just return original
        }
        float gain = micGainBoost.getGain();
        for (int i = 0; i < samples; i++) {
            int sample = Math.round(audioBuffer[i] * gain);
            if (sample > Short.MAX_VALUE) {
                sample = Short.MAX_VALUE;
            } else if (sample < Short.MIN_VALUE) {
                sample = Short.MIN_VALUE;
            }
            audioBuffer[i] = (short) sample;
        }
        return audioBuffer;
    }

    public void sendAudioToESP32(short[] samples, boolean dataMode) {
        Protocol.Sender sender;
        byte[] pendingFrame = null;
        byte[] currentFrame = null;
        synchronized (this) {
            sender = hostToEsp32;
            if (sender == null) {
                pendingTxAudioBytes = 0;
                return; // If connection is lost, just drop the audio frame.
            }
            if (freeDv2400bEnabled && !dataMode) {
                pendingTxAudioBytes = 0;
                sendFreeDvAudio(sender, samples);
                return;
            }
            if (!dataMode) {
                applyMicGain(samples, AUDIO_FRAME_SAMPLES);
            }
            RadioTransport transport = activeTransport.get();
            boolean batch = !dataMode && transport instanceof BleKissRadioTransport
                    && ((BleKissRadioTransport) transport).supportsBatchedTxAudio();
            if (!batch && pendingTxAudioBytes != 0) {
                pendingFrame = Arrays.copyOf(txAudioFrame, pendingTxAudioBytes);
                pendingTxAudioBytes = 0;
            }
            int encodedLength = txAudioEncoder.encodeBlock(samples, 0, AUDIO_FRAME_SAMPLES,
                    txAudioFrame, pendingTxAudioBytes);
            if (batch && pendingTxAudioBytes == 0) {
                pendingTxAudioBytes = encodedLength;
            } else {
                currentFrame = Arrays.copyOf(txAudioFrame, pendingTxAudioBytes + encodedLength);
                pendingTxAudioBytes = 0;
            }
        }
        // Incoming window updates also use the service lock. Never hold it while TX waits for credit.
        if (pendingFrame != null) {
            sender.txAudio(pendingFrame, pendingFrame.length);
        }
        if (currentFrame != null) {
            sender.txAudio(currentFrame, currentFrame.length);
        }
    }

    private synchronized void discardPendingTxAudio() {
        pendingTxAudioBytes = 0;
    }

    private synchronized void sendFreeDvAudio(Protocol.Sender sender, short[] samples) {
        if (codec2 == null) return;
        applyMicGain(samples, samples.length);
        // The app captures at 16 kHz; Codec2 1300 consumes 320 samples at 8 kHz.
        for (short sample : samples) {
            if (!codec2HasPendingInput) {
                codec2PendingInput = sample;
                codec2HasPendingInput = true;
                continue;
            }
            codec2TxPcm[codec2TxSamples++] = (short) ((codec2PendingInput + sample) / 2);
            codec2HasPendingInput = false;
            if (codec2TxSamples == Codec2.PCM_SAMPLES) {
                codec2.encode(codec2TxPcm, codec2Frame);
                sender.txDigital(codec2Frame);
                codec2TxSamples = 0;
            }
        }
    }

    public boolean isRadioConnected() {
        return isConnectionReady() && mode != RadioMode.STARTUP
                && mode != RadioMode.BAD_FIRMWARE;
    }

    public boolean canFlashFirmware() {
        RadioTransport transport = activeTransport.get();
        return transport != null
            && transport.isReady()
            && transport.supportsFirmwareFlashing();
    }

    public FirmwareStatus getFirmwareStatus() {
        RadioTransport transport = activeTransport.get();
        return transport == null
                ? FirmwareStatus.UNKNOWN
                : firmwareStatus(transport.getDeviceId());
    }

    public NvsStatus getNvsStatus() {
        RadioTransport transport = activeTransport.get();
        if (transport == null) {
            return NvsStatus.UNKNOWN;
        }
        return nvsStatusByDevice.getOrDefault(transport.getDeviceId(), NvsStatus.UNKNOWN);
    }

    public boolean shouldFlashNvsConfig() {
        return getFirmwareStatus() != FirmwareStatus.OK || getNvsStatus() != NvsStatus.OK;
    }

    public UsbSerialPort getSerialPort() {
        RadioTransport transport = activeTransport.get();
        if (transport instanceof UsbSerialRadioTransport) {
            return ((UsbSerialRadioTransport) transport).getSerialPort();
        }
        return null;
    }

    /**
     * Handles the parsed command received from the ESP32.
     * It processes various commands such as S-meter reports, PTT control,
     * debug messages, HELLO command, RX audio, version information, and window updates.
     *
     * @param cmd   The command received from the ESP32.
     * @param param The parameters associated with the command.
     * @param len   The length of the parameters.
     */
    @SuppressWarnings({"java:S6541"})
    private void handleParsedCommand(final RcvCommand cmd, final ByteBuffer param, final int offset, final int len) {
        switch (cmd) {
            case COMMAND_DEBUG_INFO:
                Log.i(FIRMWARE_TAG, firmwareString(param, offset, len));
                break;

            case COMMAND_DEBUG_DEBUG:
                Log.d(FIRMWARE_TAG, firmwareString(param, offset, len));
                break;

            case COMMAND_DEBUG_ERROR:
                Log.e(FIRMWARE_TAG, firmwareString(param, offset, len));
                break;

            case COMMAND_DEBUG_WARN:
                Log.w(FIRMWARE_TAG, firmwareString(param, offset, len));
                break;

            case COMMAND_DEBUG_TRACE:
                Log.v(FIRMWARE_TAG, firmwareString(param, offset, len));
                break;

            case COMMAND_HELLO:
                handleHelloReceived(Protocol.Hello.from(param, offset, len));
                break;

            case COMMAND_SECURITY:
                handleSecurityReply(RadioSecurity.Reply.parse(param, offset, len));
                break;

            case COMMAND_OTA:
                firmwareOta().onReply(param, offset, len);
                break;

            case COMMAND_RX_AUDIO:
                handleRxAudio(param, offset, len);
                break;

            case COMMAND_RX_DIGITAL:
                handleRxDigital(param, offset, len);
                break;

            case COMMAND_WINDOW_UPDATE:
                WindowUpdate.from(param, offset, len).ifPresent(windowAck ->
                    hostToEsp32.enlargeFlowControlWindow(windowAck.getSize()));
                break;

            case COMMAND_DEVICE_STATE:
                Protocol.DeviceState.from(param, offset, len).ifPresent(this::handleDeviceState);
                break;

            default:
                break;
        }
    }

    private String firmwareString(ByteBuffer param, int offset, int len) {
        if (param == null || !param.hasArray() || offset < 0 || len <= 0 || param.limit() < offset + len) {
            return "";
        }
        return new String(param.array(), offset, len, StandardCharsets.UTF_8);
    }

    private void handleEsp32Ax25Packet(final ByteBuffer param, final int offset, final int len) {
        if (param == null || !param.hasArray() || len < 1 || offset < 0 || param.limit() < offset + len) {
            return;
        }
        handleAx25Packet(param.array(), offset, len);
    }

    void handleInitialDeviceState(Protocol.DeviceState state) {
        radioModule.seedFromDeviceState(state);
        freeDv2400bEnabled = radioModule.isFreeDv2400bEnabled();
        if (state.hasRadioConfig()) {
            activeFrequencyStr = formatFreq(state.getFreqRx());
            activeMemoryId = state.getMemoryId();
        }
        handleDeviceState(state);
        updateNotificationFromCurrentState();
        callbacks.initialDeviceStateReceived();
    }

    void markRadioTransportReady() {
        radioModule.markTransportReady();
    }

    private void handleDeviceState(Protocol.DeviceState state) {
        radioModule.updateDeviceState(state);
        syncFreeDvModeFromDevice();
        syncActiveRadioConfig(state);
        final boolean deviceTxActive = radioModule.isDeviceTxActive();
        final boolean squelched = radioModule.isSquelched();
        callbacks.moduleStateChanged(deviceTxActive, squelched);
        updateAudioFocusForSquelch(squelched);
        if (radioModule.isAppliedStateInSync() && radioModule.getTxFrequency() > 0) {
            updateTxAllowed(radioModule.getTxFrequency());
        }
        if (deviceTxActive || getMode() == RadioMode.RX || getMode() == RadioMode.SCAN) {
            callbacks.sMeterUpdate(radioModule.getSMeterBarValue());
        }
        checkScanDueToSquelch();
        boolean button1Changed = radioModule.didPhysPttChange();
        boolean button2Changed = radioModule.didPhysPtt2Change();
        if (button1Changed || button2Changed) {
            handlePhysicalButtons(button1Changed && radioModule.isPhysPttDown(),
                button2Changed && radioModule.isPhysPtt2Down());
        }
    }

    private void syncFreeDvModeFromDevice() {
        boolean enabled = radioModule.isFreeDv2400bEnabled();
        if (enabled && codec2 == null) codec2 = new Codec2();
        if (freeDv2400bEnabled == enabled) return;

        freeDv2400bEnabled = enabled;
        codec2TxSamples = 0;
        codec2HasPendingInput = false;
        callbacks.freeDvModeChanged(enabled);
    }

    private void syncActiveRadioConfig(Protocol.DeviceState state) {
        if (!state.hasRadioConfig() || state.getLastError() != 0) {
            return;
        }
        if (!radioModule.isAppliedStateInSync()) {
            return;
        }
        String nextFrequency = formatFreq(state.getFreqRx());
        int nextMemoryId = state.getMemoryId();
        if (nextMemoryId == activeMemoryId && nextFrequency.equals(activeFrequencyStr)) {
            return;
        }
        activeFrequencyStr = nextFrequency;
        activeMemoryId = nextMemoryId;
        updateNotificationFromCurrentState();
        callbacks.radioConfigChanged();
    }

    /**
     * Handles incoming audio data from the ESP32, decoding it and playing it through the AudioTrack.
     * If in RX or SCAN mode, it processes the audio samples and manages the AFSK demodulator.
     * In SCAN mode, firmware squelch state determines whether scanning should advance.
     *
     * @param param The byte array containing the audio data.
     * @param len   The length of the audio data in bytes.
     */
    private void handleRxAudio(final ByteBuffer param, final int offset, final int len) {
        if (param == null || !param.hasArray() || offset < 0 || len <= 0 || param.limit() < offset + len) {
            return;
        }
        int decoded = ImaAdpcm.decodeBlock(param.array(), offset, len, pcm16, 0, AUDIO_FRAME_SAMPLES);

        if ((getMode() == RadioMode.RX || getMode() == RadioMode.SCAN) && audioTrack != null) {
            audioTrack.write(pcm16, 0, decoded, AudioTrack.WRITE_NON_BLOCKING);
            ensureAudioPlaying();
        }
    }

    private synchronized void handleRxDigital(final ByteBuffer param, final int offset, final int len) {
        if (!freeDv2400bEnabled || codec2 == null || param == null || !param.hasArray()
            || len != Codec2.FRAME_BYTES || offset < 0 || param.limit() < offset + len) return;
        System.arraycopy(param.array(), offset, codec2Frame, 0, Codec2.FRAME_BYTES);
        decodeAndPlayFreeDvFrame(codec2Frame);
    }

    private void decodeAndPlayFreeDvFrame(byte[] frame) {
        if (codec2 == null || frame == null || frame.length < Codec2.FRAME_BYTES) return;
        codec2.decode(frame, codec2RxPcm);
        for (int i = 0; i < Codec2.PCM_SAMPLES; i++) {
            codec2PlaybackPcm[i * 2] = codec2RxPcm[i];
            codec2PlaybackPcm[i * 2 + 1] = codec2RxPcm[i];
        }
        if ((getMode() == RadioMode.RX || getMode() == RadioMode.SCAN) && audioTrack != null) {
            audioTrack.write(codec2PlaybackPcm, 0, codec2PlaybackPcm.length, AudioTrack.WRITE_NON_BLOCKING);
            requestAudioFocus();
            ensureAudioPlaying();
        }
    }

    private void updateAudioFocusForSquelch(boolean squelched) {
        if (!squelched && (getMode() == RadioMode.RX || getMode() == RadioMode.SCAN)) {
            requestAudioFocus();
        } else {
            abandonAudioFocus();
        }
    }

    private void requestAudioFocus() {
        if (hasAudioFocus || audioFocusRequest == null) {
            return;
        }
        AudioManager audioManager = (AudioManager) getSystemService(Context.AUDIO_SERVICE);
        hasAudioFocus = audioManager.requestAudioFocus(audioFocusRequest)
            == AudioManager.AUDIOFOCUS_REQUEST_GRANTED;
    }

    private void abandonAudioFocus() {
        if (!hasAudioFocus || audioFocusRequest == null) {
            return;
        }
        AudioManager audioManager = (AudioManager) getSystemService(Context.AUDIO_SERVICE);
        audioManager.abandonAudioFocusRequest(audioFocusRequest);
        hasAudioFocus = false;
    }

    /**
     * Ensures that the AudioTrack is playing and gradually adjusts its volume.
     * The volume is increased smoothly based on a factor of alpha.
     * This method is intended to apply smooth volume adjustments to the AudioTrack.
     * <p>
     * The method first checks if the AudioTrack is playing. If it is not playing, the method starts the playback.
     * Then, the volume is adjusted by applying a smoothing factor using a simple exponential-like formula.
     * </p>
     *
     * @see AudioTrack
     * @see AudioTrack#setVolume(float)
     */
    private void ensureAudioPlaying() {
        if (audioTrack.getPlayState() != AudioTrack.PLAYSTATE_PLAYING) {
            audioTrackVolume = 0;
            audioTrack.setVolume(0.0f);
            audioTrack.play();
        }
        float alpha = 0.02f;
        audioTrackVolume = alpha + (1.0f - alpha) * audioTrackVolume;
        if (audioTrackVolume > 0.7f) {
            audioTrack.setVolume(audioTrackVolume);
        }
        else {
            audioTrack.setVolume(0.0f);
        }
    }

    private void handleAx25Packet(byte[] packet, int offset, int len) {
        try {
            byte[] rawAx25 = java.util.Arrays.copyOfRange(packet, offset, offset + len);
            APRSPacket aprsPacket = Parser.parseAX25(packet, offset, len);

            APRSPacket queuedPacket = aprsPacket.copy();
            byte[] queuedFrame = rawAx25.clone();
            Long frequencyHz = activeFrequencyHz();
            executeAprs(() -> aprsController.handle(queuedPacket, AprsSource.RX_RF,
                frequencyHz, queuedFrame));
        } catch (Exception e) {
            Log.d(TAG, "Unable to parse an APRS packet, skipping.");
        }
    }

    /**
     * Sends a position beacon via APRS.
     * Beaconing is blocked while scanning, including dedicated-frequency beacons.
     * If Google Play Services are not available, it will call unknownLocation() on the callbacks.
     */
    @RequiresPermission(allOf = {Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION})
    public void sendPositionBeacon() {
        // Beaconing while scanning is intentionally skipped.
        // The firmware can temporarily override frequency for AX.25 TX, but scan
        // updates may change desired radio state while the override is waiting for
        // channel access. Keep scan/beacon interaction simple for now.
        if (getMode() == RadioMode.SCAN) {
            Log.d(TAG, "Skipping position beacon: scanning is active.");
            return;
        }
        if (!isRadioConnected()) {
            Log.d(TAG, "Skipping position beacon: radio disconnected.");
            return;
        }

        if (!AprsRfFrequencyPolicy.allowsMode(getMode())) {
            Log.d(TAG, "Skipping position beacon: mode does not allow this beacon frequency.");
            return;
        }
        if (!canTransmitPositionBeacon()) {
            Log.d(TAG, "Skipping position beacon: beacon frequency is not permitted for TX.");
            return;
        }

        if (GoogleApiAvailability.getInstance().isGooglePlayServicesAvailable(getBaseContext()) != ConnectionResult.SUCCESS) {
            Log.d(TAG, "Can't get GPS position: missing Google Play Services.");
            callbacks.unknownLocation();
            return;
        }
        FusedLocationProviderClient locationClient = LocationServices.getFusedLocationProviderClient(this);
        CancellationToken token = new CancellationTokenSource().getToken();
        locationClient.getCurrentLocation(Priority.PRIORITY_HIGH_ACCURACY, token)
            .addOnSuccessListener(location -> {
                if (location != null) {
                    updateAprsIsFilterLocation(location.getLatitude(), location.getLongitude());
                    performPositionBeacon(location.getLatitude(), location.getLongitude());
                } else {
                    callbacks.unknownLocation();
                }
            }).addOnFailureListener(e -> callbacks.unknownLocation());
    }

    private void performPositionBeacon(final double latitude, final double longitude) {
        if (!canTransmitPositionBeacon()) {
            Log.d(TAG, "Skipping position beacon: beacon frequency is not permitted for TX.");
            return;
        }
        String beaconFrequencySetting = selectedAprsBeaconFrequency();
        if (CURRENT_FREQUENCY.equals(beaconFrequencySetting)) {
            callbacks.startingAprsBeacon(activeFrequencyStr);
            sendPositionBeaconOnActiveChannel(latitude, longitude, activeFrequencyStr);
            return;
        }

        final float beaconFrequency;
        try {
            beaconFrequency = Float.parseFloat(beaconFrequencySetting.trim());
        } catch (NumberFormatException e) {
            Log.w(TAG, "Skipping position beacon: invalid beacon frequency " + beaconFrequencySetting, e);
            return;
        }
        callbacks.startingAprsBeacon(beaconFrequencySetting);
        sendPositionBeaconOnSideChannel(latitude, longitude, beaconFrequency, beaconFrequencySetting);
    }

    private void sendPositionBeaconOnActiveChannel(final double latitude, final double longitude,
                                                   final String beaconFrequency) {
        sendPositionBeacon(latitude, longitude, null, beaconFrequency);
    }

    private void sendPositionBeaconOnSideChannel(final double latitude, final double longitude,
                                                 final float txFrequency, final String beaconFrequency) {
        sendPositionBeacon(latitude, longitude, txFrequency, beaconFrequency);
    }

    /**
     * Sends a position beacon via APRS.
     * Beaconing is blocked while scanning, including dedicated-frequency beacons.
     *
     * @param latitude  The latitude to beacon.
     * @param longitude The longitude to beacon.
     * @param txFrequency Frequency for a temporary TX override, or null for the active channel.
     * @param beaconFrequency Display frequency for this beacon.
     */
    private void sendPositionBeacon(final double latitude, final double longitude, final Float txFrequency,
                                    final String beaconFrequency) {
        if (!AprsRfFrequencyPolicy.allowsMode(getMode())) {
            Log.d(TAG, "Skipping position beacon because mode does not allow this beacon frequency");
            return;
        }
        final boolean isApprox = aprsPositionAccuracy == APRS_POSITION_APPROX;
        final double beaconLatitude = isApprox ? Math.round(latitude * 100.0) / 100.0 : latitude;
        final double beaconLongitude = isApprox ? Math.round(longitude * 100.0) / 100.0 : longitude;
        final BeaconData beacon = BeaconData.builder()
            .latitude(beaconLatitude).longitude(beaconLongitude)
            .symbolTable('/').symbolCode(aprsPositionIcon.getCode())
            .messagingCapable(true).compressed(true).build();
        executeAprs(() -> {
            boolean accepted = false;
            try {
                aprsBeaconTxOverrideMhz = txFrequency;
                accepted = aprsController.submitPositionBeacon(beacon);
                if (!accepted) Log.d(TAG, "Position beacon was not accepted");
            } catch (RuntimeException e) {
                // A persistence failure after RF submission must not trigger an automatic resend.
                Log.w(TAG, "Unable to submit or record APRS position beacon", e);
            } finally {
                aprsBeaconTxOverrideMhz = null;
            }
            final boolean sent = accepted;
            handler.post(() -> {
                if (sent) callbacks.sentAprsBeacon(beaconLatitude, beaconLongitude, beaconFrequency, false);
            });
        });
    }

    /**
     * Sends a chat message to the specified recipient.
     *
     * @param to   The callsign of the recipient, or null for BLN1CQ.
     * @param text The message text to send.
     */
    public void sendChatMessage(String to, String text) {
        // Sanitize message text
        final String outText = text.replace('|', ' ').replace('~', ' ').replace('{', ' ');
        final String targetCallsign = (to == null || to.trim().isEmpty()) ? "BLN1CQ" : to;
        if (callsign.trim().isEmpty()) {
            Log.d(TAG, "Error: Tried to send message with no sender callsign.");
            return;
        }
        final Long frequencyHz = activeTxFrequencyHz();
        executeAprs(() -> {
            try {
                if (!aprsController.postMessage(targetCallsign, outText, frequencyHz)) {
                    Log.d(TAG, "Outgoing APRS message was not accepted");
                    handler.post(() -> callbacks.chatError(getString(R.string.aprs_message_not_accepted)));
                }
            } catch (RuntimeException e) {
                // Do not resend after a persistence failure: the frame may already be submitted.
                Log.e(TAG, "Unable to submit or record outgoing APRS message", e);
                handler.post(() -> callbacks.chatError(e.getMessage()));
            }
        });
    }

    /** Stops retries for an outgoing message. */
    public void stopChatMessageRetries(long eventId) {
        executeAprs(() -> aprsController.failPendingMessage(eventId));
    }

    // Radio transport and TX safety belong to the service, not its APRS callback adapter.
    @SuppressWarnings("java:S3398")
    private boolean txAX25PacketOnFrequency(Packet ax25Packet, float txFrequency) {
        if (!canTransmitOnFrequency(txFrequency)) {
            Log.e(TAG, "Tried to send an AX.25 packet on a disallowed frequency, did not send.");
            return false;
        }
        if (!AprsRfFrequencyPolicy.allowsMode(getMode())) {
            Log.e(TAG, "Tried to send an AX.25 packet in an unsupported mode, did not send.");
            return false;
        }
        Protocol.Sender sender = hostToEsp32;
        if (sender == null) {
            Log.e(TAG, "Tried to send AX.25 packet with no ESP32 connection.");
            return false;
        }
        sender.txAx25OnFrequency(txFrequency, radioModule.getDesiredBandwidth(), radioModule.getDesiredTxTone(),
            ax25Packet.bytesWithoutCRC());
        Log.i(TAG, "Send AX25 packet on " + txFrequency + " MHz: " + ax25Packet);
        return true;
    }

    public int getAudioTrackSessionId() {
        return Optional.ofNullable(audioTrack).map(AudioTrack::getAudioSessionId).orElse(-1);
    }

    /**
     * Sets whether radio module should poll RSSI. We need to be able to turn this off
     * because in v1.x versions of the PCB there's cross-talk between the Serial2 trace and
     * the audio trace, which breaks APRS decoding (and any other digital mode we might add).
     * See <a href="https://github.com/VanceVagell/kv4p-ht/issues/310">...</a> for context.
     * <p>
     * This will send the new state to the ESP32 if it is connected.
     *
     * @param on true to enable RSSI, false to disable it.
     */
    public void setRssi(boolean on) {
        radioModule.setRssi(on);
    }

    public boolean isRssiOn() {
        return radioModule.isRssiEnabled();
    }

}
