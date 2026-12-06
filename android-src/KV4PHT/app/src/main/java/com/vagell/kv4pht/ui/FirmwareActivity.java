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
import android.content.Intent;
import android.graphics.Color;
import android.os.Bundle;
import android.text.Editable;
import android.text.TextWatcher;
import android.util.Log;
import android.view.View;
import android.view.WindowManager;
import android.widget.ArrayAdapter;
import android.widget.AutoCompleteTextView;
import android.widget.TextView;

import androidx.appcompat.app.AppCompatActivity;

import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.google.android.material.progressindicator.CircularProgressIndicator;
import com.google.android.material.snackbar.Snackbar;
import com.hoho.android.usbserial.driver.UsbSerialPort;

import com.vagell.kv4pht.R;
import com.vagell.kv4pht.firmware.FirmwareUtils;
import com.vagell.kv4pht.firmware.NvsConfig;
import com.vagell.kv4pht.radio.NvsStatus;
import com.vagell.kv4pht.radio.RadioServiceConnector;

import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import static com.google.android.material.snackbar.BaseTransientBottomBar.LENGTH_INDEFINITE;


public class FirmwareActivity extends AppCompatActivity {

    public static final String EXTRA_NVS_FLASHED = "nvsFlashed";

    private static final NvsConfig.PcbVersion[] PCB_VERSIONS = {
            NvsConfig.PcbVersion.V1X,
            NvsConfig.PcbVersion.V2ABC,
            NvsConfig.PcbVersion.V2DE
    };

    private static final NvsConfig.Band[] BANDS = {
            NvsConfig.Band.VHF,
            NvsConfig.Band.UHF
    };

    private final ExecutorService executor = Executors.newFixedThreadPool(2);
    private Snackbar errorSnackbar;
    private RadioServiceConnector serviceConnector;
    private Future<?> flashingTask;

    private CircularProgressIndicator progressIndicator;
    private TextView firmwareStatusText;
    private View instructionText1;
    private View instructionImage;
    private View instructionText2;
    private View firmwareButtons;
    private View topLevelView;
    private View nvsSetupPanel;
    private TextView nvsSetupDescription;
    private AutoCompleteTextView pcbVersionDropdown;
    private AutoCompleteTextView bandDropdown;
    private View flashButton;

