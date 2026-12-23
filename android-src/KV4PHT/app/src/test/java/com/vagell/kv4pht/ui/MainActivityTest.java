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

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import android.Manifest;
import android.content.Intent;
import android.net.Uri;
import android.view.View;
import android.widget.Spinner;
import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.view.menu.MenuBuilder;
import androidx.recyclerview.widget.RecyclerView;
import com.google.android.material.snackbar.Snackbar;
import com.vagell.kv4pht.R;
import com.vagell.kv4pht.firmware.HardwareConfigCatalog;
import com.vagell.kv4pht.radio.RadioAudioService;
import com.vagell.kv4pht.radio.Protocol;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.HashSet;
import java.util.Set;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.Shadows;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowDialog;
import org.robolectric.shadows.ShadowLooper;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 28)
public class MainActivityTest {
    @Test public void initialScrollFinishesOnlyAtActualBottom() {
        assertFalse(MainActivity.isAprsBottomVisible(20, 16, 400, 500));
        assertFalse(MainActivity.isAprsBottomVisible(20, 19, 600, 500));
        assertTrue(MainActivity.isAprsBottomVisible(20, 19, 500, 500));
        assertFalse(MainActivity.isAprsBottomVisible(0, RecyclerView.NO_POSITION, 0, 500));
    }

    @Test public void aprsListAtBottomAutoFollows() {
        assertTrue(MainActivity.isAprsBottomVisible(10, 9, 500, 500));
        assertTrue(MainActivity.isAprsBottomVisible(10, 9, 490, 500));
    }

    @Test public void aprsListAwayFromBottomKeepsReadingPosition() {
        assertFalse(MainActivity.isAprsBottomVisible(10, 6, 500, 500));
        assertFalse(MainActivity.isAprsBottomVisible(10, 7, 500, 500));
        assertFalse(MainActivity.isAprsBottomVisible(10, 8, 500, 500));
        assertFalse(MainActivity.isAprsBottomVisible(10, 9, 501, 500));
        assertFalse(MainActivity.isAprsBottomVisible(10, RecyclerView.NO_POSITION, 500, 500));
        assertFalse(MainActivity.isAprsBottomVisible(1, RecyclerView.NO_POSITION, 500, 500));
    }

    @Test public void manualBeaconShowsFrequencyErrorBeforeLocationLookup() throws Exception {
        MainActivity activity = Robolectric.buildActivity(MainActivity.class).get();
        activity.setContentView(R.layout.activity_main);
        Field callsign = MainActivity.class.getDeclaredField("callsign");
        callsign.setAccessible(true);
        callsign.set(activity, "VK3TEST");
        Field service = MainActivity.class.getDeclaredField("radioAudioService");
        service.setAccessible(true);
        service.set(activity, new RadioAudioService() {
            @Override public boolean canTransmitPositionBeacon() { return false; }
        });

        activity.singleBeaconButtonClicked(null);
        ShadowLooper.idleMainLooper();
        android.widget.TextView message = activity.findViewById(com.google.android.material.R.id.snackbar_text);
        assertEquals(activity.getString(R.string.can_t_tx_outside_ham_band), message.getText().toString());
    }

    @Test public void moreMenuItemsAreSplitIntoDividerGroups() {
        MainActivity activity = Robolectric.buildActivity(MainActivity.class).get();
        MenuBuilder menu = new MenuBuilder(activity);
        activity.getMenuInflater().inflate(R.menu.more_menu, menu);

        Set<Integer> groupIds = new HashSet<>();
        for (int i = 0; i < menu.size(); i++) {
            groupIds.add(menu.getItem(i).getGroupId());
        }
        assertEquals(4, groupIds.size());
        assertEquals(R.id.settings, menu.getItem(0).getItemId());
        assertEquals(R.id.connect_radio, menu.getItem(1).getItemId());
        assertEquals(R.id.flash_firmware, menu.getItem(3).getItemId());
        assertEquals(R.id.write_nvs, menu.getItem(4).getItemId());
    }

