package com.vagell.kv4pht.firmware;

import static org.junit.Assert.assertEquals;

import android.content.Context;

import com.vagell.kv4pht.R;

import org.json.JSONObject;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 28)
public class HardwareConfigCatalogTest {
    @Test
    public void bundledCatalogProvidesTheProductionBoardConfigs() throws Exception {
        HardwareConfigCatalog catalog = HardwareConfigCatalog.loadBundled(RuntimeEnvironment.getApplication());
        assertEquals(3, catalog.getBoards().size());
        assertEquals("v1x", catalog.getBoards().get(0).getId());
        assertEquals("v2_0c", catalog.getBoards().get(1).getId());
        assertEquals("v2_0d", catalog.getBoards().get(2).getId());
        assertEquals(32, catalog.getBoards().get(0).toHardwareConfig("vhf").getPinSq());
        assertEquals(6, catalog.getBoards().get(1).toHardwareConfig("uhf").getVolume());
        assertEquals(1, catalog.getBoards().get(2).toHardwareConfig("uhf").getRfModuleType());
    }

    @Test
    public void failedOrInvalidRemoteCatalogFallsBackToBundled() throws Exception {
        Context context = RuntimeEnvironment.getApplication();
        assertEquals(3, HardwareConfigCatalog.load(context, () -> { throw new java.io.IOException("offline"); })
                .getBoards().size());
        assertEquals(3, HardwareConfigCatalog.load(context, () -> "{\"boards\":[]}")
                .getBoards().size());
    }

    @Test
    public void validRemoteCatalogSuppliesItsOwnBoardChoices() throws Exception {
        Context context = RuntimeEnvironment.getApplication();
        String template = firstTemplate(context);
        String remote = "{\"boards\":[{\"id\":\"remote\",\"labels\":{\"en\":\"Remote board\"},"
                + "\"config\":" + template + "}]}";
        HardwareConfigCatalog catalog = HardwareConfigCatalog.load(context, () -> remote);
        assertEquals(1, catalog.getBoards().size());
        assertEquals("Remote board", catalog.getBoards().get(0).getLabel());
        assertEquals(1, catalog.getBoards().get(0).toHardwareConfig("uhf").getRfModuleType());
    }

    @Test
    public void invalidTemplateIsRejected() throws Exception {
        Context context = RuntimeEnvironment.getApplication();
        String template = firstTemplate(context)
                .replace("${rfModuleType:vhf,uhf}", "invalid");
        String remote = "{\"boards\":[{\"id\":\"bad\",\"labels\":{\"en\":\"Bad board\"},"
                + "\"config\":" + template + "}]}";
        HardwareConfigCatalog catalog = HardwareConfigCatalog.load(context, () -> remote);
        assertEquals("v1x", catalog.getBoards().get(0).getId());
    }

    @Test
    public void remoteConfigRejectedByFirmwareFallsBackToBundled() throws Exception {
        Context context = RuntimeEnvironment.getApplication();
        String template = firstTemplate(context).replace("\"pinSq\":32", "\"pinSq\":99");
        String remote = "{\"boards\":[{\"id\":\"bad\",\"labels\":{\"en\":\"Bad board\"},"
                + "\"config\":" + template + "}]}";
        HardwareConfigCatalog catalog = HardwareConfigCatalog.load(context, () -> remote);
        assertEquals("v1x", catalog.getBoards().get(0).getId());
    }

    private static String readResource(Context context, int id) throws Exception {
        try (InputStream input = context.getResources().openRawResource(id);
             ByteArrayOutputStream output = new ByteArrayOutputStream()) {
            byte[] buffer = new byte[1024];
            int count;
            while ((count = input.read(buffer)) != -1) output.write(buffer, 0, count);
            return new String(output.toByteArray(), StandardCharsets.UTF_8);
        }
    }

    private static String firstTemplate(Context context) throws Exception {
        return new JSONObject(readResource(context, R.raw.hw_config_catalog))
                .getJSONArray("boards").getJSONObject(0).getJSONObject("config").toString();
    }
}
