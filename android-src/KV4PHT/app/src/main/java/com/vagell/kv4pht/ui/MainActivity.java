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

package com.vagell.kv4pht.ui;

import android.Manifest;
import android.annotation.SuppressLint;
import android.app.Activity;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.ServiceConnection;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.graphics.Rect;
import android.hardware.usb.UsbManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.Vibrator;
import android.text.TextUtils;
import android.util.Log;
import android.view.ContextThemeWrapper;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.view.inputmethod.InputMethodManager;
import android.widget.AdapterView;
import android.widget.ArrayAdapter;
import android.widget.EditText;
import android.widget.ImageButton;
import android.widget.ImageView;
import android.widget.Spinner;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.appcompat.app.AppCompatActivity;
import androidx.appcompat.view.menu.MenuBuilder;
import androidx.appcompat.widget.AppCompatButton;
import androidx.appcompat.widget.PopupMenu;
import androidx.core.app.NotificationCompat;
import androidx.core.content.ContextCompat;
import androidx.databinding.DataBindingUtil;
import androidx.lifecycle.ViewModelProvider;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import com.google.android.material.bottomnavigation.BottomNavigationView;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.google.android.material.snackbar.BaseTransientBottomBar;
import com.google.android.material.snackbar.Snackbar;
import com.vagell.kv4pht.BR;
import com.vagell.kv4pht.R;
import com.vagell.kv4pht.data.AprsFeedPolicy;
import com.vagell.kv4pht.data.AppSetting;
import com.vagell.kv4pht.data.PhysicalButtonSetting;
import com.vagell.kv4pht.data.ChannelMemory;
import com.vagell.kv4pht.databinding.ActivityMainBinding;
import com.vagell.kv4pht.firmware.HardwareConfigCatalog;
import com.vagell.kv4pht.radio.RadioAudioService;
import com.vagell.kv4pht.radio.RadioModuleController;
import com.vagell.kv4pht.radio.RadioMode;
import com.vagell.kv4pht.radio.Protocol;

import org.json.JSONException;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;
import java.util.stream.Collectors;

import static android.view.View.GONE;
import static android.view.View.VISIBLE;
import static com.google.android.material.snackbar.Snackbar.LENGTH_LONG;
import static com.vagell.kv4pht.radio.RadioAudioService.INTENT_OPEN_CHAT;

public class MainActivity extends AppCompatActivity {
    private static final String DEFAULT_BOOLEAN_FALSE = "false";
    private static final String DEFAULT_BOOLEAN_TRUE = "true";
    private static final String EXTRA_MEMORY_ID = "memoryId";
    private static final String EXTRA_REQUEST_CODE = "requestCode";
    private static final String LOG_TAG = "MainActivity";
    private static final String DISCORD_INVITE_URL = "https://kv4p.com/discord.html";

    private final Handler pttButtonDebounceHandler = new Handler(Looper.getMainLooper());

    // Active screen type (e.g. voice or chat)
    private ScreenType activeScreenType = ScreenType.SCREEN_VOICE;

    // Snackbars
    private Snackbar usbSnackbar = null;
    private Snackbar callsignSnackbar = null;
    private Snackbar versionSnackbar = null;
    private Snackbar nvsSnackbar = null;
    private Snackbar radioModuleNotFoundSnackbar = null;

    // Android permission stuff
    private static final int REQUEST_ALL_PERMISSIONS = 1001;
    @Nullable private Consumer<Boolean> pendingGrantCallback = null;
    @Nullable private List<String> pendingPerms;

    // Radio params and related settings
    private String activeFrequencyStr = "0.0000";
    private String callsign = null;
    private boolean stickyPTT = false;
    private boolean moduleTxActive = false;
    private int currentSMeterValue = 0;

    // Activity callback values
    public static final int REQUEST_ADD_MEMORY = 0;
    public static final int REQUEST_EDIT_MEMORY = 1;
    public static final int REQUEST_SETTINGS = 2;
    public static final int REQUEST_FIRMWARE = 3;
    public static final int REQUEST_FIND_REPEATERS = 4;

    private MainViewModel viewModel;
    private MemoriesAdapter memoriesAdapter;
    private RecyclerView aprsRecyclerView;
    private APRSAdapter aprsAdapter;

    private final ThreadPoolExecutor threadPoolExecutor = new ThreadPoolExecutor(2, 10, 0, TimeUnit.MILLISECONDS, new LinkedBlockingQueue<>());

    private String selectedMemoryGroup = null; // null means unfiltered, no group selected
    private int activeMemoryId = -1; // -1 means we're in simplex mode

    private static final int S_METER_MAX_VALUE = 13;

    // The main service that handles USB with the ESP32, incoming and outgoing audio, data, etc.
    private RadioAudioService radioAudioService = null;
    private Integer pendingFirmwareResult;
    private boolean aprsMessagesObserved;
    private boolean aprsAutoFollow = true;
    private boolean aprsUserScrolling;
    private boolean radioAudioServiceBound = false;
    private final AtomicBoolean bindingInProgress = new AtomicBoolean(false);

    private boolean pendingInitialRadioUiSync = false;
    private boolean initialRadioUiSynced = false;

