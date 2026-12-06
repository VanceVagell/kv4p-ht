package com.vagell.kv4pht.firmware;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotEquals;

import com.vagell.kv4pht.R;

import org.junit.Test;

public class NvsConfigTest {
    @Test
    public void mapsEveryPcbVersionAndBandToItsBundledImage() {
        assertEquals(R.raw.board_config_v1x_vhf,
                new NvsConfig(NvsConfig.PcbVersion.V1X, NvsConfig.Band.VHF).getRawResourceId());
        assertEquals(R.raw.board_config_v1x_uhf,
                new NvsConfig(NvsConfig.PcbVersion.V1X, NvsConfig.Band.UHF).getRawResourceId());
        assertEquals(R.raw.board_config_v2_0c_vhf,
                new NvsConfig(NvsConfig.PcbVersion.V2ABC, NvsConfig.Band.VHF).getRawResourceId());
        assertEquals(R.raw.board_config_v2_0c_uhf,
                new NvsConfig(NvsConfig.PcbVersion.V2ABC, NvsConfig.Band.UHF).getRawResourceId());
        assertEquals(R.raw.board_config_v2_0d_vhf,
                new NvsConfig(NvsConfig.PcbVersion.V2DE, NvsConfig.Band.VHF).getRawResourceId());
        assertEquals(R.raw.board_config_v2_0d_uhf,
                new NvsConfig(NvsConfig.PcbVersion.V2DE, NvsConfig.Band.UHF).getRawResourceId());
    }

    @Test
    public void allPcbAndBandCombinationsUseDistinctImages() {
        assertNotEquals(R.raw.board_config_v1x_vhf, R.raw.board_config_v1x_uhf);
        assertNotEquals(R.raw.board_config_v2_0c_vhf, R.raw.board_config_v2_0c_uhf);
        assertNotEquals(R.raw.board_config_v2_0d_vhf, R.raw.board_config_v2_0d_uhf);
        assertNotEquals(R.raw.board_config_v1x_vhf, R.raw.board_config_v2_0c_vhf);
        assertNotEquals(R.raw.board_config_v2_0c_vhf, R.raw.board_config_v2_0d_vhf);
    }

    @Test(expected = IllegalArgumentException.class)
    public void rejectsMissingPcbVersion() {
        new NvsConfig(null, NvsConfig.Band.VHF);
    }

    @Test(expected = IllegalArgumentException.class)
    public void rejectsMissingBand() {
        new NvsConfig(NvsConfig.PcbVersion.V1X, null);
    }
}