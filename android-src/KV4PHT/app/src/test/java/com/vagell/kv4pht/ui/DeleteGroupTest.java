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

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import android.graphics.Typeface;
import android.text.Spanned;
import android.text.style.StyleSpan;
import android.view.MenuItem;
import android.widget.ListView;
import android.widget.PopupWindow;
import android.widget.TextView;
import androidx.appcompat.app.AlertDialog;
import androidx.lifecycle.ViewModelProvider;
import com.vagell.kv4pht.R;
import com.vagell.kv4pht.data.ChannelMemory;
import com.vagell.kv4pht.data.ChannelMemoryDao;
import com.vagell.kv4pht.radio.RadioAudioService;
import com.vagell.kv4pht.radio.RadioMode;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.TimeUnit;
import org.junit.After;
import org.junit.Before;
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
public class DeleteGroupTest {
    private MainActivity activity;
    private MainViewModel viewModel;
    private FakeRadio radio;

    private static class FakeRadio extends RadioAudioService {
        private RadioMode mode = RadioMode.RX;
        private final List<String> tunedFrequencies = new ArrayList<>();

        @Override public RadioMode getMode() { return mode; }
        @Override public void setScanning(boolean scanning) { mode = scanning ? RadioMode.SCAN : RadioMode.RX; }
        @Override public void tuneToFreq(String frequency) { tunedFrequencies.add(frequency); }
    }

    @Before public void setUp() throws Exception {
        activity = Robolectric.buildActivity(MainActivity.class).get();
        activity.setContentView(R.layout.activity_main);
        viewModel = new ViewModelProvider(activity).get(MainViewModel.class);
        radio = new FakeRadio();
        setField("viewModel", viewModel);
        setField("memoriesAdapter", new MemoriesAdapter(null));
        setField("radioAudioService", radio);

        onDatabaseThread(() -> {
            clearMemories();
            dao().insertAll(memory("Trip 1", "146.5200", "Trip"), memory("Trip 2", "146.9400", "Trip"),
                    memory("Home", "147.0000", "Home"), memory("Other trip", "147.1000", "Trip 2"),
                    memory("Ungrouped", "147.2000", null));
        });
        loadMemories();
        invoke("selectMemoryGroup", "Trip");
    }

    @After public void tearDown() throws Exception {
        onDatabaseThread(this::clearMemories);
    }

    @Test public void menuItemIsDisabledUnlessGroupIsSelected() throws Exception {
        assertTrue(deleteGroupMenuItem().isEnabled());
        invoke("selectMemoryGroup", activity.getString(R.string.all_memories));
        MenuItem item = deleteGroupMenuItem();
        assertTrue(item.isVisible());
        assertFalse(item.isEnabled());
    }

    @Test public void dialogNamesGroupAndEmphasizesWarning() throws Exception {
        AlertDialog dialog = showDialog();
        TextView title = dialog.findViewById(androidx.appcompat.R.id.alertTitle);
        assertEquals("Delete \"Trip\"?", title.getText().toString());

        Spanned message = (Spanned) ((TextView) dialog.findViewById(android.R.id.message)).getText();
        assertEquals("You can't undo this action. This will also delete all memories stored in this group.",
                message.toString());
        StyleSpan[] spans = message.getSpans(0, message.length(), StyleSpan.class);
        assertEquals(1, spans.length);
        assertEquals(Typeface.BOLD, spans[0].getStyle());
        assertEquals("You can't undo this action.",
                message.subSequence(message.getSpanStart(spans[0]), message.getSpanEnd(spans[0])).toString());
    }

    @Test public void cancelKeepsMemories() throws Exception {
        showDialog().getButton(AlertDialog.BUTTON_NEGATIVE).performClick();
        waitForDatabase();
        assertEquals(5, storedNames().size());
        assertEquals("Trip", getField("selectedMemoryGroup"));
    }

    @Test public void deleteRemovesOnlyThatGroupAndShowsAllMemories() throws Exception {
        confirmDelete();
        assertEquals(Arrays.asList("Home", "Other trip", "Ungrouped"), storedNames());
        assertNull(getField("selectedMemoryGroup"));
        TextView selector = activity.findViewById(R.id.groupSelector);
        assertTrue(selector.getText().toString().startsWith(activity.getString(R.string.all_memories)));
        assertTrue(radio.tunedFrequencies.isEmpty());
    }