    // This receiver will listen for a broadcast from the RadioAudioService when it's shutting down
    // (this is so that when the user swipes-away the kv4p HT notification, the app closes).
    private final BroadcastReceiver serviceShutdownReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            if (RadioAudioService.ACTION_SERVICE_STOPPING.equals(intent.getAction())) {
                if (radioAudioServiceBound) {
                    unbindService(connection);
                    radioAudioServiceBound = false;
                }
                finish();
            }
        }
    };

    @SuppressLint("ClickableViewAccessibility")
    // Lifecycle orchestration is clearer when its related UI setup remains together.
    @SuppressWarnings("java:S3776")
    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);

        // Bind data to the UI via the MainViewModel class
        viewModel = new ViewModelProvider(this).get(MainViewModel.class);
        ActivityMainBinding binding = DataBindingUtil.setContentView(this, R.layout.activity_main);
        binding.setLifecycleOwner(this);
        binding.setVariable(BR.viewModel, viewModel);

        // Prepare a RecyclerView for the list of channel memories
        RecyclerView memoriesRecyclerView = findViewById(R.id.memoriesList);
        memoriesRecyclerView.setLayoutManager(new LinearLayoutManager(this));
        memoriesAdapter = new MemoriesAdapter(new MemoriesAdapter.MemoryListener() {
            @Override
            public void onMemoryClick(ChannelMemory memory) {
                // Actually tune to it.
                if (radioAudioService != null && radioAudioService.getMode() == RadioMode.SCAN) {
                    radioAudioService.setScanning(false);
                    setScanningUi(false);
                }
                if (radioAudioService != null) {
                    radioAudioService.tuneToMemory(memory);
                }

                // Highlight the tapped memory, unhighlight all the others.
                viewModel.highlightMemory(memory);
                memoriesAdapter.notifyDataSetChanged();
            }

            @Override
            public void onMemoryDelete(ChannelMemory memory) {
                String freq = memory.frequency;
                viewModel.deleteMemoryAsync(memory, () -> viewModel.loadDataAsync(() -> runOnUiThread(() -> {
                    memoriesAdapter.notifyDataSetChanged();
                    if (radioAudioService != null) {
                        radioAudioService.tuneToFreq(freq); // Stay on the same freq as the now-deleted memory
                    }
                })));
            }

            @Override
            public void onMemoryEdit(ChannelMemory memory) {
                Intent intent = new Intent("com.vagell.kv4pht.EDIT_MEMORY_ACTION");
                intent.putExtra(EXTRA_REQUEST_CODE, REQUEST_EDIT_MEMORY);
                intent.putExtra(EXTRA_MEMORY_ID, memory.memoryId);
                intent.putExtra("isVhfRadio", (radioAudioService != null && radioAudioService.getRadioType() == RadioAudioService.RadioModuleType.VHF));
                startActivityForResult(intent, REQUEST_EDIT_MEMORY);
            }
        });
        memoriesRecyclerView.setAdapter(memoriesAdapter);

        // Observe the channel memories LiveData in MainViewModel (so the RecyclerView can populate with the memories)
        viewModel.getChannelMemories().observe(this, channelMemories -> {
            memoriesAdapter.setMemoriesList(channelMemories);
            memoriesAdapter.notifyDataSetChanged();
            trySyncInitialRadioUi();
        });

        // Prepare a RecyclerView for the list APRS messages we've received in the past
        aprsRecyclerView = findViewById(R.id.aprsRecyclerView);
        LinearLayoutManager aprsLayoutManager = new LinearLayoutManager(this);
        // Anchor the first layout at the latest entry, even if the feed loads while chat is hidden.
        aprsLayoutManager.setStackFromEnd(true);
        aprsRecyclerView.setLayoutManager(aprsLayoutManager);
        aprsAdapter = new APRSAdapter(eventId -> new MaterialAlertDialogBuilder(this)
            .setTitle(R.string.aprs_stop_retrying_title)
            .setMessage(R.string.aprs_stop_retrying_message)
            .setNegativeButton(R.string.aprs_continue_retrying, (dialog, which) -> dialog.dismiss())
            .setPositiveButton(R.string.aprs_stop_retrying, (dialog, which) -> {
                if (radioAudioService != null) radioAudioService.stopChatMessageRetries(eventId);
            })
            .show());
        aprsRecyclerView.setAdapter(aprsAdapter);
        aprsRecyclerView.addOnScrollListener(new RecyclerView.OnScrollListener() {
            @Override
            public void onScrolled(@NonNull RecyclerView recyclerView, int dx, int dy) {
                // Scrolling toward older entries always leaves follow mode, including a fling.
                if (dy < 0 && aprsUserScrolling) aprsAutoFollow = false;
            }

            @Override
            public void onScrollStateChanged(@NonNull RecyclerView recyclerView, int newState) {
                if (newState == RecyclerView.SCROLL_STATE_DRAGGING) {
                    aprsUserScrolling = true;
                    aprsAutoFollow = false;
                } else if (newState == RecyclerView.SCROLL_STATE_IDLE && aprsUserScrolling) {
                    aprsUserScrolling = false;
                    aprsAutoFollow = isAprsFeedAtBottom();
                }
            }
        });
        aprsRecyclerView.getViewTreeObserver().addOnGlobalLayoutListener(() -> {
            if (!aprsAutoFollow || aprsUserScrolling || !aprsRecyclerView.isShown()
                    || aprsRecyclerView.getHeight() == 0 || aprsAdapter.getItemCount() == 0) return;
            // Preserve follow mode across keyboard resize and asynchronous feed/layout updates.
            if (!isAprsFeedAtBottom()) {
                aprsRecyclerView.scrollToPosition(aprsAdapter.getItemCount() - 1);
            }
        });

        // Set up behavior on the bottom nav
        BottomNavigationView bottomNav = findViewById(R.id.bottomNavigationView);
        bottomNav.setOnNavigationItemSelectedListener(menuItem -> {
            int itemId = menuItem.getItemId();
            if (itemId == R.id.voice_mode) {
                showScreen(ScreenType.SCREEN_VOICE);
            } else if (itemId == R.id.text_chat_mode) {
                showScreen(ScreenType.SCREEN_CHAT);
            }
            return true;
        });
        attachListeners();
        IntentFilter filter = new IntentFilter();
        filter.addAction(UsbManager.ACTION_USB_DEVICE_ATTACHED);
        filter.addAction(UsbManager.ACTION_USB_DEVICE_DETACHED);
        ContextCompat.registerReceiver(this, usbReceiver, filter, ContextCompat.RECEIVER_NOT_EXPORTED);
        ContextCompat.registerReceiver(this, serviceShutdownReceiver, new IntentFilter(RadioAudioService.ACTION_SERVICE_STOPPING), ContextCompat.RECEIVER_NOT_EXPORTED);
        viewModel.loadDataAsync(this::applySettings);
    }

    final MainActivity context = this;

    /** Defines callbacks for service binding, passed to bindService(). */
    private ServiceConnection connection = new ServiceConnection() {

        @Override
        public void onServiceConnected(ComponentName className,
                                       IBinder service) {
            radioAudioService = ((RadioAudioService.RadioBinder) service).getService();
            radioAudioServiceBound = true;
            if (pendingFirmwareResult != null) {
                radioAudioService.renegotiateAfterFlashing(pendingFirmwareResult == Activity.RESULT_OK);
                pendingFirmwareResult = null;
            }

            // Give the service other critical things it needs to work properly.
            RadioAudioService.RadioAudioServiceCallbacks callbacks = new RadioAudioService.RadioAudioServiceCallbacks() {
                @Override
                public void radioMissing() {
                    showBand(BandType.BAND_UNKNOWN);
                    sMeterUpdate(0); // No rx when no radio
                    resetActiveRadioUi();
                    if (nvsSnackbar != null) {
                        nvsSnackbar.dismiss();
                        nvsSnackbar = null;
                    }
                    showUSBSnackbar();
                    findViewById(R.id.pttButton).setClickable(false);
                }

                @Override
                public void radioConnected() {
                    hideSnackBar();
                    applySettings();
                    findViewById(R.id.pttButton).setClickable(true);
                }

                @Override
                public void setRadioType(RadioAudioService.RadioModuleType radioType) {
                    if (radioType.equals(RadioAudioService.RadioModuleType.VHF)) {
                        showBand(BandType.BAND_VHF);
                    } else if (radioType.equals(RadioAudioService.RadioModuleType.UHF)) {
                        showBand(BandType.BAND_UHF);
                    } else {
                        showBand(BandType.BAND_UNKNOWN);
                    }
                    runOnUiThread(MainActivity.this::updateMemoryBandFilter);
                }

                @Override
                public void hideSnackBar() {
                    if (usbSnackbar != null) {
                        usbSnackbar.dismiss();
                        usbSnackbar = null;
                    }
                    if (versionSnackbar != null) {
                        versionSnackbar.dismiss();
                        versionSnackbar = null;
                    }
                    if (nvsSnackbar != null) {
                        nvsSnackbar.dismiss();
                        nvsSnackbar = null;
                    }
                    if (radioModuleNotFoundSnackbar != null) {
                        radioModuleNotFoundSnackbar.dismiss();
                        radioModuleNotFoundSnackbar = null;
                    }

                }

                @Override
                public void radioModuleHandshake() {
                    showHandshakeSnackbar();
                }

                @Override
                public void radioModuleNotFound() {
                    showRadioModuleNotFoundSnackbar();
                }

                @Override
                public void audioTrackCreated() {
                    // Audio playback is managed by RadioAudioService; the activity has no UI work to do.
                }

                @Override
                public void startingAprsBeacon(String frequencyStr) {
                    runOnUiThread(() -> showSimpleSnackbar(getString(R.string.beaconing_aprs_on, frequencyStr)));
                }

                @Override
                public void scannedToMemory(int memoryId) {
                    tuneToMemoryUi(memoryId);
                }

                @Override
                public void tunedToFreq(String frequencyStr) {
                    runOnUiThread(() -> tuneToFreqUi(frequencyStr));
                }

                @Override
                public void incorrectFirmware(int firmwareVer) {
                    runOnUiThread(() -> showVersionSnackbar(firmwareVer));
                }

                @Override
                public void initialDeviceStateReceived() {
                    runOnUiThread(() -> {
                        updateVoiceModeCaption();
                        initialRadioUiSynced = false;
                        pendingInitialRadioUiSync = true;
                        trySyncInitialRadioUi();
                    });
                }

                @Override
                public void radioConfigChanged() {
                    runOnUiThread(() -> syncRadioUiFromDeviceState());
                }

                @Override
                public void missingFirmware() {
                    runOnUiThread(() -> showVersionSnackbar(-1));
                }

                @Override
                public void nvsConfigMissing() {
                    runOnUiThread(MainActivity.this::showNvsSnackbar);
                }

                @Override
                public void txStarted() {
                    if (activeMemoryId == -1) {
                        return;
                    }

                    // Display any offset while transmitting.
                    List<ChannelMemory> channelMemories = viewModel.getChannelMemories().getValue();
                    if (channelMemories == null) {
                        return;
                    }
                    for (int i = 0; i < channelMemories.size(); i++) {
                        if (channelMemories.get(i).memoryId == activeMemoryId) {
                            ChannelMemory memory = channelMemories.get(i);
                            if (memory.offset == ChannelMemory.OFFSET_NONE) {
                                return; // No offset, can just leave current frequency visible.
                            }

                            Float freq = Float.parseFloat(memory.frequency);
                            freq = (memory.offset == ChannelMemory.OFFSET_UP) ? (freq + (0f + memory.offsetKhz / 1000f)) : (freq - (0f + memory.offsetKhz / 1000f));
                            showFrequency(radioAudioService.validateFrequency("" + freq));
                            break;
                        }
                    }
                }

                @Override
                public void txEnded() {
                    if (activeMemoryId == -1) {
                        return;
                    }

                    // Stop displaying any offset now that transmit is done.
                    List<ChannelMemory> channelMemories = viewModel.getChannelMemories().getValue();
                    if (channelMemories == null) {
                        return;
                    }
                    for (int i = 0; i < channelMemories.size(); i++) {
                        if (channelMemories.get(i).memoryId == activeMemoryId) {
                            ChannelMemory memory = channelMemories.get(i);
                            Float freq = Float.parseFloat(memory.frequency);
                            showFrequency(radioAudioService.validateFrequency("" + freq));
                            break;
                        }
                    }
                }

                @Override
                public void moduleStateChanged(boolean txActive, boolean squelched) {
                    runOnUiThread(() -> showModuleState(txActive, squelched));
                }

                @Override
                public void freeDvModeChanged(boolean enabled) {
                    runOnUiThread(() -> updateVoiceModeCaption());
                }

                /**
                 * Shows firmware-reported TX and squelch state even when Android did not
                 * initiate PTT, for example while firmware is transmitting an APRS packet.
                 */
                private void showModuleState(boolean txActive, boolean squelched) {
                    moduleTxActive = txActive;
                    TextView moduleStateLabel = findViewById(R.id.moduleStateLabel);
                    if (txActive) {
                        moduleStateLabel.setText(R.string.module_state_tx);
                    } else if (squelched) {
                        moduleStateLabel.setText(R.string.module_state_squelched);
                    } else {
                        moduleStateLabel.setText("");
                    }
                    updateSMeter(currentSMeterValue);
                }

                @Override
                public void chatError(String text) {
                    Snackbar snackbar = Snackbar.make(context, findViewById(R.id.mainTopLevelLayout), text, LENGTH_LONG)
                            .setBackgroundTint(Color.rgb(140, 20, 0))
                            .setTextColor(Color.WHITE)
                            .setAnchorView(findViewById(R.id.textChatInput));

                    // Make the text of the snackbar larger.
                    TextView snackbarTextView = (TextView) snackbar.getView().findViewById(com.google.android.material.R.id.snackbar_text);
                    snackbarTextView.setTextSize(20);

                    snackbar.show();
                }

                @Override
                public void sMeterUpdate(int value) {
                    runOnUiThread(() -> updateSMeter(value));
                }

                @Override
                public void sentAprsBeacon(double latitude, double longitude, String frequencyStr, boolean wasSwitch) {
                    // The service-owned APRS controller records the outgoing beacon.
                }

                @Override
                public void unknownLocation() {
                    showSimpleSnackbar("Can't find your location, no beacon sent");
                }

                @Override
                public void forcedPttStart() { // When user pushes physical PTT.
                    startPttUi(false);
                }

                @Override
                public void forcedPttEnd() { // When user releases physical PTT.
                    endPttUi();
                }

                @Override
                public void beaconNowRequested() {
                    runOnUiThread(() -> singleBeaconButtonClicked(null));
                }

                @Override
                public void showNotification(String notificationChannelId, int notificationTypeId, String title, String message, String tapIntentName) {
                    doShowNotification(notificationChannelId, notificationTypeId, title, message, tapIntentName);
                }
            };
            radioAudioService.setCallbacks(callbacks);
            if (!aprsMessagesObserved) {
                radioAudioService.getAprsFeed().observe(MainActivity.this, aprsFeed -> {
                    boolean autoScroll = aprsAutoFollow && !aprsUserScrolling;
                    LinearLayoutManager layoutManager =
                        (LinearLayoutManager) aprsRecyclerView.getLayoutManager();
                    int anchorPosition = layoutManager.findFirstVisibleItemPosition();
                    String anchorKey = aprsAdapter.getFeedKey(anchorPosition);
                    View anchorView = layoutManager.findViewByPosition(anchorPosition);
                    int anchorOffset = anchorView == null ? 0
                        : layoutManager.getDecoratedTop(anchorView) - aprsRecyclerView.getPaddingTop();
                    aprsAdapter.setAprsFeed(aprsFeed);
                    aprsAdapter.notifyDataSetChanged();
                    if (autoScroll && aprsFeed != null && !aprsFeed.isEmpty()) {
                        aprsRecyclerView.scrollToPosition(aprsFeed.size() - 1);
                    } else {
                        // A full feed refresh can reorder collapsed beacon rows. Preserve the
                        // actual row being read, rather than its old position or the list end.
                        int newAnchorPosition = aprsAdapter.findFeedPosition(anchorKey);
                        if (newAnchorPosition != RecyclerView.NO_POSITION) {
                            layoutManager.scrollToPositionWithOffset(newAnchorPosition, anchorOffset);
                        }
                    }
                });
                aprsMessagesObserved = true;
            }
            applySettings(); // Some settings require radioAudioService to exist to apply.
            radioAudioService.setChannelMemories(viewModel.getChannelMemories());
            runOnUiThread(() -> radioAudioService.start());
        }

        @Override
        public void onServiceDisconnected(ComponentName arg0) {
            radioAudioService = null;
            radioAudioServiceBound = false;
            aprsMessagesObserved = false;
            Log.d(LOG_TAG, "RadioAudioService disconnected from MainActivity.");
            // A future service-recovery policy can be added here if disconnects become recoverable.
        }
    };

    private boolean isAprsFeedAtBottom() {
        int itemCount = aprsAdapter.getItemCount();
        if (itemCount == 0) return true;
        RecyclerView.LayoutManager layoutManager = aprsRecyclerView.getLayoutManager();
        if (!(layoutManager instanceof LinearLayoutManager)) return false;
        int lastVisible = ((LinearLayoutManager) layoutManager).findLastVisibleItemPosition();
        View lastRow = layoutManager.findViewByPosition(itemCount - 1);
        return lastRow != null && isAprsBottomVisible(itemCount, lastVisible, lastRow.getBottom(),
            aprsRecyclerView.getHeight() - aprsRecyclerView.getPaddingBottom());
    }

    static boolean isAprsBottomVisible(int itemCount, int lastVisiblePosition,
                                       int lastRowBottom, int viewportBottom) {
        return itemCount > 0 && lastVisiblePosition == itemCount - 1
            && lastRowBottom <= viewportBottom;
    }

    private void updateVoiceModeCaption() {
        BottomNavigationView bottomNav = findViewById(R.id.bottomNavigationView);
        boolean digital = radioAudioService != null
                && radioAudioService.supportsFreeDv2400b()
                && radioAudioService.isFreeDv2400bEnabled();
        bottomNav.getMenu().findItem(R.id.voice_mode).setTitle(
                digital ? R.string.freedv_2400b_display : R.string.voice_display);
    }

    /**
     * Returns the set of runtime permissions required before starting
     * {@link android.app.Service#startForeground(int, android.app.Notification, int)}
     * with the types used by {@code RadioAudioService}.
     * <p>
     * Specifically:
     * <ul>
     *   <li>{@link Manifest.permission#RECORD_AUDIO} — required for
     *       {@code FOREGROUND_SERVICE_TYPE_MICROPHONE} when capturing audio.</li>
     *   <li>{@link Manifest.permission#ACCESS_FINE_LOCATION} — required for
     *       {@code FOREGROUND_SERVICE_TYPE_LOCATION} when including GPS data
     *       in APRS beaconing.</li>
     *   <li>{@link Manifest.permission#POST_NOTIFICATIONS} (API 33+) — required
     *       to show the persistent foreground notification that accompanies any
     *       foreground service.</li>
     * </ul>
     * These must be granted <b>before</b> calling
     * {@link android.content.Context#startForegroundService(Intent)} to avoid
     * {@link SecurityException} on Android 34+.
     *
     * @return immutable list of required runtime permissions
     */
    private List<String> foregroundServicePermissions() {
        List<String> permissions = new ArrayList<>();
        permissions.add(Manifest.permission.RECORD_AUDIO);
        permissions.add(Manifest.permission.ACCESS_FINE_LOCATION);
        permissions.add(Manifest.permission.POST_NOTIFICATIONS);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            permissions.add(Manifest.permission.BLUETOOTH_SCAN);
            permissions.add(Manifest.permission.BLUETOOTH_CONNECT);
        }
        return permissions;
    }

    private void startAndBindRadioAudioService() {
        if (radioAudioServiceBound && radioAudioService != null) {
            return;
        }
        if (!bindingInProgress.compareAndSet(false, true)) {
            return;
        }
        ensurePermissions(foregroundServicePermissions(), allGranted -> {
            if (Boolean.TRUE.equals(allGranted)) {
                final Intent svc = new Intent(this, RadioAudioService.class)
                    .putExtra(AppSetting.SETTING_CALLSIGN, callsign)
                    .putExtra("activeMemoryId", activeMemoryId)
                    .putExtra("activeFrequencyStr", activeFrequencyStr);
                startForegroundService(svc);
                bindService(svc, connection, Context.BIND_AUTO_CREATE);
                bindingInProgress.set(false);
            } else {
                showSimpleSnackbar("App can't work without required permissions");
            }
        });
    }

    @Override
    protected void onStart() {
        super.onStart();
        startAndBindRadioAudioService();
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        unregisterReceiver(usbReceiver);
        unregisterReceiver(serviceShutdownReceiver);
        try {
            threadPoolExecutor.shutdownNow();
        } catch (Exception e) {
            Log.w(LOG_TAG, "Unable to shut down the background executor", e);
        }

        try {
            if (radioAudioServiceBound) {
                unbindService(connection);
                radioAudioServiceBound = false;
            }
        } catch (Exception e) {
            Log.w(LOG_TAG, "Unable to unbind the radio service", e);
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        startAndBindRadioAudioService();
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);

        // If we arrived here from an APRS text chat notification, open text chat.
        if (intent != null && intent.getAction() != null && intent.getAction().equals(INTENT_OPEN_CHAT)) {
            showScreen(ScreenType.SCREEN_CHAT);
        }
    }

    private enum ScreenType {
        SCREEN_VOICE,
        SCREEN_CHAT
    }

    // Keeping the two screen transitions adjacent makes their shared visibility state explicit.
    @SuppressWarnings("java:S3776")
    private void showScreen(ScreenType screenType) {
        // This Activity intentionally owns the bottom-navigation screen switching.
        // Controls for voice mode
        findViewById(R.id.voiceModeLineHolder).setVisibility(screenType == ScreenType.SCREEN_CHAT ? GONE : VISIBLE);
        findViewById(R.id.pttButton).setVisibility(screenType == ScreenType.SCREEN_CHAT ? GONE : VISIBLE);
        findViewById(R.id.memoriesList).setVisibility(screenType == ScreenType.SCREEN_CHAT ? GONE : VISIBLE);
        findViewById(R.id.voiceModeBottomControls).setVisibility(screenType == ScreenType.SCREEN_CHAT ? GONE : VISIBLE);

        // Controls for text mode
        findViewById(R.id.textModeContainer).setVisibility(screenType == ScreenType.SCREEN_CHAT ? VISIBLE : GONE);

        if (screenType == ScreenType.SCREEN_CHAT) {
            if (radioAudioService != null) {
                // Stop scanning when we enter chat mode, we don't want to tx data on an unexpected
                // frequency. User must set it manually (or select it before coming to chat mode, but
                // can't be scanning).
                radioAudioService.setScanning(false, true);
            }
            setScanningUi(false);

            // If their callsign is not set, display a snackbar asking them to set it before they
            // can transmit.
            if (callsign == null || callsign.isEmpty()) {
                showCallsignSnackbar(getString(R.string.set_your_callsign_to_send_text_chat));
                ImageButton sendButton = findViewById(R.id.sendButton);
                sendButton.setEnabled(false);
                findViewById(R.id.sendButtonOverlay).setVisibility(VISIBLE);
            } else {
                ImageButton sendButton = findViewById(R.id.sendButton);
                sendButton.setEnabled(true);
                if (callsignSnackbar != null) {
                    callsignSnackbar.dismiss();
                }
                findViewById(R.id.sendButtonOverlay).setVisibility(GONE);
            }
        } else if (screenType == ScreenType.SCREEN_VOICE){
            hideKeyboard();
            findViewById(R.id.frequencyContainer).setVisibility(VISIBLE);
            findViewById(R.id.rxAudioCircle).setVisibility(VISIBLE);

            if (callsignSnackbar != null) {
                callsignSnackbar.dismiss();
            }

            if (radioAudioService != null) {
                radioAudioService.setRssi(true);
                findViewById(R.id.sMeter).setVisibility(VISIBLE);
            }
        }

        activeScreenType = screenType;
    }

    private void showCallsignSnackbar(CharSequence snackbarMsg) {
        callsignSnackbar = Snackbar.make(this, findViewById(R.id.mainTopLevelLayout), snackbarMsg, BaseTransientBottomBar.LENGTH_INDEFINITE)
                .setAction(R.string.set_now, view -> {
                    callsignSnackbar.dismiss();
                    startSettingsActivity();
                })
                .setBackgroundTint(getResources().getColor(R.color.primary))
                .setTextColor(getResources().getColor(R.color.medium_gray))
                .setActionTextColor(getResources().getColor(R.color.black))
                .setAnchorView(findViewById(R.id.bottomNavigationView));

        // Make the text of the snackbar larger.
        TextView snackbarActionTextView = (TextView) callsignSnackbar.getView().findViewById(com.google.android.material.R.id.snackbar_action);
        snackbarActionTextView.setTextSize(20);
        TextView snackbarTextView = (TextView) callsignSnackbar.getView().findViewById(com.google.android.material.R.id.snackbar_text);
        snackbarTextView.setTextSize(20);

        callsignSnackbar.show();
    }

    public void sendButtonOverlayClicked(View view) { // NOSONAR S1172: XML onClick signature requires View.
        if (callsign == null || callsign.isEmpty()) {
            showCallsignSnackbar(getString(R.string.set_your_callsign_to_send_text_chat));
            ImageButton sendButton = findViewById(R.id.sendButton);
            sendButton.setEnabled(false);
        }
    }

    public void sendTextClicked(View view) { // NOSONAR S1172: XML onClick signature requires View.
        if (null != radioAudioService && !radioAudioService.isTxAllowed()) {
            showSimpleSnackbar(getString(R.string.can_t_tx_outside_ham_band));
            return;
        }

        String targetCallsign = ((EditText) findViewById(R.id.textChatTo)).getText().toString().trim();
        if (targetCallsign.isEmpty()) {
            targetCallsign = "BLN1CQ";
        } else {
            targetCallsign = targetCallsign.toUpperCase();
        }
        ((EditText) findViewById(R.id.textChatTo)).setText(targetCallsign);

        String outText = ((EditText) findViewById(R.id.textChatInput)).getText().toString();
        if (outText.isEmpty()) {
            return; // Nothing to send.
        }

        if (radioAudioService != null) {
            radioAudioService.sendChatMessage(targetCallsign, outText);
        }

        ((EditText) findViewById(R.id.textChatInput)).setText("");
        hideKeyboard();

    }

    private void applySettings() {
        if (!viewModel.isLoaded()) {
            return;
        }
        threadPoolExecutor.execute(() -> {
            final Map<String, String> settings = viewModel.getAppDb().appSettingDao().getAll().stream()
                .collect(Collectors.toMap(AppSetting::getName, AppSetting::getValue));
            runOnUiThread(() -> {
                applyCallSignSetting(settings);
                applyGroupSetting(settings);
                applyTxFreqLimitsSettings(settings);
                applyMicGainSetting(settings);
                applyAccessibilitySettings(settings);
                applyAprsSettings(settings);
            });
        });
    }

    private void applyCallSignSetting(Map<String, String> settings) {
        this.callsign = settings.getOrDefault(AppSetting.SETTING_CALLSIGN, "");
        boolean empty = callsign.isEmpty();
        findViewById(R.id.sendButton).setEnabled(!empty);
        findViewById(R.id.sendButtonOverlay).setVisibility(empty ? VISIBLE : GONE);
        if (radioAudioService != null) {
            radioAudioService.setCallsign(callsign);
        }
    }

    /**
     * Restores the previously selected memory group filter after settings are loaded.
     */
    private void applyGroupSetting(Map<String, String> settings) {
        String group = settings.get(AppSetting.SETTING_LAST_GROUP);
        if (group != null && !group.isEmpty()) {
            selectMemoryGroup(group);
        }
    }

    private void applyTxFreqLimitsSettings(Map<String, String> settings) {
        if (radioAudioService == null) return;
        String min2m = settings.get(AppSetting.SETTING_MIN_2_M_TX_FREQ);
        String max2m = settings.get(AppSetting.SETTING_MAX_2_M_TX_FREQ);
        String min70 = settings.get(AppSetting.SETTING_MIN_70_CM_TX_FREQ);
        String max70 = settings.get(AppSetting.SETTING_MAX_70_CM_TX_FREQ);
        if (min2m != null) radioAudioService.setMin2mTxFreq(Integer.parseInt(min2m));
        if (max2m != null) radioAudioService.setMax2mTxFreq(Integer.parseInt(max2m));
        if (min70 != null) radioAudioService.setMin70cmTxFreq(Integer.parseInt(min70));
        if (max70 != null) radioAudioService.setMax70cmTxFreq(Integer.parseInt(max70));
        radioAudioService.updateTxLimitsForBand();
    }

    /**
     * Applies the saved microphone gain preference to the bound radio service.
     */
    private void applyMicGainSetting(Map<String, String> settings) {
        if (radioAudioService == null) return;
        String gain = settings.get(AppSetting.SETTING_MIC_GAIN_BOOST);
        if (gain != null) radioAudioService.setMicGainBoost(gain);
    }

    private void applyAccessibilitySettings(Map<String, String> settings) {
        boolean disableAnimations = Boolean.parseBoolean(settings.getOrDefault(
            AppSetting.SETTING_DISABLE_ANIMATIONS, DEFAULT_BOOLEAN_FALSE));
        if (disableAnimations) {
            ImageView rxAudioView = findViewById(R.id.rxAudioCircle);
            ViewGroup.MarginLayoutParams layoutParams = (ViewGroup.MarginLayoutParams) rxAudioView.getLayoutParams();
            layoutParams.width = 0;
            layoutParams.height = 0;
            rxAudioView.setLayoutParams(layoutParams);
        }

        stickyPTT = Boolean.parseBoolean(settings.getOrDefault(
            AppSetting.SETTING_STICKY_PTT, DEFAULT_BOOLEAN_FALSE));
        if (radioAudioService != null) {
            radioAudioService.setPhysicalButtonAssignments(
                settings.getOrDefault(PhysicalButtonSetting.BUTTON_1, PhysicalButtonSetting.PTT),
                settings.getOrDefault(PhysicalButtonSetting.BUTTON_2, PhysicalButtonSetting.PTT));
        }
    }

    private void applyAprsSettings(Map<String, String> settings) {
        boolean retryMessages = Boolean.parseBoolean(settings.getOrDefault(
            AppSetting.SETTING_APRS_RETRY_MESSAGES, DEFAULT_BOOLEAN_TRUE));
        if (aprsAdapter != null) {
            aprsAdapter.setRetryMessagesEnabled(retryMessages);
            aprsAdapter.notifyDataSetChanged();
        }

        RadioAudioService service = radioAudioService;
        if (service == null) {
            return;
        }

        service.setAprsRetryMessagesEnabled(retryMessages);
        applyAprsPositionAccuracy(service, settings.get(AppSetting.SETTING_APRS_POSITION_ACCURACY));
        String vhfBeaconFrequency = settings.get(AppSetting.SETTING_APRS_VHF_BEACON_FREQUENCY);
        if (vhfBeaconFrequency == null) {
            // Fall back to the pre-split setting for databases that have not migrated yet.
            vhfBeaconFrequency = settings.get(AppSetting.SETTING_APRS_BEACON_FREQUENCY);
        }
        applyAprsBeaconFrequencies(service, vhfBeaconFrequency,
            settings.get(AppSetting.SETTING_APRS_UHF_BEACON_FREQUENCY));
        applyAprsBeaconPosition(service, settings.get(AppSetting.SETTING_APRS_BEACON_POSITION));
        applyAprsIcon(service, settings.get(AppSetting.SETTING_APRS_ICON));
        applyDigipeatSetting(service, settings.get(AppSetting.SETTING_DIGIPEAT_PACKETS));
        service.setAprsIsDisplayEnabled(Boolean.parseBoolean(
            settings.getOrDefault(AppSetting.SETTING_APRS_IS_DISPLAY, DEFAULT_BOOLEAN_FALSE)));
        service.setAprsIgateEnabled(Boolean.parseBoolean(
            settings.getOrDefault(AppSetting.SETTING_APRS_IGATE, DEFAULT_BOOLEAN_FALSE)));
        service.setAprsHistoryWindow(AprsFeedPolicy.HISTORY_ALL);
        service.setAprsDestinationFilter(settings.getOrDefault(
            AppSetting.SETTING_APRS_DESTINATION_FILTER, AprsFeedPolicy.DESTINATION_ALL));
    }

    private void applyAprsPositionAccuracy(RadioAudioService service, String accuracy) {
        if (accuracy == null) {
            return;
        }
        int positionAccuracy = accuracy.equals(getString(R.string.exact))
            ? RadioAudioService.APRS_POSITION_EXACT
            : RadioAudioService.APRS_POSITION_APPROX;
        threadPoolExecutor.execute(() -> service.setAprsPositionAccuracy(positionAccuracy));
    }

    private void applyAprsBeaconFrequencies(RadioAudioService service, String vhfBeaconFrequency,
                                            String uhfBeaconFrequency) {
        if (vhfBeaconFrequency != null) {
            threadPoolExecutor.execute(() -> service.setAprsVhfBeaconFrequency(vhfBeaconFrequency));
        }
        if (uhfBeaconFrequency != null) {
            threadPoolExecutor.execute(() -> service.setAprsUhfBeaconFrequency(uhfBeaconFrequency));
        }
    }

    private void applyAprsBeaconPosition(RadioAudioService service, String beacon) {
        if (beacon == null) {
            return;
        }

        boolean enabled = Boolean.parseBoolean(beacon);
        Runnable action = () -> service.setAprsBeaconPosition(enabled);
        if (!enabled) {
            threadPoolExecutor.execute(action);
            return;
        }

        ensurePermissions(List.of(Manifest.permission.ACCESS_FINE_LOCATION), allGranted -> {
            if (Boolean.TRUE.equals(allGranted)) {
                threadPoolExecutor.execute(action);
            }
        });
    }

    private void applyAprsIcon(RadioAudioService service, String aprsIcon) {
        if (aprsIcon != null) {
            service.setAprsPositionIcon(SettingsActivity.getAPRSIconFromSettingChoice(getResources(), aprsIcon));
        }
    }

    private void applyDigipeatSetting(RadioAudioService service, String digipeat) {
        if (digipeat != null) {
            service.setDigipeatPackets(Boolean.parseBoolean(digipeat));
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    // Listener wiring remains co-located so control interactions can be reviewed together.
    @SuppressWarnings("java:S3776")
    private void attachListeners() {
        ImageButton pttButton = findViewById(R.id.pttButton);
        pttButton.setOnTouchListener(this::handlePttTouch);

        pttButton.setOnClickListener(v -> {
                // This click handler is only for TalkBack users who also have stickyPTT enabled.
                // It's so they can use the typical quick double-tap to toggle PTT on and off. So
                // if stickyPTT isn't being used, don't handle a click on the PTT button (they need
                // to hold since it's not sticky).
                if (!stickyPTT) {
                    return;
                }

                if (null != radioAudioService && !radioAudioService.isTxAllowed()) {
                    showSimpleSnackbar(getString(R.string.can_t_tx_outside_ham_band));
                    return;
                }

                if (radioAudioService != null && radioAudioService.getMode() == RadioMode.RX) {
                    ((Vibrator) getSystemService(Context.VIBRATOR_SERVICE)).vibrate(100);
                    if (radioAudioService != null) {
                        radioAudioService.startPtt();
                    }
                    startPttUi(false);
                } else if (radioAudioService != null && radioAudioService.getMode() == RadioMode.TX) {
                    ((Vibrator) getSystemService(Context.VIBRATOR_SERVICE)).vibrate(100);
                    if (radioAudioService != null) {
                        radioAudioService.endPtt();
                    }
                    endPttUi();
                }
        });

        EditText activeFrequencyField = findViewById(R.id.activeFrequency);
        activeFrequencyField.setOnEditorActionListener((v, actionId, event) -> {
            if (radioAudioService != null) {
                radioAudioService.tuneToFreq(activeFrequencyField.getText().toString());
            }

            hideKeyboard();
            activeFrequencyField.clearFocus();
            return true;
        });

        final View rootView = findViewById(android.R.id.content);
        final View frequencyView = findViewById(R.id.frequencyContainer);
        final EditText activeFrequencyEditText = findViewById(R.id.activeFrequency);
        final View rxAudioCircleView = findViewById(R.id.rxAudioCircle);

        // Track if keyboard is likely visible (and/or screen got short for some reason), so we can
        // make room for critical UI components that must be visible.
        rootView.getViewTreeObserver().addOnGlobalLayoutListener(() -> {
                // When in chat, we need enough vertical space for the user to see their text
                // input box, and any prior chat message they may be replying to. Not necessary in
                // voice mode.
                if (activeScreenType != ScreenType.SCREEN_CHAT) {
                    return;
                }

                // If they're editing the frequency, don't change the layout (they need to see it).
                if (activeFrequencyEditText.hasFocus()) {
                    return;
                }

                // Get the height of the visible display area
                Rect r = new Rect();
                rootView.getWindowVisibleDisplayFrame(r);
                int screenHeight = rootView.getRootView().getHeight();
                int visibleHeight = r.height();

                // Check if the keyboard is likely visible
                int heightDiff = screenHeight - visibleHeight;

                if (heightDiff > screenHeight * 0.25) { // If more than 25% of the screen height is reduced
                    // Keyboard is visible, hide the top view
                    frequencyView.setVisibility(GONE);
                    rxAudioCircleView.setVisibility(GONE);
                } else {
                    // Keyboard is hidden, show the top view
                    frequencyView.setVisibility(VISIBLE);
                    rxAudioCircleView.setVisibility(VISIBLE);
                }
        });
    }

    private boolean handlePttTouch(View view, MotionEvent event) {
        if (!view.isClickable()) {
            return true;
        }
        if (event.getAction() == MotionEvent.ACTION_DOWN) {
            handlePttPress();
            return true;
        }
        if (event.getAction() == MotionEvent.ACTION_UP) {
            handlePttRelease();
            return true;
        }
        return false;
    }

    private void handlePttPress() {
        if (radioAudioService != null && !radioAudioService.isTxAllowed()) {
            showSimpleSnackbar(getString(R.string.can_t_tx_outside_ham_band));
            return;
        }
        pttButtonDebounceHandler.removeCallbacksAndMessages(null);
        if (stickyPTT) {
            toggleStickyPtt();
        } else if (radioAudioService == null || !radioAudioService.isVoiceCaptureActive()) {
            startPttFromButton();
        }
    }

    private void toggleStickyPtt() {
        if (radioAudioService == null) {
            return;
        }
        if (radioAudioService.getMode() == RadioMode.RX) {
            startPttFromButton();
        } else if (radioAudioService.getMode() == RadioMode.TX) {
            vibrateForPtt();
            radioAudioService.endPtt();
            endPttUi();
        }
    }

    private void startPttFromButton() {
        vibrateForPtt();
        if (radioAudioService != null) {
            radioAudioService.setScanning(false, false);
            setScanningUi(false);
            radioAudioService.startPtt();
        }
        startPttUi(false);
    }

    private void handlePttRelease() {
        pttButtonDebounceHandler.removeCallbacksAndMessages(null);
        if (!stickyPTT) {
            pttButtonDebounceHandler.postDelayed(() -> {
                if (radioAudioService != null) {
                    radioAudioService.endPtt();
                }
                endPttUi();
            }, 250);
        }
    }

    private void vibrateForPtt() {
        ((Vibrator) getSystemService(Context.VIBRATOR_SERVICE)).vibrate(100);
    }

    // Kept as an Activity helper: it is also useful outside the service callback.
    @SuppressWarnings("java:S3398")
    private void updateSMeter(int value) {
        if (value < 0 || value > S_METER_MAX_VALUE) {
            Log.d(LOG_TAG, "Warning: Unexpected S-Meter value (" + value + ") in updateSMeter().");
            return;
        }
        currentSMeterValue = value;

        final float S_METER_ON_ALPHA = 1.0f;
        final float S_METER_OFF_ALPHA = 0.2f;
        final int primaryColor = ContextCompat.getColor(this, R.color.primary);
        final int overS9Color = ContextCompat.getColor(this, R.color.over_s9);
        final int overloadColor = ContextCompat.getColor(this, R.color.overload);
        final int txColor = ContextCompat.getColor(this, R.color.accent);
        int[] sMeterIds = {
            R.id.sMeter1, R.id.sMeter2, R.id.sMeter3,
            R.id.sMeter4, R.id.sMeter5, R.id.sMeter6,
            R.id.sMeter7, R.id.sMeter8, R.id.sMeter9,
            R.id.sMeter10, R.id.sMeter11, R.id.sMeter12,
            R.id.sMeter13
        };

        for (int i = 0; i < sMeterIds.length; i++) {
            View bar = findViewById(sMeterIds[i]);
            boolean active = value > i;
            int color = primaryColor;
            if (active && moduleTxActive) {
                color = txColor;
            } else if (active && i == 12) {
                color = overloadColor;
            } else if (active && i >= 9) {
                color = overS9Color;
            }
            bar.setBackgroundColor(color);
            bar.setAlpha(active ? S_METER_ON_ALPHA : S_METER_OFF_ALPHA);
        }

        View sMeterView = findViewById(R.id.sMeter);
        sMeterView.setContentDescription("S meter " + value + " of " + S_METER_MAX_VALUE);
    }

    private void hideKeyboard() {
        View focus = getCurrentFocus();
        View tokenView = focus != null ? focus : findViewById(R.id.mainTopLevelLayout);
        InputMethodManager imm = (InputMethodManager) getSystemService(Context.INPUT_METHOD_SERVICE);
        if (null != imm) {
            imm.hideSoftInputFromWindow(tokenView.getWindowToken(), 0);
        }
    }

    /**
     * Updates the UI to represent that we've tuned to the given frequency. Does not actually
     * interact with the radio (use RadioAudioService for that).
     */
    private void tuneToFreqUi(String frequencyStr) {
        activeFrequencyStr = radioAudioService.validateFrequency(frequencyStr);
        activeMemoryId = -1;

        showMemoryName(getString(R.string.simplex));
        showFrequency(activeFrequencyStr);

        // Unhighlight all memory rows, since this is a simplex frequency.
        viewModel.highlightMemory(null);
        memoriesAdapter.notifyDataSetChanged();
    }

    /**
     * Updates the UI to represent that we've tuned to the given memory by ID. Does not actually
     * interact with the radio (use RadioAudioService for that).
     */
    private void tuneToMemoryUi(int memoryId) {
        List<ChannelMemory> channelMemories = viewModel.getChannelMemories().getValue();
        if (channelMemories == null) {
            return;
        }
        for (int i = 0; i < channelMemories.size(); i++) {
            if (channelMemories.get(i).memoryId == memoryId) {
                activeFrequencyStr = radioAudioService != null ? radioAudioService.validateFrequency(channelMemories.get(i).frequency) : channelMemories.get(i).frequency;
                activeMemoryId = memoryId;

                showMemoryName(channelMemories.get(i).name);
                showFrequency(activeFrequencyStr);
                return;
            }
        }
    }

    /**
     * Seeds the UI from firmware's reported DeviceState after connect.
     *
     * Radio settings now live in module NVS, so Android uses the firmware state as the source of truth
     * instead of restoring app settings. This may no-op if radio config or memories are not loaded yet;
     * in that case the sync stays pending and is retried later.
     */
    private void trySyncInitialRadioUi() {
        if (initialRadioUiSynced || !pendingInitialRadioUiSync || radioAudioService == null) {
            return;
        }
        if (syncRadioUiFromDeviceState()) {
            pendingInitialRadioUiSync = false;
            initialRadioUiSynced = true;
        }
    }

    /**
     * Mirrors firmware's applied radio config into the visible frequency/memory controls.
     */
    private boolean syncRadioUiFromDeviceState() {
        if (radioAudioService == null) {
            return false;
        }
        RadioModuleController radioModule = radioAudioService.getRadioModule();
        if (!radioModule.hasRadioConfig()) {
            return false;
        }
        if (radioModule.getMemoryId() >= 0 && viewModel.getChannelMemories().getValue() == null) {
            return false;
        }

        ChannelMemory memory = findMatchingMemoryForState();
        if (memory != null) {
            tuneToMemoryUi(memory.memoryId);
            viewModel.highlightMemory(memory);
            memoriesAdapter.notifyDataSetChanged();
        } else {
            tuneToFreqUi(String.format(java.util.Locale.US, "%.4f", radioModule.getRxFrequency()));
        }
        radioAudioService.updateNotificationFromCurrentState();
        return true;
    }

    /**
     * Finds the stored memory that corresponds to firmware's current memory ID and radio settings.
     * Returns null when firmware is in VFO/simplex mode or the stored memory no longer matches.
     */
    @Nullable
    private ChannelMemory findMatchingMemoryForState() {
        RadioModuleController radioModule = radioAudioService.getRadioModule();
        List<ChannelMemory> channelMemories = viewModel.getChannelMemories().getValue();
        if (channelMemories == null || radioModule.getMemoryId() < 0) {
            return null;
        }
        for (ChannelMemory memory : channelMemories) {
            if (memory.memoryId == radioModule.getMemoryId() && memoryMatchesDeviceState(memory)) {
                return memory;
            }
        }
        return null;
    }

    /**
     * Checks whether a stored memory still describes the radio configuration reported by firmware.
     */
    private boolean memoryMatchesDeviceState(ChannelMemory memory) {
        try {
            RadioModuleController radioModule = radioAudioService.getRadioModule();
            float rxFreq = Float.parseFloat(radioAudioService.validateFrequency(memory.frequency));
            float txFreq = calculateMemoryTxFrequency(memory);
            return closeEnough(txFreq, radioModule.getTxFrequency())
                && closeEnough(rxFreq, radioModule.getRxFrequency())
                && Math.max(0, ToneHelper.getToneIndex(memory.txTone)) == radioModule.getTxTone()
                && Math.max(0, ToneHelper.getToneIndex(memory.rxTone)) == radioModule.getRxTone();
        } catch (NumberFormatException e) {
            return false;
        }
    }

    /**
     * Calculates the transmit frequency for a memory, including repeater offset.
     */
    private float calculateMemoryTxFrequency(ChannelMemory memory) {
        float txFreq = Float.parseFloat(memory.frequency);
        if (memory.offset == ChannelMemory.OFFSET_UP) {
            txFreq += memory.offsetKhz / 1000f;
        } else if (memory.offset == ChannelMemory.OFFSET_DOWN) {
            txFreq -= memory.offsetKhz / 1000f;
        }
        return Float.parseFloat(radioAudioService.validateFrequency(Float.toString(txFreq)));
    }

    /**
     * Compares MHz values while tolerating small float formatting/rounding differences.
     */
    private boolean closeEnough(float left, float right) {
        return Math.abs(left - right) < 0.0002f;
    }

    /**
     * Filters visible memories to the connected module's supported frequency range.
     * When no module is connected, all memories remain visible so users can still edit/delete them.
     */
    private void updateMemoryBandFilter() {
        if (memoriesAdapter == null) {
            return;
        }
        if (radioAudioService == null || RadioAudioService.RadioModuleType.UNKNOWN.equals(radioAudioService.getRadioType())) {
            memoriesAdapter.clearBandFilter();
        } else {
            memoriesAdapter.setBandFilter(radioAudioService.getMinRadioFreq(), radioAudioService.getMaxRadioFreq());
        }
        memoriesAdapter.notifyDataSetChanged();
    }

    /**
     * Restores the idle welcome text shown when no radio state is available, such as after disconnect.
     */
    @SuppressWarnings("java:S3398")
    private void resetActiveRadioUi() {
        activeMemoryId = -1;
        TextView activeMemoryName = findViewById(R.id.activeMemoryName);
        EditText activeFrequency = findViewById(R.id.activeFrequency);
        activeMemoryName.setText(getString(R.string.welcome_to_display));
        activeFrequency.setText(getString(R.string.kv4p_ht));
    }

    private void showMemoryName(String name) {
        runOnUiThread(() -> {
            TextView activeFrequencyField = findViewById(R.id.activeMemoryName);
            activeFrequencyField.setText(name);
        });
    }

    private void showFrequency(String frequency) {
        runOnUiThread(() -> {
            EditText activeFrequencyField = findViewById(R.id.activeFrequency);
            activeFrequencyField.setText(frequency);
            activeFrequencyStr = frequency;
        });
    }

    public enum BandType {
        BAND_VHF, BAND_UHF, BAND_UNKNOWN
    }

    @SuppressWarnings("java:S3398")
    private void showBand(BandType bandType) {
        runOnUiThread(() -> {
            TextView bandField = findViewById(R.id.activeBand);
            if (bandField == null) return;
            switch (bandType) {
                case BAND_VHF:
                    bandField.setText(getString(R.string.vhf));
                    bandField.setVisibility(View.VISIBLE);
                    break;
                case BAND_UHF:
                    bandField.setText(getString(R.string.uhf));
                    bandField.setVisibility(View.VISIBLE);
                    break;
                default:
                    bandField.setVisibility(View.INVISIBLE);
                    break;
            }
        });
    }


    protected void startPttUi(boolean dataMode) {
        if (!dataMode) {
            findViewById(R.id.pttButton).setBackground(getDrawable(R.drawable.ptt_button_on));
        }
    }

    protected void endPttUi() {
        findViewById(R.id.pttButton).setBackground(getDrawable(R.drawable.ptt_button));
    }

    public void ensurePermissions(List<String> requestedPerms, Consumer<Boolean> callback) {
        // Filter: drop POST_NOTIFICATIONS on < 33
        List<String> needed = requestedPerms.stream()
            .filter(p -> !(Manifest.permission.POST_NOTIFICATIONS.equals(p) && Build.VERSION.SDK_INT < 33))
            .filter(p -> checkSelfPermission(p) != PackageManager.PERMISSION_GRANTED)
            .collect(Collectors.toList());
        if (needed.isEmpty()) {
            callback.accept(true);
            return;
        }
        pendingGrantCallback = callback;
        pendingPerms = needed;
        // If any missing permission suggests showing a rationale, show ONE dialog
        boolean showRationale = pendingPerms.stream()
            .anyMatch(this::shouldShowRequestPermissionRationale);
        if (showRationale) {
            new MaterialAlertDialogBuilder(this)
                .setTitle("Permissions needed")
                .setMessage(buildRationaleMessage(pendingPerms.toArray(new String[0])))
                .setPositiveButton("Continue", (d, i) ->
                    requestPermissions(pendingPerms.toArray(new String[0]), REQUEST_ALL_PERMISSIONS))
                .setNegativeButton("Cancel", (d, i) -> {
                    // user cancelled; clear state
                    pendingGrantCallback = null;
                    pendingPerms = null;
                    callback.accept(false);
                })
                .show();
        } else {
            requestPermissions(pendingPerms.toArray(new String[0]), REQUEST_ALL_PERMISSIONS);
        }
    }

    private String buildRationaleMessage(String[] perms) {
        List<String> reasons = new ArrayList<>();
        for (String p : perms) {
            if (Manifest.permission.RECORD_AUDIO.equals(p)) {
                reasons.add("• Microphone — to capture audio for radio/voice features");
            } else if (Manifest.permission.ACCESS_FINE_LOCATION.equals(p)) {
                reasons.add("• Precise location — to include GPS in APRS/beacons");
            } else if (Manifest.permission.POST_NOTIFICATIONS.equals(p) && Build.VERSION.SDK_INT >= 33) {
                reasons.add("• Notifications — to alert you about APRS messages and status");
            } else if (Manifest.permission.BLUETOOTH_SCAN.equals(p) && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                reasons.add("• Nearby devices — to find your kv4p HT over BLE");
            } else if (Manifest.permission.BLUETOOTH_CONNECT.equals(p) && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                reasons.add("• Bluetooth connection — to communicate with your kv4p HT over BLE");
            } else if (Manifest.permission.ACCESS_BACKGROUND_LOCATION.equals(p)) {
                reasons.add("• Background location — to send beacons with the screen off");
            }
        }
        return "We need these permissions for core functionality:\n\n" + TextUtils.join("\n", reasons);
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, @NonNull String[] permissions, @NonNull int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode != REQUEST_ALL_PERMISSIONS) {
            return;
        }
        boolean allGranted = true;
        for (int r : grantResults) {
            if (r != PackageManager.PERMISSION_GRANTED) {
                allGranted = false;
                break;
            }
        }
        Consumer<Boolean> done = pendingGrantCallback;
        pendingGrantCallback = null;
        pendingPerms = null;
        if (done != null) {
            done.accept(allGranted);
        }
    }

    // Kept as an Activity helper so Snackbar presentation remains centralized.
    @SuppressWarnings("java:S3398")
    private void showUSBSnackbar() {
        CharSequence snackbarMsg = getString(R.string.radio_not_found);
        usbSnackbar = Snackbar.make(this, findViewById(R.id.mainTopLevelLayout), snackbarMsg, BaseTransientBottomBar.LENGTH_INDEFINITE)
            .setBackgroundTint(Color.rgb(140, 20, 0)).setActionTextColor(Color.WHITE).setTextColor(Color.WHITE)
            .setAnchorView(findViewById(R.id.bottomNavigationView));

        // Make the text of the snackbar larger.
        TextView snackbarActionTextView = (TextView) usbSnackbar.getView().findViewById(com.google.android.material.R.id.snackbar_action);
        snackbarActionTextView.setTextSize(20);
        TextView snackbarTextView = (TextView) usbSnackbar.getView().findViewById(com.google.android.material.R.id.snackbar_text);
        snackbarTextView.setTextSize(20);

        usbSnackbar.setAnchorViewLayoutListenerEnabled(true);
        usbSnackbar.show();
    }

    // Kept as an Activity helper so Snackbar presentation remains centralized.
    @SuppressWarnings("java:S3398")
    private void showHandshakeSnackbar() {
        CharSequence snackbarMsg = getString(R.string.handshake_message);
        usbSnackbar = Snackbar.make(this, findViewById(R.id.mainTopLevelLayout), snackbarMsg, BaseTransientBottomBar.LENGTH_INDEFINITE)
            .setBackgroundTint(getResources().getColor(R.color.primary))
            .setTextColor(getResources().getColor(R.color.medium_gray))
            .setAnchorView(findViewById(R.id.bottomNavigationView));

        // Make the text of the snackbar larger.
        TextView snackbarTextView = (TextView) usbSnackbar.getView().findViewById(com.google.android.material.R.id.snackbar_text);
        snackbarTextView.setTextSize(20);

        usbSnackbar.show();
    }

    // Kept as an Activity helper so Snackbar presentation remains centralized.
    @SuppressWarnings("java:S3398")
    private void showRadioModuleNotFoundSnackbar() {
        CharSequence snackbarMsg = getString(R.string.module_not_found_message);
        radioModuleNotFoundSnackbar = Snackbar.make(this, findViewById(R.id.mainTopLevelLayout), snackbarMsg, BaseTransientBottomBar.LENGTH_INDEFINITE)
                .setBackgroundTint(Color.rgb(140, 20, 0)).setActionTextColor(Color.WHITE).setTextColor(Color.WHITE)
                .setAnchorView(findViewById(R.id.bottomNavigationView));

        // Make the text of the snackbar larger.
        TextView snackbarActionTextView = (TextView) radioModuleNotFoundSnackbar.getView().findViewById(com.google.android.material.R.id.snackbar_action);
        snackbarActionTextView.setTextSize(20);
        TextView snackbarTextView = (TextView) radioModuleNotFoundSnackbar.getView().findViewById(com.google.android.material.R.id.snackbar_text);
        snackbarTextView.setTextSize(20);

        radioModuleNotFoundSnackbar.show();
    }

    /**
     * Alerts the user to missing or old firmware with the option to flash the latest.
     * @param firmwareVer The currently installed firmware version, or -1 if no firmware installed.
     */
    // Kept as an Activity helper so Snackbar presentation remains centralized.
    @SuppressWarnings("java:S3398")
    private void showVersionSnackbar(int firmwareVer) {
        if (nvsSnackbar != null) {
            nvsSnackbar.dismiss();
            nvsSnackbar = null;
        }
        if (versionSnackbar != null) {
            versionSnackbar.dismiss();
        }
        CharSequence snackbarMsg = getString(firmwareVer == -1
                ? R.string.no_firmware_installed : R.string.new_firmware_available);
        versionSnackbar = Snackbar.make(this, findViewById(R.id.mainTopLevelLayout), snackbarMsg, BaseTransientBottomBar.LENGTH_INDEFINITE)
                .setBackgroundTint(Color.rgb(140, 20, 0)).setActionTextColor(Color.WHITE).setTextColor(Color.WHITE)
                .setAnchorView(findViewById(R.id.bottomNavigationView));
        versionSnackbar.setAction(getString(R.string.update_now_action),
                view -> startFirmwareActivity());

        // Make the text of the snackbar larger.
        TextView snackbarActionTextView = (TextView) versionSnackbar.getView().findViewById(com.google.android.material.R.id.snackbar_action);
        snackbarActionTextView.setTextSize(20);
        TextView snackbarTextView = (TextView) versionSnackbar.getView().findViewById(com.google.android.material.R.id.snackbar_text);
        snackbarTextView.setTextSize(20);

        versionSnackbar.show();
    }

    /**
     * Alerts the user that the radio's NVS hardware configuration is missing.
     */
    @SuppressWarnings("java:S3398")
    private void showNvsSnackbar() {
        if (versionSnackbar != null) {
            versionSnackbar.dismiss();
            versionSnackbar = null;
        }
        if (usbSnackbar != null) {
            usbSnackbar.dismiss();
            usbSnackbar = null;
        }
        if (nvsSnackbar != null) {
            nvsSnackbar.dismiss();
        }
        boolean canWrite = radioAudioService != null && radioAudioService.canWriteNvsConfig();
        CharSequence snackbarMsg = getString(canWrite
                ? R.string.nvs_missing_snackbar : R.string.nvs_missing_usb_required);
        nvsSnackbar = Snackbar.make(this, findViewById(R.id.mainTopLevelLayout), snackbarMsg, BaseTransientBottomBar.LENGTH_INDEFINITE)
                .setBackgroundTint(Color.rgb(140, 20, 0)).setActionTextColor(Color.WHITE).setTextColor(Color.WHITE)
                .setAnchorView(findViewById(R.id.bottomNavigationView));
        if (canWrite) {
            nvsSnackbar.setAction(getString(R.string.nvs_setup_action),
                    view -> showWriteNvsDialog());
        }

        // Make the text of the snackbar larger.
        TextView snackbarActionTextView = (TextView) nvsSnackbar.getView().findViewById(com.google.android.material.R.id.snackbar_action);
        snackbarActionTextView.setTextSize(20);
        TextView snackbarTextView = (TextView) nvsSnackbar.getView().findViewById(com.google.android.material.R.id.snackbar_text);
        snackbarTextView.setTextSize(20);

        nvsSnackbar.show();
    }

    private final BroadcastReceiver usbReceiver = new BroadcastReceiver() {
        public void onReceive(Context context, Intent intent) {
            Thread thread = Thread.currentThread();
            Log.d(LOG_TAG, "usbReceiver.onReceive() action=" + intent.getAction()
                + " thread=" + thread.getName() + "#" + thread.getId());

            String action = intent.getAction();
            synchronized (this) {
                // USB permission results are handled by RadioAudioService, which owns the request.
                if (UsbManager.ACTION_USB_DEVICE_ATTACHED.equals(action)) {
                    if (radioAudioService != null) {
                        radioAudioService.reconnectViaUSB();
                    }
                } else if (UsbManager.ACTION_USB_DEVICE_DETACHED.equals(action)) {
                    if (radioAudioService != null) {
                        radioAudioService.setScanning(false, true);
                    }
                    setScanningUi(false);
                }
            }
        }
    };

    public void scanClicked(View view) { // NOSONAR S1172: XML onClick signature requires View.
        setScanningUi((radioAudioService != null) && (radioAudioService.getMode()) != RadioMode.SCAN); // Toggle scanning on/off
        if (radioAudioService != null) {
            radioAudioService.setScanning(radioAudioService.getMode() != RadioMode.SCAN, true);
        }
    }

    @SuppressLint("MissingPermission")
    public void singleBeaconButtonClicked(View view) {
        if (null == callsign || callsign.trim().isEmpty()) {
            showCallsignSnackbar(getString(R.string.set_your_callsign_to_beacon_your_position));
            return;
        }
        if (null == radioAudioService) {
            return;
        }
        if (!radioAudioService.canTransmitPositionBeacon()) {
            showSimpleSnackbar(getString(R.string.can_t_tx_outside_ham_band));
            return;
        }
        ensurePermissions(List.of(Manifest.permission.ACCESS_FINE_LOCATION), allGranted -> {
            if (Boolean.TRUE.equals(allGranted)) {
                radioAudioService.sendPositionBeacon();
            }
        });
    }

    /**
     * Update the UI to reflect the scanning state. Does not actually interact with the radio,
     * that's handled by RadioAudioService.setScanning().
     */
    private void setScanningUi(boolean scanning) {
        AppCompatButton scanButton = findViewById(R.id.scanButton);
        if (!scanning) {
            runOnUiThread(() -> scanButton.setText(R.string.scan));

        } else { // Start scanning
            runOnUiThread(() -> scanButton.setText(R.string.stop_scan));
        }
    }

    public void addMemoryClicked(View view) { // NOSONAR S1172: XML onClick signature requires View.
        Intent intent = new Intent("com.vagell.kv4pht.ADD_MEMORY_ACTION");
        intent.putExtra(EXTRA_REQUEST_CODE, REQUEST_ADD_MEMORY);
        intent.putExtra("activeFrequencyStr", activeFrequencyStr);
        intent.putExtra("selectedMemoryGroup", selectedMemoryGroup);
        intent.putExtra("isVhfRadio", (radioAudioService != null && radioAudioService.getRadioType().equals(RadioAudioService.RadioModuleType.VHF)));

        startActivityForResult(intent, REQUEST_ADD_MEMORY);
    }

    public void groupSelectorClicked(View view) {
        Context themedContext = new ContextThemeWrapper(this, R.style.Custom_PopupMenu);
        PopupMenu groupsMenu = new PopupMenu(themedContext, view);
        groupsMenu.inflate(R.menu.groups_menu);

        for (String groupName : memoriesAdapter.visibleGroups()) {
            groupsMenu.getMenu().add(groupName);
        }

        groupsMenu.setOnMenuItemClickListener(item -> {
            selectMemoryGroup(item.getTitle().toString());
            return true;
        });

        groupsMenu.show();
    }

    private void selectMemoryGroup(String groupName) {
        this.selectedMemoryGroup = groupName.equals(getString(R.string.all_memories)) ? null : groupName;
        memoriesAdapter.setGroupFilter(selectedMemoryGroup);
        memoriesAdapter.notifyDataSetChanged();
        // Add drop-down arrow to end of selected group to suggest it's tappable
        TextView groupSelector = findViewById(R.id.groupSelector);
        groupSelector.setText(groupName + " ▼");

        // Save most recent group selection so we can restore it on app restart
        threadPoolExecutor.execute(() -> {
            AppSetting lastGroupSetting = viewModel.getAppDb().appSettingDao().getByName(AppSetting.SETTING_LAST_GROUP);
            if (lastGroupSetting != null) {
                lastGroupSetting.value = groupName;
                viewModel.getAppDb().appSettingDao().update(lastGroupSetting);
            } else {
                lastGroupSetting = new AppSetting(AppSetting.SETTING_LAST_GROUP, groupName);
                viewModel.getAppDb().appSettingDao().insertAll(lastGroupSetting);
            }
        });
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, @Nullable Intent data) {
        super.onActivityResult(requestCode, resultCode, data);

        switch (requestCode) {
            case REQUEST_ADD_MEMORY:
                handleAddMemoryResult(resultCode);
                break;
            case REQUEST_EDIT_MEMORY:
                handleEditMemoryResult(resultCode, data);
                break;
            case REQUEST_SETTINGS:
                handleSettingsResult(resultCode, data);
                break;
            case REQUEST_FIRMWARE:
                handleFirmwareResult(resultCode, data);
                break;
            case REQUEST_FIND_REPEATERS:
                handleFindRepeatersResult(resultCode);
                break;
            default:
                Log.d(LOG_TAG, "Warning: Returned to MainActivity from unexpected request code: " + requestCode);
        }
    }

    private void handleAddMemoryResult(int resultCode) {
        if (resultCode == Activity.RESULT_OK) {
            reloadMemories();
        }
    }

    private void handleEditMemoryResult(int resultCode, @Nullable Intent data) {
        if (resultCode != Activity.RESULT_OK || data == null || !data.hasExtra(EXTRA_MEMORY_ID)) {
            return;
        }
        int editedMemoryId = data.getIntExtra(EXTRA_MEMORY_ID, -1);
        viewModel.loadDataAsync(() -> runOnUiThread(() -> tuneToEditedMemory(editedMemoryId)));
    }

    private void tuneToEditedMemory(int memoryId) {
        memoriesAdapter.notifyDataSetChanged();
        List<ChannelMemory> channelMemories = viewModel.getChannelMemories().getValue();
        if (channelMemories == null) {
            return;
        }
        for (ChannelMemory memory : channelMemories) {
            if (memory.memoryId == memoryId) {
                viewModel.highlightMemory(memory);
                if (radioAudioService != null) {
                    radioAudioService.tuneToMemory(memory);
                }
                return;
            }
        }
    }

    private void handleSettingsResult(int resultCode, @Nullable Intent data) {
        if (resultCode == Activity.RESULT_OK && data != null && radioAudioService != null) {
            applyRadioSettingsResult(data);
        }
        viewModel.loadDataAsync(this::applySettings);
    }

    private void handleFirmwareResult(int resultCode, Intent data) {
        if (radioAudioService != null) {
            radioAudioService.renegotiateAfterFlashing(resultCode == Activity.RESULT_OK);
        } else {
            pendingFirmwareResult = resultCode;
        }
        if (resultCode != Activity.RESULT_OK) {
            if (data != null && data.getBooleanExtra(FirmwareActivity.EXTRA_TARGET_CHANGED, false)) {
                showSimpleSnackbar(getString(R.string.firmware_flash_radio_changed));
            }
            return;
        }
        boolean erasedFlash = data != null && data.getBooleanExtra(FirmwareActivity.EXTRA_ERASE_FLASH, false);
        showSimpleSnackbar(getString(erasedFlash
                ? R.string.firmware_flashed_after_erase : R.string.successfully_updated_firmware));
    }

    private void handleFindRepeatersResult(int resultCode) {
        if (resultCode == Activity.RESULT_OK) {
            reloadMemories();
        }
    }

    private void reloadMemories() {
        viewModel.loadDataAsync(() -> runOnUiThread(() -> memoriesAdapter.notifyDataSetChanged()));
    }

    private void showSimpleSnackbar(String msg) {
        Snackbar simpleSnackbar = Snackbar.make(this, findViewById(R.id.mainTopLevelLayout), msg, LENGTH_LONG)
                .setBackgroundTint(getResources().getColor(R.color.primary))
                .setTextColor(getResources().getColor(R.color.medium_gray));

        // Make the text of the snackbar larger.
        TextView snackbarTextView = (TextView) simpleSnackbar.getView().findViewById(com.google.android.material.R.id.snackbar_text);
        snackbarTextView.setTextSize(20);

        simpleSnackbar.show();
    }

    private void startFirmwareActivity() {
        RadioAudioService service = radioAudioService;
        String target = service == null ? null : service.captureFirmwareFlashTarget();
        if (target == null) {
            showSimpleSnackbar(getString(R.string.firmware_flash_requires_usb));
            return;
        }
        View dialogView = getLayoutInflater().inflate(R.layout.dialog_flash_firmware, null);
        com.google.android.material.checkbox.MaterialCheckBox eraseFlash =
                dialogView.findViewById(R.id.eraseFlashCheckbox);
        new MaterialAlertDialogBuilder(this)
                .setTitle(R.string.flash_firmware_title)
                .setView(dialogView)
                .setPositiveButton(R.string.flash_firmware_button,
                        (dialog, which) -> launchFirmwareActivity(service, target, eraseFlash.isChecked()))
                .setNegativeButton(R.string.cancel_display, null)
                .show();
    }

    private void launchFirmwareActivity(RadioAudioService service, String target, boolean eraseFlash) {
        service.prepareFirmwareFlashing(target, preparedTarget -> runOnUiThread(() -> {
            if (preparedTarget == null) {
                showSimpleSnackbar(getString(R.string.firmware_flash_radio_changed));
                return;
            }
            endPttUi();
            setScanningUi(false);
            Intent intent = new Intent(this, FirmwareActivity.class);
            intent.putExtra(FirmwareActivity.EXTRA_TARGET, preparedTarget);
            intent.putExtra(FirmwareActivity.EXTRA_ERASE_FLASH, eraseFlash);
            startActivityForResult(intent, REQUEST_FIRMWARE);
        }));
    }

    private void showWriteNvsDialog() {
        RadioAudioService.HardwareConfigTarget target = radioAudioService == null
                ? null : radioAudioService.getHardwareConfigTarget();
        if (target == null) {
            showSimpleSnackbar(getString(R.string.write_nvs_unavailable));
            return;
        }
        View dialogView = getLayoutInflater().inflate(R.layout.dialog_write_nvs, null);
        androidx.appcompat.app.AlertDialog dialog = new MaterialAlertDialogBuilder(this)
                .setTitle(R.string.write_nvs_title)
                .setMessage(R.string.write_nvs_loading)
                .setView(dialogView)
                .setPositiveButton(R.string.write_nvs_button, null)
                .setNegativeButton(R.string.cancel_display, null)
                .create();
        dialog.show();
        dialog.getButton(androidx.appcompat.app.AlertDialog.BUTTON_POSITIVE).setEnabled(false);
        threadPoolExecutor.execute(() -> {
            try {
                HardwareConfigCatalog catalog = HardwareConfigCatalog.load(this);
                runOnUiThread(() -> {
                    if (dialog.isShowing() && !isFinishing() && !isDestroyed()) {
                        populateWriteNvsDialog(dialog, dialogView, catalog, target);
                    }
                });
            } catch (IOException | JSONException error) {
                Log.e(LOG_TAG, "Failed to load hardware catalog", error);
                runOnUiThread(() -> {
                    if (dialog.isShowing() && !isFinishing() && !isDestroyed()) {
                        dialogView.findViewById(R.id.writeNvsLoading).setVisibility(GONE);
                        dialog.setMessage(getString(R.string.write_nvs_failed));
                    }
                });
            }
        });
    }

    private void populateWriteNvsDialog(androidx.appcompat.app.AlertDialog dialog, View dialogView,
                                        HardwareConfigCatalog catalog,
                                        RadioAudioService.HardwareConfigTarget target) {
        dialogView.findViewById(R.id.writeNvsLoading).setVisibility(GONE);
        dialogView.findViewById(R.id.writeNvsSelection).setVisibility(VISIBLE);
        dialog.setMessage(getString(R.string.write_nvs_message));
        Spinner pcbSpinner = dialogView.findViewById(R.id.writeNvsPcbVersion);
        Spinner bandSpinner = dialogView.findViewById(R.id.writeNvsBand);
        List<String> boardLabels = new ArrayList<>();
        boardLabels.add(getString(R.string.pcb_version_hint));
        for (HardwareConfigCatalog.Board board : catalog.getBoards()) {
            boardLabels.add(board.getLabel());
        }
        ArrayAdapter<String> pcbAdapter = new ArrayAdapter<>(this, android.R.layout.simple_spinner_item,
                boardLabels);
        pcbAdapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        pcbSpinner.setAdapter(pcbAdapter);
        ArrayAdapter<String> bandAdapter = new ArrayAdapter<>(this, android.R.layout.simple_spinner_item,
                new String[]{getString(R.string.band_hint), getString(R.string.band_vhf_option),
                        getString(R.string.band_uhf_option)});
        bandAdapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        bandSpinner.setAdapter(bandAdapter);

        dialog.getButton(androidx.appcompat.app.AlertDialog.BUTTON_POSITIVE).setOnClickListener(view -> {
            HardwareConfigCatalog.Board board = catalog.getBoards().get(pcbSpinner.getSelectedItemPosition() - 1);
            String band = bandSpinner.getSelectedItemPosition() == 1 ? "vhf" : "uhf";
            writeNvsConfig(board, band, target);
            dialog.dismiss();
        });
        AdapterView.OnItemSelectedListener listener = new AdapterView.OnItemSelectedListener() {
            @Override
            public void onItemSelected(AdapterView<?> parent, View view, int position, long id) {
                dialog.getButton(androidx.appcompat.app.AlertDialog.BUTTON_POSITIVE)
                        .setEnabled(pcbSpinner.getSelectedItemPosition() > 0
                                && bandSpinner.getSelectedItemPosition() > 0);
            }

            @Override
            public void onNothingSelected(AdapterView<?> parent) {
                dialog.getButton(androidx.appcompat.app.AlertDialog.BUTTON_POSITIVE).setEnabled(false);
            }
        };
        pcbSpinner.setOnItemSelectedListener(listener);
        bandSpinner.setOnItemSelectedListener(listener);
    }

    private void writeNvsConfig(HardwareConfigCatalog.Board board, String band,
                                RadioAudioService.HardwareConfigTarget target) {
        if (radioAudioService == null) {
            showSimpleSnackbar(getString(R.string.write_nvs_unavailable));
            return;
        }
        try {
            Protocol.HardwareConfig config = board.toHardwareConfig(band);
            radioAudioService.sendHardwareConfig(config, target, sent -> {
                if (!isFinishing() && !isDestroyed()) {
                    showSimpleSnackbar(getString(sent ? R.string.write_nvs_sent : R.string.write_nvs_unavailable));
                }
            });
        } catch (JSONException e) {
            Log.e(LOG_TAG, "Failed to load NVS template", e);
            showSimpleSnackbar(getString(R.string.write_nvs_failed));
        }
    }

    private void startFindRepeatersActivity() {
        // Stop any scanning or transmitting
        if (radioAudioService != null) {
            radioAudioService.setScanning(false);
            radioAudioService.endPtt();
        }
        endPttUi();
        setScanningUi(false);

        // Actually start the find repeaters activity
        Intent intent = new Intent("com.vagell.kv4pht.FIND_REPEATERS");
        startActivityForResult(intent, REQUEST_FIND_REPEATERS);
    }

    public void startSettingsActivity() {
        if (radioAudioService != null) {
            radioAudioService.setScanning(false); // Stop scanning when settings brought up, so we don't get in a bad state after.
            radioAudioService.endPtt(); // Be safe, just in case we are somehow transmitting when settings is tapped.
        }
        endPttUi();
        setScanningUi(false);

        Intent intent = new Intent("com.vagell.kv4pht.SETTINGS_ACTION");
        intent.putExtra(EXTRA_REQUEST_CODE, REQUEST_SETTINGS);
        RadioModuleController radioModule = radioAudioService == null ? null : radioAudioService.getRadioModule();
        if (radioAudioService != null && radioAudioService.isRadioConnected() && radioModule != null) {
            intent.putExtra("hasHighLowPowerSwitch", radioAudioService.isHasHighLowPowerSwitch());
            intent.putExtra("firmwareVersion", radioModule.getFirmwareVersionNumber());
            intent.putExtra(SettingsActivity.EXTRA_RF_POWER_HIGH, radioModule.isHighPowerEnabled());
            intent.putExtra(SettingsActivity.EXTRA_FREEDV_2400B_ENABLED, radioAudioService.isFreeDv2400bEnabled());
            intent.putExtra(SettingsActivity.EXTRA_BANDWIDTH, radioModule.getBandwidthLabel());
            intent.putExtra(SettingsActivity.EXTRA_SQUELCH, radioModule.getDesiredSquelch());
            intent.putExtra(SettingsActivity.EXTRA_FILTER_PRE, radioModule.isPreEmphasisEnabled());
            intent.putExtra(SettingsActivity.EXTRA_FILTER_HIGH, radioModule.isHighpassEnabled());
            intent.putExtra(SettingsActivity.EXTRA_FILTER_LOW, radioModule.isLowpassEnabled());
        }
        startActivityForResult(intent, REQUEST_SETTINGS);
    }

    /**
     * Applies settings screen radio changes as one desired-state update to avoid intermediate firmware writes.
     */
    private void applyRadioSettingsResult(Intent data) {
        radioAudioService.getRadioModule().beginUpdate();
        try {
            radioAudioService.getRadioModule().setHighPower(data.getBooleanExtra(SettingsActivity.EXTRA_RF_POWER_HIGH, true));
            radioAudioService.setFreeDv2400bEnabled(
                data.getBooleanExtra(SettingsActivity.EXTRA_FREEDV_2400B_ENABLED, false));
            radioAudioService.getRadioModule().setBandwidth(data.getStringExtra(SettingsActivity.EXTRA_BANDWIDTH));
            radioAudioService.getRadioModule().setSquelch(data.getIntExtra(SettingsActivity.EXTRA_SQUELCH, radioAudioService.getRadioModule().getDesiredSquelch()));
            radioAudioService.getRadioModule().setFilters(
                data.getBooleanExtra(SettingsActivity.EXTRA_FILTER_PRE, false),
                data.getBooleanExtra(SettingsActivity.EXTRA_FILTER_HIGH, false),
                data.getBooleanExtra(SettingsActivity.EXTRA_FILTER_LOW, false));
        } finally {
            radioAudioService.getRadioModule().endUpdate();
        }
        updateVoiceModeCaption();

        // This simple setting is needed by RadioAudioService, but doesn't need to be sent to the module.
        radioAudioService.setAprsPositionIcon(
                SettingsActivity.getAPRSIconFromSettingChoice(
                        getResources(), data.getStringExtra(SettingsActivity.EXTRA_APRS_ICON)));
    }

    public void moreClicked(View view) {
        Context themedContext = new ContextThemeWrapper(this, R.style.Custom_PopupMenu);
        PopupMenu moreMenu = new PopupMenu(themedContext, view);
        moreMenu.inflate(R.menu.more_menu);
        moreMenu.setOnMenuItemClickListener(item -> {
                if (item.getItemId() == R.id.import_from_repeaterbook) {
                    startFindRepeatersActivity();
                } else if (item.getItemId() == R.id.flash_firmware) {
                    startFirmwareActivity();
                } else if (item.getItemId() == R.id.write_nvs) {
                    showWriteNvsDialog();
                } else if (item.getItemId() == R.id.settings) {
                    startSettingsActivity();
                } else if (item.getItemId() == R.id.community_help) {
                    showCommunityHelpDialog();
                } else if (item.getItemId() == R.id.connect_radio) {
                    startActivity(new Intent(this, ConnectRadioActivity.class));
                }
                return true;
        });

        boolean canImportRepeaters = radioAudioService != null
                && radioAudioService.isRadioConnected()
                && radioAudioService.getRadioType() != RadioAudioService.RadioModuleType.UNKNOWN;
        moreMenu.getMenu().findItem(R.id.flash_firmware).setEnabled(canFlashFirmware());
        moreMenu.getMenu().findItem(R.id.write_nvs).setEnabled(
                radioAudioService != null && radioAudioService.canWriteNvsConfig());
        moreMenu.getMenu().findItem(R.id.import_from_repeaterbook).setEnabled(canImportRepeaters);
        String activeRadioLabel = radioAudioService != null
                ? radioAudioService.getActiveRadioLabel() : null;
        if (activeRadioLabel != null && !activeRadioLabel.isEmpty()) {
            moreMenu.getMenu().findItem(R.id.connect_radio).setTitle(activeRadioLabel);
        }
        if (moreMenu.getMenu() instanceof MenuBuilder) {
            ((MenuBuilder) moreMenu.getMenu()).setGroupDividerEnabled(true);
        }
        moreMenu.show();
    }

    private void showCommunityHelpDialog() {
        new MaterialAlertDialogBuilder(this)
                .setTitle(getString(R.string.community_help_title))
                .setMessage(getString(R.string.community_help_message))
                .setPositiveButton(getString(R.string.open_display), (d, i) -> {
                    try {
                        startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(DISCORD_INVITE_URL)));
                    } catch (Exception e) {
                        Log.d(LOG_TAG, "Unable to open the Discord invite link.", e);
                    }
                })
                .setNegativeButton(getString(R.string.cancel_display), (d, i) -> {
                    // Do nothing.
                })
                .show();
    }

    private boolean canFlashFirmware() {
        return radioAudioService != null && radioAudioService.canFlashFirmware();
    }

    /**
     * Shows a notification to the user.
     *
     * @param notificationChannelId The ID of the notification channel.
     * @param notificationTypeId    The ID for the notification type.
     * @param title                 The title of the notification.
     * @param message               The message content of the notification.
     * @param tapIntentName         The intent action name to handle taps on the notification.
     */
    public void doShowNotification(String notificationChannelId, int notificationTypeId, String title, String message, String tapIntentName) {
        if (notificationChannelId == null || title == null || message == null) {
            Log.d(LOG_TAG, "Unexpected null in showNotification.");
            return;
        }
        // Has the user disallowed notifications?
        if (checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            return;
        }
        // If they tap the notification when doing something else, come back to this app
        Intent intent = new Intent(this, MainActivity.class);
        intent.setAction(tapIntentName);
        intent.addCategory(Intent.CATEGORY_DEFAULT);
        intent.setFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        PendingIntent pendingIntent = PendingIntent.getActivity(this, 0, intent, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        // Notify the user they got a message.
        NotificationCompat.Builder builder = new NotificationCompat.Builder(this, notificationChannelId)
            .setSmallIcon(R.drawable.ic_chat_notification)
            .setContentTitle(title)
            .setContentText(message)
            .setContentIntent(pendingIntent)
            .setAutoCancel(true) // Dismiss on tap
            .setPriority(NotificationCompat.PRIORITY_DEFAULT);
        NotificationManager notificationManager = getSystemService(NotificationManager.class);
        notificationManager.notify(notificationTypeId, builder.build());
    }
}
