package com.vagell.kv4pht.firmware;

import android.content.Context;
import android.util.Log;

import com.vagell.kv4pht.R;
import com.vagell.kv4pht.radio.Protocol;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/** Board choices and hardware templates for the Write NVS dialog. */
public final class HardwareConfigCatalog {
    private static final String TAG = "HardwareConfigCatalog";
    private static final String REMOTE_URL =
            "https://raw.githubusercontent.com/VanceVagell/kv4p-ht/main/pcb/hw-config-catalog.json";
    private static final String RF_MODULE_TYPE_PLACEHOLDER = "${rfModuleType:vhf,uhf}";
    private static final int MAX_CATALOG_BYTES = 64 * 1024;
    private static final int TIMEOUT_MS = 3000;

    interface RemoteSource {
        String read() throws IOException;
    }

    public static final class Board {
        private final String id;
        private final String label;
        private final String configJson;

        private Board(String id, String label, JSONObject config) throws JSONException {
            this.id = id;
            this.label = label;
            if (!RF_MODULE_TYPE_PLACEHOLDER.equals(config.getString("rfModuleType"))) {
                throw new JSONException("Invalid rfModuleType template for " + id);
            }
            configJson = config.toString();
            validateForFirmware(toHardwareConfig("vhf"));
            validateForFirmware(toHardwareConfig("uhf"));
        }

        public String getId() {
            return id;
        }

        public String getLabel() {
            return label;
        }

        public Protocol.HardwareConfig toHardwareConfig(String band) throws JSONException {
            if (!"vhf".equals(band) && !"uhf".equals(band)) {
                throw new IllegalArgumentException("Band must be vhf or uhf");
            }
            JSONObject config = new JSONObject(configJson);
            config.put("rfModuleType", band);
            return Protocol.HardwareConfig.fromJson(config);
        }
    }

    private final List<Board> boards;

    private HardwareConfigCatalog(List<Board> boards) {
        this.boards = Collections.unmodifiableList(boards);
    }

    public List<Board> getBoards() {
        return boards;
    }

    private static boolean validPin(byte pin, boolean output, boolean optional) {
        if (optional && pin == -1) return true;
        return pin >= 0 && pin <= 39 && (pin < 6 || pin > 11)
                && (!output || pin <= 33);
    }

    private static void validateForFirmware(Protocol.HardwareConfig config) throws JSONException {
        float bias = config.getAdcBias();
        if (!validPin(config.getPinRfModuleRxd(), false, false)
                || !validPin(config.getPinRfModuleTxd(), true, false)
                || config.getPinAudioOut() != 25 || config.getPinAudioIn() != 34
                || !validPin(config.getPinPtt(), true, false)
                || !validPin(config.getPinPd(), true, false)
                || !validPin(config.getPinSq(), false, false)
                || !validPin(config.getPinPttPhys1(), false, true)
                || !validPin(config.getPinPttPhys2(), false, true)
                || !validPin(config.getPinPixels(), true, false)
                || !validPin(config.getPinLed(), true, false)
                || !validPin(config.getPinHl(), true, true)
                || !Float.isFinite(bias) || bias < 0.0f || bias > 3.3f
                || config.getAdcAttenuation() < 0 || config.getAdcAttenuation() > 3
                || config.getVolume() < 1 || config.getVolume() > 8
                || (config.getRfModuleType() != 0 && config.getRfModuleType() != 1)) {
            throw new JSONException("Hardware configuration is not supported by this firmware");
        }
    }

    /** Fetches the upstream catalog, using the bundled copy if HTTP or validation fails. */
    public static HardwareConfigCatalog load(Context context) throws IOException, JSONException {
        return load(context, HardwareConfigCatalog::fetchRemote);
    }

    static HardwareConfigCatalog load(Context context, RemoteSource remote) throws IOException, JSONException {
        Locale locale = context.getResources().getConfiguration().getLocales().get(0);
        try {
            return parse(remote.read(), locale);
        } catch (IOException | JSONException | RuntimeException error) {
            Log.w(TAG, "Remote hardware catalog unavailable; using bundled catalog", error);
            return loadBundled(context);
        }
    }

    public static HardwareConfigCatalog loadBundled(Context context) throws IOException, JSONException {
        try (InputStream input = context.getResources().openRawResource(R.raw.hw_config_catalog)) {
            Locale locale = context.getResources().getConfiguration().getLocales().get(0);
            return parse(readLimited(input), locale);
        }
    }

    static HardwareConfigCatalog parse(String body, Locale locale) throws JSONException {
        JSONArray entries = new JSONObject(body).getJSONArray("boards");
        if (entries.length() == 0 || entries.length() > 20) {
            throw new JSONException("Catalog must contain 1 to 20 boards");
        }
        List<Board> boards = new ArrayList<>();
        Set<String> ids = new HashSet<>();
        for (int index = 0; index < entries.length(); index++) {
            JSONObject entry = entries.getJSONObject(index);
            String id = entry.getString("id");
            if (!id.matches("[a-z0-9_]{1,32}") || !ids.add(id)) {
                throw new JSONException("Invalid or duplicate board id: " + id);
            }
            JSONObject labels = entry.getJSONObject("labels");
            String label = labels.optString(locale.toLanguageTag(),
                    labels.optString(locale.getLanguage(), labels.optString("en")));
            if (label.trim().isEmpty()) {
                throw new JSONException("Missing board label: " + id);
            }
            boards.add(new Board(id, label, entry.getJSONObject("config")));
        }
        return new HardwareConfigCatalog(boards);
    }

    private static String fetchRemote() throws IOException {
        HttpURLConnection connection = (HttpURLConnection) new URL(REMOTE_URL).openConnection();
        try {
            connection.setConnectTimeout(TIMEOUT_MS);
            connection.setReadTimeout(TIMEOUT_MS);
            connection.setInstanceFollowRedirects(false);
            connection.setRequestProperty("Accept", "application/json");
            if (connection.getResponseCode() != HttpURLConnection.HTTP_OK) {
                throw new IOException("Catalog HTTP " + connection.getResponseCode());
            }
            try (InputStream input = connection.getInputStream()) {
                return readLimited(input);
            }
        } finally {
            connection.disconnect();
        }
    }

    private static String readLimited(InputStream input) throws IOException {
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        byte[] buffer = new byte[4096];
        int count;
        while ((count = input.read(buffer)) != -1) {
            if (output.size() + count > MAX_CATALOG_BYTES) {
                throw new IOException("Hardware catalog exceeds size limit");
            }
            output.write(buffer, 0, count);
        }
        return new String(output.toByteArray(), StandardCharsets.UTF_8);
    }
}