    @Test public void deletingActiveMemoryStaysOnItsFrequencyAndStopsScan() throws Exception {
        setField("activeMemoryId", find("Trip 2").memoryId);
        radio.mode = RadioMode.SCAN;
        confirmDelete();
        assertEquals(Collections.singletonList("146.9400"), radio.tunedFrequencies);
        assertEquals(RadioMode.RX, radio.mode);
    }

    @Test public void activeMemoryInAnotherGroupStaysHighlighted() throws Exception {
        setField("activeMemoryId", find("Home").memoryId);
        confirmDelete();
        assertTrue(find("Home").isHighlighted());
        assertTrue(radio.tunedFrequencies.isEmpty());
    }

    private MenuItem deleteGroupMenuItem() {
        activity.moreClicked(activity.findViewById(R.id.groupSelector));
        ShadowLooper.idleMainLooper();
        PopupWindow popup = Shadows.shadowOf(activity.getApplication()).getLatestPopupWindow();
        ListView list = findListView(popup.getContentView());
        for (int i = 0; i < list.getAdapter().getCount(); i++) {
            MenuItem item = (MenuItem) list.getAdapter().getItem(i);
            if (item != null && item.getItemId() == R.id.delete_group) {
                popup.dismiss();
                return item;
            }
        }
        throw new AssertionError("Delete group is not in the menu");
    }

    private static ListView findListView(android.view.View view) {
        if (view instanceof ListView) {
            return (ListView) view;
        }
        if (view instanceof android.view.ViewGroup) {
            android.view.ViewGroup parent = (android.view.ViewGroup) view;
            for (int i = 0; i < parent.getChildCount(); i++) {
                ListView list = findListView(parent.getChildAt(i));
                if (list != null) {
                    return list;
                }
            }
        }
        return null;
    }

    private AlertDialog showDialog() throws Exception {
        invoke("showDeleteGroupDialog", "Trip");
        ShadowLooper.idleMainLooper();
        return (AlertDialog) ShadowDialog.getLatestDialog();
    }

    private void confirmDelete() throws Exception {
        showDialog().getButton(AlertDialog.BUTTON_POSITIVE).performClick();
        ShadowLooper.idleMainLooper(); // Runs the click, which queues the delete.
        waitForDatabase(); // The delete has finished and queued the reload.
        waitForDatabase(); // The reload has finished.
    }

    private void loadMemories() throws Exception {
        viewModel.loadDataAsync(() -> { });
        waitForDatabase();
    }

    private void waitForDatabase() throws Exception {
        Field field = MainViewModel.class.getDeclaredField("databaseExecutor");
        field.setAccessible(true);
        // Don't reload memories here, since that would replace the list being tested.
        ((ExecutorService) field.get(viewModel)).submit(() -> { }).get(5, TimeUnit.SECONDS);
        ShadowLooper.idleMainLooper();
    }

    private ChannelMemory find(String name) {
        for (ChannelMemory memory : viewModel.getChannelMemories().getValue()) {
            if (name.equals(memory.name)) {
                return memory;
            }
        }
        throw new AssertionError("No memory named " + name);
    }

    private List<String> storedNames() throws Exception {
        List<String> names = new ArrayList<>();
        onDatabaseThread(() -> {
            for (ChannelMemory memory : dao().getAll()) {
                names.add(memory.name);
            }
        });
        return names;
    }

    private ChannelMemoryDao dao() {
        return viewModel.getAppDb().channelMemoryDao();
    }

    private void clearMemories() {
        for (ChannelMemory memory : dao().getAll()) {
            dao().delete(memory);
        }
    }

    private static ChannelMemory memory(String name, String frequency, String group) {
        ChannelMemory memory = new ChannelMemory();
        memory.name = name;
        memory.frequency = frequency;
        memory.group = group;
        return memory;
    }

    private static void onDatabaseThread(Runnable work) throws Exception {
        Throwable[] error = {null};
        Thread thread = new Thread(work);
        thread.setUncaughtExceptionHandler((t, e) -> error[0] = e);
        thread.start();
        thread.join();
        if (error[0] != null) {
            throw new AssertionError(error[0]);
        }
    }

    private void invoke(String name, String argument) throws Exception {
        Method method = MainActivity.class.getDeclaredMethod(name, String.class);
        method.setAccessible(true);
        method.invoke(activity, argument);
    }

    private void setField(String name, Object value) throws Exception {
        Field field = MainActivity.class.getDeclaredField(name);
        field.setAccessible(true);
        field.set(activity, value);
    }

    private Object getField(String name) throws Exception {
        Field field = MainActivity.class.getDeclaredField(name);
        field.setAccessible(true);
        return field.get(activity);
    }
}
