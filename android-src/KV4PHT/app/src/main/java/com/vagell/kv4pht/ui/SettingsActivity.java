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

import android.app.Activity;
import android.Manifest;
import android.content.ActivityNotFoundException;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.ServiceConnection;
import android.content.res.Resources;
import android.graphics.Color;
import android.os.Bundle;
import android.os.IBinder;
import android.text.Editable;
import android.text.TextWatcher;
import android.util.Log;
import android.view.View;
import android.view.Window;
import android.view.WindowManager;
import android.widget.*;

import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.app.AppCompatActivity;

import androidx.lifecycle.ViewModelProvider;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.google.android.material.slider.Slider;

import static com.google.android.material.snackbar.Snackbar.LENGTH_LONG;
import com.google.android.material.snackbar.Snackbar;
import com.google.android.material.textfield.TextInputEditText;
import com.vagell.kv4pht.BuildConfig;
import com.vagell.kv4pht.R;
import com.vagell.kv4pht.data.AprsFeedPolicy;
import com.vagell.kv4pht.data.AppSetting;
import com.vagell.kv4pht.data.PhysicalButtonSetting;
import com.vagell.kv4pht.radio.RadioAudioService;
import com.vagell.kv4pht.repeaterbook.RepeaterBookTokenStore;

import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Consumer;
import java.util.stream.Collectors;

public class SettingsActivity extends AppCompatActivity {
    private static final String TAG = SettingsActivity.class.getSimpleName();
    private static final int[] APRS_ICON_CHOICE_RESOURCES = {
            R.string.aprs_icon_phone, R.string.aprs_icon_person, R.string.aprs_icon_house,
            R.string.aprs_icon_bicycle, R.string.aprs_icon_car, R.string.aprs_icon_jeep,
            R.string.aprs_icon_truck, R.string.aprs_icon_motorcycle, R.string.aprs_icon_van,
            R.string.aprs_icon_rv, R.string.aprs_icon_18_wheeler, R.string.aprs_icon_glider,
            R.string.aprs_icon_small_aircraft, R.string.aprs_icon_helicopter,
            R.string.aprs_icon_sailboat, R.string.aprs_icon_motorboat
    };
    private static final APRSIconType[] APRS_ICON_TYPES = {
            APRSIconType.T_PHONE, APRSIconType.T_PERSON, APRSIconType.T_HOUSE,
            APRSIconType.T_BICYCLE, APRSIconType.T_CAR, APRSIconType.T_JEEP,
            APRSIconType.T_TRUCK, APRSIconType.T_MOTORCYCLE, APRSIconType.T_VAN,
            APRSIconType.T_RV, APRSIconType.T_18_WHEELER, APRSIconType.T_GLIDER,
            APRSIconType.T_SMALL_AIRCRAFT, APRSIconType.T_HELICOPTER,
            APRSIconType.T_SAILBOAT, APRSIconType.T_MOTORBOAT
    };
    private final ExecutorService threadPoolExecutor = Executors.newSingleThreadExecutor();
    private MainViewModel viewModel = null;
    private boolean hasHighLowPowerSwitch = false;
    private int firmwareVersion = -1;
    public static final String EXTRA_RF_POWER_HIGH = "rfPowerHigh";
    public static final String EXTRA_FREEDV_2400B_ENABLED = "freeDv2400bEnabled";
    public static final String EXTRA_BANDWIDTH = "bandwidth";
    public static final String EXTRA_SQUELCH = "squelch";
    public static final String EXTRA_FILTER_PRE = "filterPre";
    public static final String EXTRA_FILTER_HIGH = "filterHigh";
    public static final String EXTRA_FILTER_LOW = "filterLow";
    public static final String EXTRA_APRS_ICON = "aprsIcon";

    private RadioAudioService radioAudioService = null;
    private boolean radioAudioServiceBound = false;
    private boolean doneClicked = false;
    private String repeaterBookApiKey = null;

    private int initialSquelch = 0;
    private boolean initialEmphasis = false;
    private boolean initialHighpass = false;
    private boolean initialLowpass = false;