    private UsbSerialPort serialPort;
    private NvsConfig.PcbVersion selectedPcbVersion;
    private NvsConfig.Band selectedBand;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_firmware);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        serviceConnector = new RadioServiceConnector(this);
        firmwareStatusText = findViewById(R.id.firmwareStatusText);
        progressIndicator = findViewById(R.id.firmwareProgressIndicator);
        instructionText1 = findViewById(R.id.firmwareInstructionText1);
        instructionImage = findViewById(R.id.firmwareInstructionImage);
        instructionText2 = findViewById(R.id.firmwareInstructionText2);
        firmwareButtons = findViewById(R.id.firmwareButtons);
        topLevelView = findViewById(R.id.firmwareTopLevelView);
        nvsSetupPanel = findViewById(R.id.firmwareNvsSetupPanel);
        nvsSetupDescription = findViewById(R.id.firmwareNvsSetupDescription);
        pcbVersionDropdown = findViewById(R.id.firmwarePcbVersionDropdown);
        bandDropdown = findViewById(R.id.firmwareBandDropdown);
        flashButton = findViewById(R.id.firmwareFlashButton);
        populateNvsDropdowns();
    }

    @Override
    protected void onStart() {
        super.onStart();
        serviceConnector.bind(service -> {
            serialPort = service.getSerialPort();
            if (service.shouldFlashNvsConfig()) {
                showNvsSetup(service.getNvsStatus());
            } else {
                startFlashing(serialPort, null);
            }
        });
    }

    @Override
    protected void onStop() {
        super.onStop();
        serviceConnector.unbind();
        if (errorSnackbar != null) errorSnackbar.dismiss();
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        executor.shutdownNow();
    }

    // The View parameter is required by the XML android:onClick contract.
    @SuppressWarnings("java:S1172")
    public void firmwareCancelButtonClicked(View view) {
        if (flashingTask != null) {
            flashingTask.cancel(true); // sends an interrupt
        }
        setResult(Activity.RESULT_CANCELED);
        finish();
    }

    // The View parameter is required by the XML android:onClick contract.
    @SuppressWarnings("java:S1172")
    public void firmwareFlashButtonClicked(View view) {
        if (selectedPcbVersion == null || selectedBand == null) {
            return;
        }
        NvsConfig nvsConfig = new NvsConfig(selectedPcbVersion, selectedBand);
        new MaterialAlertDialogBuilder(this)
                .setTitle(getString(R.string.flash_firmware_and_nvs_title))
                .setMessage(getString(R.string.flash_firmware_and_nvs_message))
                .setPositiveButton(getString(R.string.flash_firmware_and_nvs_confirm_button),
                        (dialog, which) -> startFlashing(serialPort, nvsConfig))
                .setNegativeButton(getString(R.string.cancel_display), (dialog, which) -> {
                    // Do nothing.
                })
                .show();
    }

    private void populateNvsDropdowns() {
        ArrayAdapter<String> pcbAdapter = new ArrayAdapter<>(this, R.layout.dropdown_item,
                List.of(
                        getString(R.string.pcb_version_v1x),
                        getString(R.string.pcb_version_v2abc),
                        getString(R.string.pcb_version_v2de)));
        pcbVersionDropdown.setAdapter(pcbAdapter);
        pcbVersionDropdown.setOnItemClickListener((parent, view, position, id) -> {
            if (position >= 0 && position < PCB_VERSIONS.length) {
                selectedPcbVersion = PCB_VERSIONS[position];
                updateFlashButtonState();
            }
        });

        ArrayAdapter<String> bandAdapter = new ArrayAdapter<>(this, R.layout.dropdown_item,
                List.of(
                        getString(R.string.band_vhf_option),
                        getString(R.string.band_uhf_option)));
        bandDropdown.setAdapter(bandAdapter);
        bandDropdown.setOnItemClickListener((parent, view, position, id) -> {
            if (position >= 0 && position < BANDS.length) {
                selectedBand = BANDS[position];
                updateFlashButtonState();
            }
        });

        // AutoCompleteTextView can clear its text without firing an item click (for example,
        // when the user deletes the selection). Keep the button state in sync.
        TextWatcher selectionWatcher = new TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence s, int start, int count, int after) {
            }

            @Override
            public void onTextChanged(CharSequence s, int start, int before, int count) {
                if (s.length() == 0) {
                    if (pcbVersionDropdown.getText().length() == 0) {
                        selectedPcbVersion = null;
                    }
                    if (bandDropdown.getText().length() == 0) {
                        selectedBand = null;
                    }
                    updateFlashButtonState();
                }
            }

            @Override
            public void afterTextChanged(Editable s) {
            }
        };
        pcbVersionDropdown.addTextChangedListener(selectionWatcher);
        bandDropdown.addTextChangedListener(selectionWatcher);
        updateFlashButtonState();
    }

    private void updateFlashButtonState() {
        flashButton.setEnabled(selectedPcbVersion != null && selectedBand != null);
    }

    private void showNvsSetup(NvsStatus nvsStatus) {
        nvsSetupPanel.setVisibility(View.VISIBLE);
        firmwareStatusText.setVisibility(View.GONE);
        progressIndicator.setVisibility(View.GONE);
        instructionText1.setVisibility(View.GONE);
        instructionImage.setVisibility(View.GONE);
        instructionText2.setVisibility(View.GONE);
        firmwareButtons.setVisibility(View.VISIBLE);
        flashButton.setVisibility(View.VISIBLE);
        nvsSetupDescription.setText(nvsStatus == NvsStatus.MISSING
                ? R.string.nvs_setup_description_missing
                : R.string.nvs_setup_description_outdated);
        pcbVersionDropdown.setText("", false);
        bandDropdown.setText("", false);
        selectedPcbVersion = null;
        selectedBand = null;
        updateFlashButtonState();
    }

    private void setStatusText(String text) {
        firmwareStatusText.setText(text);
    }

    private void startFlashing(UsbSerialPort serialPort, NvsConfig nvsConfig) {
        if (FirmwareUtils.isFlashing() || serialPort == null) {
            Log.w("FirmwareActivity", "Flashing already in progress or serialPort is null.");
            return;
        }
        updateInitialUi();
        flashingTask = executor.submit(() -> FirmwareUtils.flashFirmware(
            this,
            serialPort,
            nvsConfig,
            new FirmwareUtils.FirmwareCallback() {
                @Override
                public void connectedToBootloader() {
                    runOnUiThread(() -> {
                        setStatusText(progressText(0, nvsConfig != null));
                        toggleInstructionViews(false);
                        firmwareButtons.setVisibility(View.GONE);
                        instructionText2.setVisibility(View.VISIBLE);
                        progressIndicator.setIndeterminate(false);
                        progressIndicator.setProgress(0);
                    });
                }
                @Override
                public void reportProgress(int percent) {
                    runOnUiThread(() -> {
                        setStatusText(progressText(percent, nvsConfig != null));
                        progressIndicator.setProgress(percent);
                    });
                }
                @Override
                public void doneFlashing(boolean success) {
                    Log.d("FirmwareActivity", "Flashing done: " + success);
                    if (success) {
                        Intent result = new Intent();
                        result.putExtra(EXTRA_NVS_FLASHED, nvsConfig != null);
                        setResult(Activity.RESULT_OK, result);
                        finish();
                    } else {
                        showErrorSnackBar(serialPort, nvsConfig);
                    }
                }
            }));
    }

    private String progressText(int percent, boolean withNvs) {
        return getString(withNvs
                ? R.string.updating_radio_percent
                : R.string.flashing_firmware_percent, percent);
    }

    private void updateInitialUi() {
        nvsSetupPanel.setVisibility(View.GONE);
        firmwareStatusText.setVisibility(View.VISIBLE);
        progressIndicator.setVisibility(View.VISIBLE);
        setStatusText(getString(R.string.connecting_to_bootloader_display));
        toggleInstructionViews(true);
        firmwareButtons.setVisibility(View.VISIBLE);
        flashButton.setVisibility(View.GONE);
        instructionText2.setVisibility(View.GONE);
        progressIndicator.setIndeterminate(true);
    }

    private void toggleInstructionViews(boolean showInitial) {
        instructionText1.setVisibility(showInitial ? View.VISIBLE : View.GONE);
        instructionImage.setVisibility(showInitial ? View.VISIBLE : View.GONE);
    }

    private void showErrorSnackBar(UsbSerialPort port, NvsConfig nvsConfig) {
        errorSnackbar = Snackbar.make(topLevelView, getString(R.string.firmware_flash_failed), LENGTH_INDEFINITE)
            .setBackgroundTint(Color.rgb(140, 20, 0))
            .setTextColor(Color.WHITE)
            .setActionTextColor(Color.WHITE)
            .setAction(getString(R.string.retry_display), v -> {
                errorSnackbar.dismiss();
                startFlashing(port, nvsConfig);
            });
        View snackbarView = errorSnackbar.getView();
        TextView text = snackbarView.findViewById(com.google.android.material.R.id.snackbar_text);
        TextView action = snackbarView.findViewById(com.google.android.material.R.id.snackbar_action);
        text.setTextSize(20);
        action.setTextSize(20);
        errorSnackbar.show();
    }
}