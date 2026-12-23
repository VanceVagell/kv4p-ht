package com.vagell.kv4pht.radio;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;

import org.json.JSONException;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 28)
public class HardwareConfigJsonTest {
    private static final String CONFIG_JSON = "{"
            + "\"pinSq\":32,\"pinRfModuleRxd\":16,\"pinRfModuleTxd\":17,"
            + "\"pinAudioOut\":25,\"pinAudioIn\":34,\"pinPtt\":18,\"pinPd\":19,"
            + "\"pinPttPhys1\":5,\"pinPttPhys2\":33,\"pinLed\":2,"
            + "\"pinPixels\":13,\"pinHl\":-1,\"adcBias\":1.75,"
            + "\"adcAttenuation\":3,\"volume\":8,"
            + "\"stoppedColor\":\"#002000\",\"rfModuleType\":\"vhf\"}";

    @Test
    public void jsonConfigProducesTheExpectedWirePayload() throws JSONException {
        Protocol.HardwareConfig config = Protocol.HardwareConfig.fromJson(CONFIG_JSON);
        assertEquals(32, config.getStoppedColor().getGreen());
        assertArrayEquals(new byte[]{
                        32, 16, 17, 25, 34, 18, 19, 5, 33, 2, 13, -1,
                        0, 0, (byte) 0xE0, 0x3F, 3, 8, 0, 32, 0, 0},
                config.toBytes());
    }

    @Test(expected = JSONException.class)
    public void jsonConfigRejectsOverflowInsteadOfWrappingPins() throws JSONException {
        Protocol.HardwareConfig.fromJson(CONFIG_JSON.replace("\"pinSq\":32", "\"pinSq\":288"));
    }

    @Test(expected = JSONException.class)
    public void jsonConfigRejectsInvalidRgbColor() throws JSONException {
        Protocol.HardwareConfig.fromJson(CONFIG_JSON.replace("#002000", "green"));
    }

    @Test
    public void jsonConfigAcceptsUhfBand() throws JSONException {
        Protocol.HardwareConfig config = Protocol.HardwareConfig.fromJson(
                CONFIG_JSON.replace("\"vhf\"", "\"uhf\""));
        assertEquals(1, config.getRfModuleType());
        assertEquals(1, config.toBytes()[21]);
    }

    @Test(expected = JSONException.class)
    public void jsonConfigRejectsUnknownBand() throws JSONException {
        Protocol.HardwareConfig.fromJson(CONFIG_JSON.replace("\"vhf\"", "\"other\""));
    }
}
