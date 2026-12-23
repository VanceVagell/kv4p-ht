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
import android.util.Log;
import android.view.View;
import android.view.WindowManager;
import android.widget.TextView;

import androidx.appcompat.app.AppCompatActivity;

import com.google.android.material.progressindicator.CircularProgressIndicator;
import com.google.android.material.snackbar.Snackbar;
import com.hoho.android.usbserial.driver.UsbSerialPort;

import com.vagell.kv4pht.R;
import com.vagell.kv4pht.firmware.FirmwareUtils;
import com.vagell.kv4pht.radio.RadioServiceConnector;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import static com.google.android.material.snackbar.BaseTransientBottomBar.LENGTH_INDEFINITE;


public class FirmwareActivity extends AppCompatActivity {

    public static final String EXTRA_ERASE_FLASH = "com.vagell.kv4pht.EXTRA_ERASE_FLASH";
    public static final String EXTRA_TARGET = "com.vagell.kv4pht.EXTRA_FLASH_TARGET";
    public static final String EXTRA_TARGET_CHANGED = "com.vagell.kv4pht.EXTRA_FLASH_TARGET_CHANGED";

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
    private UsbSerialPort serialPort;
    private boolean eraseFlash;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_firmware);
        eraseFlash = getIntent().getBooleanExtra(EXTRA_ERASE_FLASH, false);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        serviceConnector = new RadioServiceConnector(this);
        firmwareStatusText = findViewById(R.id.firmwareStatusText);
        progressIndicator = findViewById(R.id.firmwareProgressIndicator);
        instructionText1 = findViewById(R.id.firmwareInstructionText1);
        instructionImage = findViewById(R.id.firmwareInstructionImage);
        instructionText2 = findViewById(R.id.firmwareInstructionText2);
        firmwareButtons = findViewById(R.id.firmwareButtons);
        topLevelView = findViewById(R.id.firmwareTopLevelView);
    }

    @Override
    protected void onStart() {
        super.onStart();
        serviceConnector.bind(service -> {
            serialPort = service.getPreparedFirmwareSerialPort(getIntent().getStringExtra(EXTRA_TARGET));
            if (serialPort == null) {
                setResult(Activity.RESULT_CANCELED,
                        new Intent().putExtra(EXTRA_TARGET_CHANGED, true));
                finish();
                return;
            }
            startFlashing(serialPort);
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

    private void setStatusText(String text) {
        firmwareStatusText.setText(text);
    }

    private void startFlashing(UsbSerialPort serialPort) {
        if (FirmwareUtils.isFlashing() || serialPort == null) {
            Log.w("FirmwareActivity", "Flashing already in progress or serialPort is null.");
            return;
        }
        updateInitialUi();
        flashingTask = executor.submit(() -> FirmwareUtils.flashFirmware(
            this,
            serialPort,
            eraseFlash,
            new FirmwareUtils.FirmwareCallback() {
                @Override
                public void connectedToBootloader() {
                    runOnUiThread(() -> {
                        setStatusText(progressText(0));
                        toggleInstructionViews(false);
                        firmwareButtons.setVisibility(View.GONE);
                        instructionText2.setVisibility(View.VISIBLE);
                        progressIndicator.setIndeterminate(false);
                        progressIndicator.setProgress(0);
                    });
                }
                @Override
                public void erasingFlash() {
                    runOnUiThread(() -> {
                        setStatusText(getString(R.string.erasing_flash_display));
                        progressIndicator.setIndeterminate(true);
                    });
                }
                @Override
                public void reportProgress(int percent) {
                    runOnUiThread(() -> {
                        setStatusText(progressText(percent));
                        progressIndicator.setIndeterminate(false);
                        progressIndicator.setProgress(percent);
                    });
                }
                @Override
                public void doneFlashing(boolean success) {
                    Log.d("FirmwareActivity", "Flashing done: " + success);
                    runOnUiThread(() -> {
                        if (success) {
                            setResult(Activity.RESULT_OK,
                                    new Intent().putExtra(EXTRA_ERASE_FLASH, eraseFlash));
                            finish();
                        } else {
                            showErrorSnackBar(serialPort);
                        }
                    });
                }
            }));
    }

    private String progressText(int percent) {
        return getString(R.string.flashing_firmware_percent, percent);
    }

    private void updateInitialUi() {
        firmwareStatusText.setVisibility(View.VISIBLE);
        progressIndicator.setVisibility(View.VISIBLE);
        setStatusText(getString(R.string.connecting_to_bootloader_display));
        toggleInstructionViews(true);
        firmwareButtons.setVisibility(View.VISIBLE);
        instructionText2.setVisibility(View.GONE);
        progressIndicator.setIndeterminate(true);
    }

    private void toggleInstructionViews(boolean showInitial) {
        instructionText1.setVisibility(showInitial ? View.VISIBLE : View.GONE);
        instructionImage.setVisibility(showInitial ? View.VISIBLE : View.GONE);
    }

    private void showErrorSnackBar(UsbSerialPort port) {
        errorSnackbar = Snackbar.make(topLevelView, getString(R.string.firmware_flash_failed), LENGTH_INDEFINITE)
            .setBackgroundTint(Color.rgb(140, 20, 0))
            .setTextColor(Color.WHITE)
            .setActionTextColor(Color.WHITE)
            .setAction(getString(R.string.retry_display), v -> {
                errorSnackbar.dismiss();
                startFlashing(port);
            });
        View snackbarView = errorSnackbar.getView();
        TextView text = snackbarView.findViewById(com.google.android.material.R.id.snackbar_text);
        TextView action = snackbarView.findViewById(com.google.android.material.R.id.snackbar_action);
        text.setTextSize(20);
        action.setTextSize(20);
        errorSnackbar.show();
    }
}