    @Test public void writeNvsDialogRequiresSelectionsAndSendsTheSelectedTemplate() throws Exception {
        MainActivity activity = Robolectric.buildActivity(MainActivity.class).get();
        activity.setContentView(R.layout.activity_main);
        final Protocol.HardwareConfig[] sent = new Protocol.HardwareConfig[1];
        Field serviceField = MainActivity.class.getDeclaredField("radioAudioService");
        serviceField.setAccessible(true);
        serviceField.set(activity, new RadioAudioService() {
            @Override public boolean canWriteNvsConfig() { return true; }
            @Override public void sendHardwareConfig(Protocol.HardwareConfig config,
                    HardwareConfigTarget target, java.util.function.Consumer<Boolean> onSent) {
                sent[0] = config;
                onSent.accept(true);
            }
        });

        View dialogView = activity.getLayoutInflater().inflate(R.layout.dialog_write_nvs, null);
        AlertDialog dialog = new AlertDialog.Builder(activity)
                .setView(dialogView)
                .setPositiveButton(R.string.write_nvs_button, null)
                .create();
        dialog.show();
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setEnabled(false);
        Method populate = MainActivity.class.getDeclaredMethod("populateWriteNvsDialog",
                AlertDialog.class, View.class, HardwareConfigCatalog.class,
                RadioAudioService.HardwareConfigTarget.class);
        populate.setAccessible(true);
        populate.invoke(activity, dialog, dialogView, HardwareConfigCatalog.loadBundled(activity), null);
        ShadowLooper.idleMainLooper();
        assertEquals(View.GONE, dialogView.findViewById(R.id.writeNvsLoading).getVisibility());
        assertEquals(View.VISIBLE, dialogView.findViewById(R.id.writeNvsSelection).getVisibility());
        assertFalse(dialog.getButton(AlertDialog.BUTTON_POSITIVE).isEnabled());

        Spinner pcb = dialog.findViewById(R.id.writeNvsPcbVersion);
        Spinner band = dialog.findViewById(R.id.writeNvsBand);
        pcb.setSelection(2);
        band.setSelection(2);
        ShadowLooper.idleMainLooper();
        assertTrue(dialog.getButton(AlertDialog.BUTTON_POSITIVE).isEnabled());
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).performClick();
        ShadowLooper.idleMainLooper();
        assertNotNull(sent[0]);
        assertEquals(4, sent[0].getPinSq());
        assertEquals(6, sent[0].getVolume());
        assertEquals(1, sent[0].getRfModuleType());
    }

    @Test public void firmwareVersionSnackbarsOfferTheFlasher() throws Exception {
        MainActivity activity = Robolectric.buildActivity(MainActivity.class).get();
        activity.setContentView(R.layout.activity_main);
        Method show = MainActivity.class.getDeclaredMethod("showVersionSnackbar", int.class);
        show.setAccessible(true);
        Field field = MainActivity.class.getDeclaredField("versionSnackbar");
        field.setAccessible(true);

        for (int version : new int[]{-1, 18}) {
            show.invoke(activity, version);
            Snackbar snackbar = (Snackbar) field.get(activity);
            android.widget.TextView action = snackbar.getView().findViewById(
                    com.google.android.material.R.id.snackbar_action);
            assertEquals(activity.getString(R.string.update_now_action), action.getText().toString());
        }
    }

    @Test public void flashConfirmationDefaultsToKeepingNvsAndPassesEraseChoice() throws Exception {
        MainActivity activity = Robolectric.buildActivity(MainActivity.class).get();
        activity.setContentView(R.layout.activity_main);
        Field serviceField = MainActivity.class.getDeclaredField("radioAudioService");
        serviceField.setAccessible(true);
        serviceField.set(activity, new RadioAudioService() {
            @Override public String captureFirmwareFlashTarget() { return "original-radio"; }
            @Override public void prepareFirmwareFlashing(String target,
                    java.util.function.Consumer<String> onPrepared) {
                onPrepared.accept(target);
            }
        });

        Method show = MainActivity.class.getDeclaredMethod("startFirmwareActivity");
        show.setAccessible(true);
        show.invoke(activity);
        AlertDialog dialog = (AlertDialog) ShadowDialog.getLatestDialog();
        assertNotNull(dialog);
        com.google.android.material.checkbox.MaterialCheckBox eraseFlash =
                dialog.findViewById(R.id.eraseFlashCheckbox);
        assertNotNull(eraseFlash);
        assertFalse(eraseFlash.isChecked());
        eraseFlash.performClick();
        assertTrue(eraseFlash.isChecked());

        dialog.getButton(AlertDialog.BUTTON_POSITIVE).performClick();
        ShadowLooper.idleMainLooper();
        org.robolectric.shadows.ShadowActivity.IntentForResult launched =
                Shadows.shadowOf(activity).getNextStartedActivityForResult();
        assertNotNull(launched);
        assertTrue(launched.intent.getBooleanExtra(FirmwareActivity.EXTRA_ERASE_FLASH, false));
        assertEquals("original-radio", launched.intent.getStringExtra(FirmwareActivity.EXTRA_TARGET));
        assertEquals(new android.content.ComponentName(activity, FirmwareActivity.class),
                launched.intent.getComponent());
    }

    @Test public void firmwareActivityIsNotExported() throws Exception {
        MainActivity activity = Robolectric.buildActivity(MainActivity.class).get();
        android.content.pm.ActivityInfo info = activity.getPackageManager().getActivityInfo(
                new android.content.ComponentName(activity, FirmwareActivity.class), 0);
        assertFalse(info.exported);
    }

    @Test public void communityHelpDialogOpensDiscordInvite() throws Exception {
        MainActivity activity = Robolectric.buildActivity(MainActivity.class).get();
        activity.setContentView(R.layout.activity_main);
        Method show = MainActivity.class.getDeclaredMethod("showCommunityHelpDialog");
        show.setAccessible(true);
        show.invoke(activity);
        ShadowLooper.idleMainLooper();

        AlertDialog dialog = (AlertDialog) ShadowDialog.getLatestDialog();
        assertNotNull(dialog);
        android.widget.TextView message = dialog.findViewById(android.R.id.message);
        assertEquals(activity.getString(R.string.community_help_message), message.getText().toString());

        dialog.getButton(AlertDialog.BUTTON_POSITIVE).performClick();
        ShadowLooper.idleMainLooper();
        Intent opened = Shadows.shadowOf(activity).getNextStartedActivity();
        assertNotNull(opened);
        assertEquals(Intent.ACTION_VIEW, opened.getAction());
        assertEquals(Uri.parse("https://kv4p.com/discord.html"), opened.getData());
    }

    @Test public void missingRadioSnackbarTracksBottomNavigation() throws Exception {
        MainActivity activity = Robolectric.buildActivity(MainActivity.class).get();
        activity.setContentView(R.layout.activity_main);
        Method show = MainActivity.class.getDeclaredMethod("showUSBSnackbar");
        show.setAccessible(true);
        show.invoke(activity);
        Field field = MainActivity.class.getDeclaredField("usbSnackbar");
        field.setAccessible(true);
        Snackbar snackbar = (Snackbar) field.get(activity);
        assertTrue(snackbar.isAnchorViewLayoutListenerEnabled());
    }

    @Test public void manualBeaconWithAllowedFrequencyRequestsLocation() throws Exception {
        MainActivity activity = Robolectric.buildActivity(MainActivity.class).get();
        activity.setContentView(R.layout.activity_main);
        Shadows.shadowOf(activity.getApplication()).grantPermissions(Manifest.permission.ACCESS_FINE_LOCATION);
        Field callsign = MainActivity.class.getDeclaredField("callsign");
        callsign.setAccessible(true);
        callsign.set(activity, "VK3TEST");
        boolean[] sent = {false};
        Field service = MainActivity.class.getDeclaredField("radioAudioService");
        service.setAccessible(true);
        service.set(activity, new RadioAudioService() {
            @Override public boolean canTransmitPositionBeacon() { return true; }
            @Override public void sendPositionBeacon() { sent[0] = true; }
        });

        activity.singleBeaconButtonClicked(null);
        assertTrue(sent[0]);
    }
}
