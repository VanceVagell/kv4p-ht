package com.vagell.kv4pht.firmware;

import com.vagell.kv4pht.R;

/** Identifies one of the bundled NVS hardware configuration images. */
public final class NvsConfig {
    public enum PcbVersion {
        V1X,
        V2ABC,
        V2DE
    }

    public enum Band {
        VHF,
        UHF
    }

    private final PcbVersion pcbVersion;
    private final Band band;

    public NvsConfig(PcbVersion pcbVersion, Band band) {
        if (pcbVersion == null || band == null) {
            throw new IllegalArgumentException("PCB version and band are required");
        }
        this.pcbVersion = pcbVersion;
        this.band = band;
    }

    public PcbVersion getPcbVersion() {
        return pcbVersion;
    }

    public Band getBand() {
        return band;
    }

    public int getRawResourceId() {
        switch (pcbVersion) {
            case V1X:
                return band == Band.VHF
                        ? R.raw.board_config_v1x_vhf
                        : R.raw.board_config_v1x_uhf;
            case V2ABC:
                return band == Band.VHF
                        ? R.raw.board_config_v2_0c_vhf
                        : R.raw.board_config_v2_0c_uhf;
            case V2DE:
                return band == Band.VHF
                        ? R.raw.board_config_v2_0d_vhf
                        : R.raw.board_config_v2_0d_uhf;
            default:
                throw new IllegalStateException("Unsupported PCB version: " + pcbVersion);
        }
    }
}