/*
kv4p HT (see http://kv4p.com)
Copyright (C) 2026 Vance Vagell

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

import androidx.appcompat.app.AlertDialog;

import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.vagell.kv4pht.R;
import com.vagell.kv4pht.radio.RadioAudioService;

import java.util.function.Supplier;

/**
 * Pairing this phone with the radio: how to read the passkey the radio's LED
 * blinks, then Android's own Bluetooth prompt asks for it (see RadioSecurity).
 */
final class PairingDialogs {
    private final Activity activity;
    private final Supplier<RadioAudioService> service;
    private AlertDialog shown;

    PairingDialogs(Activity activity, Supplier<RadioAudioService> service) {
        this.activity = activity;
        this.service = service;
    }

    /** Explains pairing and offers to start. {@code required}: the radio refused us. */
    void offer(boolean required) {
        dismiss();
        RadioAudioService s = service.get();
        if (s == null || !s.canPairWithRadio()) {
            show(R.string.pairing_title, activity.getString(R.string.pairing_unavailable));
            return;
        }
        shown = new MaterialAlertDialogBuilder(activity)
            .setTitle(required ? R.string.pairing_required_title : R.string.pairing_title)
            .setMessage(R.string.pairing_instructions)
            .setPositiveButton(R.string.pairing_action, (d, w) -> {
                shown = null;
                RadioAudioService current = service.get();
                if (current != null) current.pairWithRadio();
            })
            .setNegativeButton(R.string.pairing_not_now, (d, w) -> shown = null)
            .show();
    }

    void finished(boolean paired) {
        dismiss();
        show(R.string.pairing_title, activity.getString(paired ? R.string.pairing_done : R.string.pairing_failed));
    }

    /** The link became trusted some other way (for example, an existing bond): no need to ask. */
    void dismiss() {
        if (shown != null) {
            shown.dismiss();
            shown = null;
        }
    }

    private void show(int title, String message) {
        shown = new MaterialAlertDialogBuilder(activity)
            .setTitle(title)
            .setMessage(message)
            .setPositiveButton(android.R.string.ok, (d, w) -> shown = null)
            .show();
    }
}