    private final ServiceConnection serviceConnection = new ServiceConnection() {
        @Override
        public void onServiceConnected(ComponentName name, IBinder service) {
            radioAudioService = ((RadioAudioService.RadioBinder) service).getService();
            radioAudioServiceBound = true;
            Log.d(TAG, "RadioAudioService bound for live updates");
            updatePairingSection();
        }

        @Override
        public void onServiceDisconnected(ComponentName name) {
            radioAudioService = null;
            radioAudioServiceBound = false;
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        viewModel = new ViewModelProvider(this).get(MainViewModel.class);
        hasHighLowPowerSwitch = getIntent().getBooleanExtra("hasHighLowPowerSwitch", false);
        firmwareVersion = getIntent().getIntExtra("firmwareVersion", -1);

        initialSquelch = getIntent().getIntExtra(EXTRA_SQUELCH, 0);
        initialEmphasis = getIntent().getBooleanExtra(EXTRA_FILTER_PRE, false);
        initialHighpass = getIntent().getBooleanExtra(EXTRA_FILTER_HIGH, false);
        initialLowpass = getIntent().getBooleanExtra(EXTRA_FILTER_LOW, false);

        setContentView(R.layout.activity_settings);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        populateOriginalValues(() -> {
            attachListeners();
            attachLiveListeners();
        });
        populateBandwidths();
        populateMinFrequencies();
        populateMaxFrequencies();
        populateMicGainOptions();
        populateAprsOptions();
        populateAprsFrequencies();
        populateAprsIcons();
        populateRadioOptions();
        populateVersions();
        populatePhysicalButtonOptions();
    }

    @Override
    protected void onStart() {
        super.onStart();
        try {
            Intent intent = new Intent(this, RadioAudioService.class);
            bindService(intent, serviceConnection, Context.BIND_AUTO_CREATE);
        } catch (Exception e) {
            Log.e(TAG, "Error binding to RadioAudioService", e);
        }
    }

    @Override
    protected void onStop() {
        super.onStop();
        if (!doneClicked) {
            revertSettings();
        }
        if (radioAudioServiceBound) {
            unbindService(serviceConnection);
            radioAudioServiceBound = false;
        }
    }

    private void revertSettings() {
        if (radioAudioService != null && radioAudioService.isRadioConnected()) {
            radioAudioService.getRadioModule().beginUpdate();
            try {
                radioAudioService.getRadioModule().setSquelch(initialSquelch);
                radioAudioService.getRadioModule().setFilters(initialEmphasis, initialHighpass, initialLowpass);
            } finally {
                radioAudioService.getRadioModule().endUpdate();
            }
            Log.d(TAG, "Reverted radio settings");
        }
    }

    private void attachLiveListeners() {
        Slider squelchSlider = findViewById(R.id.squelchSlider);
        squelchSlider.addOnChangeListener((slider, value, fromUser) -> {
            if (fromUser && radioAudioService != null && radioAudioService.isRadioConnected()) {
                radioAudioService.getRadioModule().setSquelch((int) value);
            }
        });

        CompoundButton.OnCheckedChangeListener filterListener = (buttonView, isChecked) -> {
            if (radioAudioService != null && radioAudioService.isRadioConnected()) {
                applyFiltersLive();
            }
        };

        ((Switch) findViewById(R.id.emphasisSwitch)).setOnCheckedChangeListener(filterListener);
        ((Switch) findViewById(R.id.highpassSwitch)).setOnCheckedChangeListener(filterListener);
        ((Switch) findViewById(R.id.lowpassSwitch)).setOnCheckedChangeListener(filterListener);
    }

    private void applyFiltersLive() {
        boolean emphasis = ((Switch) findViewById(R.id.emphasisSwitch)).isChecked();
        boolean highpass = ((Switch) findViewById(R.id.highpassSwitch)).isChecked();
        boolean lowpass = ((Switch) findViewById(R.id.lowpassSwitch)).isChecked();
        radioAudioService.getRadioModule().setFilters(emphasis, highpass, lowpass);
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        threadPoolExecutor.shutdown();
    }

    private void setDropdownOptions(int viewId, List<String> options) {
        this.<AutoCompleteTextView>findViewById(viewId)
            .setAdapter(new ArrayAdapter<>(this, R.layout.dropdown_item, options));
    }

    private void populateBandwidths() {
        setDropdownOptions(R.id.bandwidthTextView, List.of(getString(R.string.wide), getString(R.string.narrow)));
    }

    private void populateMinFrequencies() {
        setDropdownOptions(R.id.min2mFreqTextView, List.of("144MHz"));
        setDropdownOptions(R.id.min70cmFreqTextView, List.of("420MHz", "430MHz"));
    }

    private void populateMaxFrequencies() {
        setDropdownOptions(R.id.max2mFreqTextView, List.of("148MHz", "146MHz"));
        setDropdownOptions(R.id.max70cmFreqTextView, List.of("450MHz", "440MHz"));
    }

    private void populateMicGainOptions() {
        setDropdownOptions(R.id.micGainBoostTextView, List.of("None", "Low", "Med", "High"));
    }

    private void populateAprsOptions() {
        setDropdownOptions(R.id.aprsPositionAccuracyTextView, List.of("Exact", "Approx"));
        setDropdownOptions(R.id.aprsDestinationFilterTextView, List.of(
            getString(R.string.aprs_show_all), getString(R.string.aprs_only_mine)));
    }

    private void populateAprsFrequencies() {
        setDropdownOptions(R.id.aprsVhfBeaconFreqTextView, List.of(
            getString(R.string.current),
            getString(R.string.freq_144_3900),
            getString(R.string.freq_144_5750),
            getString(R.string.freq_144_6400),
            getString(R.string.freq_144_6600),
            getString(R.string.freq_144_8000),
            getString(R.string.freq_145_1750),
            getString(R.string.freq_145_8250)
        ));
        setDropdownOptions(R.id.aprsUhfBeaconFreqTextView, List.of(
            getString(R.string.current),
            getString(R.string.freq_432_5000),
            getString(R.string.freq_432_5750),
            getString(R.string.freq_433_8000),
            getString(R.string.freq_439_1000)
        ));
    }

    private void populateAprsIcons() {
        setDropdownOptions(R.id.aprsIconTextView, List.of(
                getString(R.string.aprs_icon_phone),
                getString(R.string.aprs_icon_person),
                getString(R.string.aprs_icon_house),
                getString(R.string.aprs_icon_bicycle),
                getString(R.string.aprs_icon_car),
                getString(R.string.aprs_icon_jeep),
                getString(R.string.aprs_icon_truck),
                getString(R.string.aprs_icon_motorcycle),
                getString(R.string.aprs_icon_van),
                getString(R.string.aprs_icon_rv),
                getString(R.string.aprs_icon_18_wheeler),
                getString(R.string.aprs_icon_glider),
                getString(R.string.aprs_icon_small_aircraft),
                getString(R.string.aprs_icon_helicopter),
                getString(R.string.aprs_icon_sailboat),
                getString(R.string.aprs_icon_motorboat)
        ));
    }

    private void populateRadioOptions() {
        setDropdownOptions(R.id.voiceModeTextView,
            Arrays.asList(getResources().getStringArray(R.array.voice_mode_options)));

        AutoCompleteTextView rfPowerTextView = findViewById(R.id.rfPowerTextView);
        rfPowerTextView.setThreshold(1);
        if (hasHighLowPowerSwitch) {
            rfPowerTextView.setEnabled(true);
            rfPowerTextView.setFocusable(true);
            rfPowerTextView.setClickable(true);
            setDropdownOptions(R.id.rfPowerTextView, Arrays.asList(getResources().getStringArray(R.array.rf_power_options)));
        } else {
            rfPowerTextView.setEnabled(false);
            rfPowerTextView.setFocusable(false);
            rfPowerTextView.setClickable(false);
            rfPowerTextView.setAdapter(null);
            // Set default text to first item
            rfPowerTextView.setText(getResources().getStringArray(R.array.rf_power_options)[0], false);
        }
    }

    private void populateVersions() {
        TextView appVersionTextView = findViewById(R.id.settings_app_version);
        appVersionTextView.setText(appVersionTextView.getText() + " " + BuildConfig.VERSION_NAME);

        TextView firmwareVersionTextView = findViewById(R.id.settings_firmware_version);
        firmwareVersionTextView.setText(firmwareVersionTextView.getText() + " " +
                (firmwareVersion == -1 ? "unknown" : Integer.toString(firmwareVersion)));
    }

    private void setTextIfPresent(Map<String, String> settings, String key, int viewId) {
        if (settings.containsKey(key)) {
            this.<TextInputEditText>findViewById(viewId).setText(settings.get(key));
        }
    }

    private void setSwitchIfPresent(Map<String, String> settings, String key, int viewId) {
        if (settings.containsKey(key)) {
            this.<Switch>findViewById(viewId).setChecked(Boolean.parseBoolean(settings.get(key)));
        }
    }

    private void setDropdownIfPresent(Map<String, String> settings, String key, int viewId) {
        if (settings.containsKey(key)) {
            setDropdownValue(viewId, settings.get(key));
        }
    }

    private void setDropdownValue(int viewId, String value) {
        String dropdownValue = value;
        if ("Current".equals(dropdownValue)) {
            dropdownValue = getString(R.string.current);
        }
        this.<AutoCompleteTextView>findViewById(viewId).setText(dropdownValue, false);
    }

    private void setDropdownIfPresent(Map<String, String> settings, String key, int viewId, String suffix) {
        if (settings.containsKey(key)) {
            this.<AutoCompleteTextView>findViewById(viewId)
                .setText(String.format("%s%s", settings.get(key), suffix), false);
        }
    }

    private void populateOriginalValues(Runnable callback) {
        threadPoolExecutor.execute(() -> {
            final Map<String, String> settings = viewModel.getAppDb().appSettingDao().getAll().stream()
                .collect(Collectors.toMap(AppSetting::getName, AppSetting::getValue));
            runOnUiThread(() -> {
                String mhz = getString(R.string.mhz);
                setTextIfPresent(settings, AppSetting.SETTING_CALLSIGN, R.id.callsignTextInputEditText);
                setSwitchIfPresent(settings, AppSetting.SETTING_STICKY_PTT, R.id.stickyPTTSwitch);
                setPhysicalButtonAction(R.id.physicalButton1Action,
                    settings.get(PhysicalButtonSetting.BUTTON_1));
                setPhysicalButtonAction(R.id.physicalButton2Action,
                    settings.get(PhysicalButtonSetting.BUTTON_2));
                setSwitchIfPresent(settings, AppSetting.SETTING_DISABLE_ANIMATIONS, R.id.noAnimationsSwitch);
                setSwitchIfPresent(settings, AppSetting.SETTING_APRS_BEACON_POSITION, R.id.aprsPositionSwitch);
                String vhfBeaconFrequency = settings.get(AppSetting.SETTING_APRS_VHF_BEACON_FREQUENCY);
                if (vhfBeaconFrequency == null) {
                    // Fall back to the pre-split setting for databases that have not migrated yet.
                    vhfBeaconFrequency = settings.get(AppSetting.SETTING_APRS_BEACON_FREQUENCY);
                }
                setDropdownValue(R.id.aprsVhfBeaconFreqTextView,
                    vhfBeaconFrequency != null ? vhfBeaconFrequency : getString(R.string.current));
                setDropdownValue(R.id.aprsUhfBeaconFreqTextView,
                    settings.getOrDefault(AppSetting.SETTING_APRS_UHF_BEACON_FREQUENCY,
                        getString(R.string.current)));
                setDropdownIfPresent(settings, AppSetting.SETTING_APRS_POSITION_ACCURACY, R.id.aprsPositionAccuracyTextView);
                setDropdownIfPresent(settings, AppSetting.SETTING_APRS_ICON, R.id.aprsIconTextView);
                this.<AutoCompleteTextView>findViewById(R.id.aprsDestinationFilterTextView).setText(
                    destinationFilterLabel(
                        settings.get(AppSetting.SETTING_APRS_DESTINATION_FILTER)), false);
                this.<Switch>findViewById(R.id.aprsRetryMessagesSwitch).setChecked(
                    Boolean.parseBoolean(settings.getOrDefault(
                        AppSetting.SETTING_APRS_RETRY_MESSAGES, "true")));
                setSwitchIfPresent(settings, AppSetting.SETTING_DIGIPEAT_PACKETS, R.id.digipeatPacketsSwitch);
                setSwitchIfPresent(settings, AppSetting.SETTING_APRS_IGATE, R.id.aprsIgateSwitch);
                setSwitchIfPresent(settings, AppSetting.SETTING_APRS_IS_DISPLAY,
                    R.id.aprsIsDisplaySwitch);
                setRadioSettingsFromIntent();
                setDropdownIfPresent(settings, AppSetting.SETTING_MIN_2_M_TX_FREQ, R.id.min2mFreqTextView, mhz);
                setDropdownIfPresent(settings, AppSetting.SETTING_MAX_2_M_TX_FREQ, R.id.max2mFreqTextView, mhz);
                setDropdownIfPresent(settings, AppSetting.SETTING_MIN_70_CM_TX_FREQ, R.id.min70cmFreqTextView, mhz);
                setDropdownIfPresent(settings, AppSetting.SETTING_MAX_70_CM_TX_FREQ, R.id.max70cmFreqTextView, mhz);
                setDropdownIfPresent(settings, AppSetting.SETTING_MIC_GAIN_BOOST, R.id.micGainBoostTextView);
                String savedApiKey = settings.get(AppSetting.SETTING_REPEATERBOOK_API_TOKEN);
                repeaterBookApiKey = (savedApiKey == null || savedApiKey.trim().isEmpty())
                        ? null : savedApiKey.trim();
                callback.run();
            });
        });
    }

    private void setRadioSettingsFromIntent() {
        this.<Slider>findViewById(R.id.squelchSlider).setValue(getIntent().getIntExtra(EXTRA_SQUELCH, 0));
        this.<Switch>findViewById(R.id.emphasisSwitch).setChecked(getIntent().getBooleanExtra(EXTRA_FILTER_PRE, false));
        this.<Switch>findViewById(R.id.highpassSwitch).setChecked(getIntent().getBooleanExtra(EXTRA_FILTER_HIGH, false));
        this.<Switch>findViewById(R.id.lowpassSwitch).setChecked(getIntent().getBooleanExtra(EXTRA_FILTER_LOW, false));
        this.<AutoCompleteTextView>findViewById(R.id.bandwidthTextView)
            .setText(getIntent().getStringExtra(EXTRA_BANDWIDTH) != null ? getIntent().getStringExtra(EXTRA_BANDWIDTH) : getString(R.string.wide), false);

        String[] powerOptions = getResources().getStringArray(R.array.rf_power_options);
        if (powerOptions.length > 0) {
            this.<AutoCompleteTextView>findViewById(R.id.rfPowerTextView)
                .setText(powerOptions[getIntent().getBooleanExtra(EXTRA_RF_POWER_HIGH, true) ? 0 : Math.min(1, powerOptions.length - 1)], false);
        }

        String[] voiceModeOptions = getResources().getStringArray(R.array.voice_mode_options);
        if (voiceModeOptions.length > 0) {
            this.<AutoCompleteTextView>findViewById(R.id.voiceModeTextView)
                .setText(voiceModeOptions[getIntent().getBooleanExtra(EXTRA_FREEDV_2400B_ENABLED, false)
                    ? Math.min(1, voiceModeOptions.length - 1) : 0], false);
        }
    }

    private String destinationFilterLabel(String value) {
        if (value != null && AprsFeedPolicy.DESTINATION_MINE.equalsIgnoreCase(value)) {
            return getString(R.string.aprs_only_mine);
        }
        return getString(R.string.aprs_show_all);
    }

    public void closedCaptionsButtonClicked(View view) { // NOSONAR S1172: XML onClick signature requires View.
        try {
            startActivity(new Intent("com.android.settings.action.live_caption"));
        } catch (ActivityNotFoundException anfe) {
            CharSequence snackbarMsg = "This phone model doesn't support closed captions";
            Snackbar ccSnackbar = Snackbar.make(findViewById(R.id.settingsTopLevelView), snackbarMsg, LENGTH_LONG)
                    .setBackgroundTint(Color.rgb(140, 20, 0)).setActionTextColor(Color.WHITE).setTextColor(Color.WHITE);

            // Make the text of the snackbar larger.
            TextView snackbarActionTextView = (TextView) ccSnackbar.getView().findViewById(com.google.android.material.R.id.snackbar_action);
            snackbarActionTextView.setTextSize(20);
            TextView snackbarTextView = ccSnackbar.getView().findViewById(com.google.android.material.R.id.snackbar_text);
            snackbarTextView.setTextSize(20);

            ccSnackbar.show();
        }
    }

    public void doneButtonClicked(View view) { // NOSONAR S1172: XML onClick signature requires View.
        doneClicked = true;
        Intent data = new Intent()
            .putExtra(EXTRA_RF_POWER_HIGH, isHighPowerSelected())
            .putExtra(EXTRA_FREEDV_2400B_ENABLED, isFreeDv2400bSelected())
            .putExtra(EXTRA_BANDWIDTH, this.<AutoCompleteTextView>findViewById(R.id.bandwidthTextView).getText().toString().trim())
            .putExtra(EXTRA_SQUELCH, (int) this.<Slider>findViewById(R.id.squelchSlider).getValue())
            .putExtra(EXTRA_FILTER_PRE, this.<Switch>findViewById(R.id.emphasisSwitch).isChecked())
            .putExtra(EXTRA_FILTER_HIGH, this.<Switch>findViewById(R.id.highpassSwitch).isChecked())
            .putExtra(EXTRA_FILTER_LOW, this.<Switch>findViewById(R.id.lowpassSwitch).isChecked());
        setResult(Activity.RESULT_OK, data);
        finish();
    }

    private boolean isHighPowerSelected() {
        String[] powerOptions = getResources().getStringArray(R.array.rf_power_options);
        String selected = this.<AutoCompleteTextView>findViewById(R.id.rfPowerTextView).getText().toString().trim();
        return powerOptions.length == 0 || selected.equals(powerOptions[0]);
    }

    private boolean isFreeDv2400bSelected() {
        String[] voiceModeOptions = getResources().getStringArray(R.array.voice_mode_options);
        String selected = this.<AutoCompleteTextView>findViewById(R.id.voiceModeTextView).getText().toString().trim();
        return voiceModeOptions.length > 1 && selected.equals(voiceModeOptions[1]);
    }

    private void attachTextView(int viewId, Consumer<String> onTextChanged) {
        TextView view = findViewById(viewId);
        view.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {
                // NOOP
            }
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {
                // NOOP
            }
            @Override public void afterTextChanged(Editable s) {
                onTextChanged.accept(s.toString().trim());
            }
        });
    }

    private String extractPrefix(String text) {
        return (text != null && text.length() >= 3) ? text.substring(0, 3) : text;
    }

    private void attachSwitch(int id, Consumer<Boolean> onChange) {
        ((Switch) findViewById(id)).setOnCheckedChangeListener((buttonView, isChecked) -> onChange.accept(isChecked));
    }

    private void populatePhysicalButtonOptions() {
        List<String> actions = List.of(
            getString(R.string.physical_button_ptt),
            getString(R.string.physical_button_open_sq),
            getString(R.string.physical_button_beacon));
        setDropdownOptions(R.id.physicalButton1Action, actions);
        setDropdownOptions(R.id.physicalButton2Action, actions);
    }

    private void setPhysicalButtonAction(int id, String action) {
        int label = R.string.physical_button_ptt;
        if (PhysicalButtonSetting.OPEN_SQ.equals(action)) {
            label = R.string.physical_button_open_sq;
        } else if (PhysicalButtonSetting.BEACON.equals(action)) {
            label = R.string.physical_button_beacon;
        }
        this.<AutoCompleteTextView>findViewById(id).setText(
            getString(label), false);
    }

    private void attachPhysicalButtonAction(int id, String setting) {
        this.<AutoCompleteTextView>findViewById(id).setOnItemClickListener((parent, view, position, itemId) -> {
            String action = PhysicalButtonSetting.PTT;
            if (position == 1) {
                action = PhysicalButtonSetting.OPEN_SQ;
            } else if (position == 2) {
                action = PhysicalButtonSetting.BEACON;
            }
            saveAppSettingAsync(setting, action);
        });
    }

    private void attachListeners() {
        attachTextView(R.id.callsignTextInputEditText, text -> setCallsign(text.toUpperCase()));
        attachTextView(R.id.aprsPositionAccuracyTextView, this::setAprsPositionAccuracy);
        attachTextView(R.id.aprsIconTextView, this::setAprsIcon);
        attachTextView(R.id.aprsDestinationFilterTextView, this::setAprsDestinationFilter);
        attachSwitch(R.id.aprsRetryMessagesSwitch, this::setAprsRetryMessages);
        attachTextView(R.id.min2mFreqTextView, text -> setMin2mTxFreq(extractPrefix(text)));
        attachTextView(R.id.max2mFreqTextView, text -> setMax2mTxFreq(extractPrefix(text)));
        attachTextView(R.id.min70cmFreqTextView, text -> setMin70cmTxFreq(extractPrefix(text)));
        attachTextView(R.id.max70cmFreqTextView, text -> setMax70cmTxFreq(extractPrefix(text)));
        attachTextView(R.id.micGainBoostTextView, this::setMicGainBoost);
        attachSwitch(R.id.stickyPTTSwitch, this::setStickyPTT);
        attachPhysicalButtonAction(R.id.physicalButton1Action, PhysicalButtonSetting.BUTTON_1);
        attachPhysicalButtonAction(R.id.physicalButton2Action, PhysicalButtonSetting.BUTTON_2);
        attachSwitch(R.id.noAnimationsSwitch, this::setNoAnimations);
        attachSwitch(R.id.aprsPositionSwitch, this::setAprsBeaconPosition);
        attachTextView(R.id.aprsVhfBeaconFreqTextView, this::setAprsVhfBeaconFrequency);
        attachTextView(R.id.aprsUhfBeaconFreqTextView, this::setAprsUhfBeaconFrequency);
        attachSwitch(R.id.digipeatPacketsSwitch, this::setDigipeatPackets);
        attachSwitch(R.id.aprsIgateSwitch, this::setAprsIgate);
        attachSwitch(R.id.aprsIsDisplaySwitch, this::setAprsIsDisplay);
        attachPairingSection();
    }

    // === Radio pairing (see RadioSecurity) ===

    private boolean updatingPairingSection = false;

    private void attachPairingSection() {
        findViewById(R.id.pairButton).setOnClickListener(v -> {
            if (radioAudioService != null) {
                radioAudioService.offerPairing();
                finish();  // the instructions and the phone's prompt show on the main screen
            }
        });
        this.<Switch>findViewById(R.id.requirePairingSwitch).setOnCheckedChangeListener((b, checked) -> {
            if (updatingPairingSection || radioAudioService == null) return;
            radioAudioService.setRequirePairing(checked);
            refreshPairingSectionSoon();
        });
        findViewById(R.id.pairAnotherButton).setOnClickListener(v -> {
            if (radioAudioService == null) return;
            radioAudioService.openPairingWindow();
            new MaterialAlertDialogBuilder(this)
                .setTitle(R.string.radio_pairing)
                .setMessage(R.string.pair_another_done)
                .setPositiveButton(android.R.string.ok, null)
                .show();
        });
        findViewById(R.id.forgetPhonesButton).setOnClickListener(v -> new MaterialAlertDialogBuilder(this)
            .setTitle(R.string.forget_phones_button)
            .setMessage(R.string.forget_phones_confirm)
            .setPositiveButton(R.string.forget_phones_action, (d, w) -> {
                if (radioAudioService != null) radioAudioService.forgetAllPairedPhones();
                refreshPairingSectionSoon();
            })
            .setNegativeButton(android.R.string.cancel, null)
            .show());
        findViewById(R.id.firmwareOtaButton).setOnClickListener(v -> new MaterialAlertDialogBuilder(this)
            .setTitle(R.string.firmware_ota_title)
            .setMessage(R.string.firmware_ota_confirm)
            .setPositiveButton(R.string.firmware_ota_start, (d, w) -> {
                if (radioAudioService != null) {
                    radioAudioService.startFirmwareUpdateOverLink();
                    finish();  // progress shows on the main screen
                }
            })
            .setNegativeButton(android.R.string.cancel, null)
            .show());
        updatePairingSection();
    }

    // The radio answers asynchronously; refresh once it has had time to.
    private void refreshPairingSectionSoon() {
        findViewById(R.id.pairingStatusText).postDelayed(this::updatePairingSection, 1500);
    }

    private void updatePairingSection() {
        TextView status = findViewById(R.id.pairingStatusText);
        if (status == null) return;
        RadioAudioService service = radioAudioService;
        boolean connected = service != null && service.isRadioConnected();
        com.vagell.kv4pht.radio.RadioSecurity.Status security = connected ? service.getRadioSecurity() : null;
        boolean canPair = connected && service.canPairWithRadio();
        boolean trusted = security != null && security.isTrusted();
        if (!connected) {
            status.setText(R.string.pairing_status_no_radio);
        } else if (security == null) {
            status.setText(canPair ? R.string.pairing_status_not_paired_short : R.string.pairing_status_unsupported);
        } else {
            String phones = getResources().getQuantityString(R.plurals.pairing_phone_count,
                security.getPairedPhones(), security.getPairedPhones());
            int text = trusted
                ? (canPair ? R.string.pairing_status_paired : R.string.pairing_status_usb)
                : R.string.pairing_status_not_paired;
            status.setText(getString(text, phones));
        }
        setVisible(R.id.pairButton, canPair && !trusted);
        setVisible(R.id.requirePairingSwitch, trusted);
        setVisible(R.id.requirePairingHelpText, trusted);
        setVisible(R.id.pairAnotherButton, trusted);
        setVisible(R.id.forgetPhonesButton, trusted && security.getPairedPhones() > 0);
        setVisible(R.id.firmwareOtaButton, connected && service.canUpdateFirmwareOverLink());
        if (security != null) {
            updatingPairingSection = true;
            this.<Switch>findViewById(R.id.requirePairingSwitch).setChecked(security.isRequirePairing());
            updatingPairingSection = false;
        }
    }

    private void setVisible(int id, boolean visible) {
        findViewById(id).setVisibility(visible ? View.VISIBLE : View.GONE);
    }

    private void saveAppSettingAsync(String key, String value) {
        threadPoolExecutor.execute(() -> viewModel.getAppDb().saveAppSetting(key, value));
    }

    private void setAprsBeaconPosition(boolean enabled) {
        saveAppSettingAsync(AppSetting.SETTING_APRS_BEACON_POSITION, Boolean.toString(enabled));
        if (enabled && checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION)
                != PackageManager.PERMISSION_GRANTED) {
            return;
        }
        if (radioAudioService != null) {
            radioAudioService.setAprsBeaconPosition(enabled);
        }
    }

    private void setAprsVhfBeaconFrequency(String freq) {
        String frequency = normalizeBeaconFrequency(freq);
        saveAppSettingAsync(AppSetting.SETTING_APRS_VHF_BEACON_FREQUENCY, frequency);
        if (radioAudioService != null) {
            radioAudioService.setAprsVhfBeaconFrequency(frequency);
        }
    }

    private void setAprsUhfBeaconFrequency(String freq) {
        String frequency = normalizeBeaconFrequency(freq);
        saveAppSettingAsync(AppSetting.SETTING_APRS_UHF_BEACON_FREQUENCY, frequency);
        if (radioAudioService != null) {
            radioAudioService.setAprsUhfBeaconFrequency(frequency);
        }
    }

    private String normalizeBeaconFrequency(String freq) {
        return getString(R.string.current).equals(freq) ? "Current" : freq;
    }

    private void setAprsPositionAccuracy(String accuracy) {
        saveAppSettingAsync(AppSetting.SETTING_APRS_POSITION_ACCURACY, accuracy);
        if (radioAudioService != null) {
            radioAudioService.setAprsPositionAccuracy(accuracy.equals(getString(R.string.exact))
                ? RadioAudioService.APRS_POSITION_EXACT
                : RadioAudioService.APRS_POSITION_APPROX);
        }
    }

    private void setAprsIcon(String icon) {
        saveAppSettingAsync(AppSetting.SETTING_APRS_ICON, icon);
        if (radioAudioService != null) {
            radioAudioService.setAprsPositionIcon(getAPRSIconFromSettingChoice(getResources(), icon));
        }
    }

    private void setAprsDestinationFilter(String destinationFilter) {
        String value = getString(R.string.aprs_only_mine).equals(destinationFilter)
            ? AprsFeedPolicy.DESTINATION_MINE : AprsFeedPolicy.DESTINATION_ALL;
        saveAppSettingAsync(AppSetting.SETTING_APRS_DESTINATION_FILTER, value);
        if (radioAudioService != null) {
            radioAudioService.setAprsDestinationFilter(value);
        }
    }

    private void setAprsRetryMessages(boolean enabled) {
        saveAppSettingAsync(AppSetting.SETTING_APRS_RETRY_MESSAGES, Boolean.toString(enabled));
        if (radioAudioService != null) radioAudioService.setAprsRetryMessagesEnabled(enabled);
    }

    private void setAprsIgate(boolean enabled) {
        saveAppSettingAsync(AppSetting.SETTING_APRS_IGATE, Boolean.toString(enabled));
        if (radioAudioService != null) radioAudioService.setAprsIgateEnabled(enabled);
    }

    private void setAprsIsDisplay(boolean enabled) {
        saveAppSettingAsync(AppSetting.SETTING_APRS_IS_DISPLAY, Boolean.toString(enabled));
        if (radioAudioService != null) radioAudioService.setAprsIsDisplayEnabled(enabled);
    }

    private void setMin2mTxFreq(String freq) {
        saveAppSettingAsync(AppSetting.SETTING_MIN_2_M_TX_FREQ, freq);
    }

    private void setMax2mTxFreq(String freq) {
        saveAppSettingAsync(AppSetting.SETTING_MAX_2_M_TX_FREQ, freq);
    }

    private void setMin70cmTxFreq(String freq) {
        saveAppSettingAsync(AppSetting.SETTING_MIN_70_CM_TX_FREQ, freq);
    }

    private void setMax70cmTxFreq(String freq) {
        saveAppSettingAsync(AppSetting.SETTING_MAX_70_CM_TX_FREQ, freq);
    }

    private void setMicGainBoost(String level) {
        saveAppSettingAsync(AppSetting.SETTING_MIC_GAIN_BOOST, level);
    }

    private void setRepeaterBookApiKey(String apiKey) {
        String trimmedKey = apiKey == null ? "" : apiKey.trim();
        repeaterBookApiKey = trimmedKey.isEmpty() ? null : trimmedKey;
        threadPoolExecutor.execute(() -> {
            if (trimmedKey.isEmpty()) {
                RepeaterBookTokenStore.clearToken(viewModel.getAppDb());
            } else {
                RepeaterBookTokenStore.saveToken(viewModel.getAppDb(), trimmedKey);
            }
        });
    }

    /**
     * Shows a dialog for viewing and editing the RepeaterBook API key. The key is
     * stored in Room like every other setting, so it can be copied to another device.
     */
    public void repeaterBookApiKeyButtonClicked(View view) { // NOSONAR S1172: XML onClick signature requires View.
        View content = getLayoutInflater().inflate(R.layout.dialog_repeaterbook_api_key, null);
        TextInputEditText apiKeyEditText = content.findViewById(R.id.repeaterBookApiKeyEditText);
        apiKeyEditText.setText(repeaterBookApiKey == null ? "" : repeaterBookApiKey);

        AlertDialog apiKeyDialog = new MaterialAlertDialogBuilder(this)
            .setTitle(R.string.repeaterbook_api_key)
            .setView(content)
            .setNegativeButton(R.string.cancel_display, (dialog, which) -> dialog.dismiss())
            .setPositiveButton(R.string.save_display, (dialog, which) -> {
                CharSequence editedKey = apiKeyEditText.getText();
                setRepeaterBookApiKey(editedKey == null ? "" : editedKey.toString());
            })
            .create();

        // Let the dialog fill the screen width so a full API key fits on one line.
        apiKeyDialog.setOnShowListener(dialog -> {
            Window window = apiKeyDialog.getWindow();
            if (window != null) {
                window.setLayout(WindowManager.LayoutParams.MATCH_PARENT,
                        WindowManager.LayoutParams.WRAP_CONTENT);
            }
        });
        apiKeyDialog.show();
    }

    private void setCallsign(String callsign) {
        saveAppSettingAsync(AppSetting.SETTING_CALLSIGN, callsign);
    }

    private void setStickyPTT(boolean enabled) {
        saveAppSettingAsync(AppSetting.SETTING_STICKY_PTT, Boolean.toString(enabled));
    }

    private void setNoAnimations(boolean enabled) {
        saveAppSettingAsync(AppSetting.SETTING_DISABLE_ANIMATIONS, Boolean.toString(enabled));
    }

    private void setDigipeatPackets(boolean enabled) {
        saveAppSettingAsync(AppSetting.SETTING_DIGIPEAT_PACKETS, Boolean.toString(enabled));
        if (radioAudioService != null) {
            radioAudioService.setDigipeatPackets(enabled);
        }
    }

    public static APRSIconType getAPRSIconFromSettingChoice(Resources resources, String choice) {
        if (choice != null) {
            for (int i = 0; i < APRS_ICON_CHOICE_RESOURCES.length; i++) {
                if (resources.getString(APRS_ICON_CHOICE_RESOURCES[i]).equals(choice)) {
                    return APRS_ICON_TYPES[i];
                }
            }
        }
        return APRSIconType.T_PHONE;
    }
}
