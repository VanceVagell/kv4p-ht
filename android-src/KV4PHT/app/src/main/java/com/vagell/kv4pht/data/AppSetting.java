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

package com.vagell.kv4pht.data;

import androidx.annotation.NonNull;
import androidx.room.ColumnInfo;
import androidx.room.Entity;
import androidx.room.PrimaryKey;
import lombok.Getter;

@Entity(tableName = "app_settings")
public class AppSetting {
    public static final String SETTING_LAST_GROUP = "lastGroup";
    public static final String SETTING_MIN_2_M_TX_FREQ = "min2mTxFreq";
    public static final String SETTING_MAX_2_M_TX_FREQ = "max2mTxFreq";
    public static final String SETTING_MIN_70_CM_TX_FREQ = "min70cmTxFreq";
    public static final String SETTING_MAX_70_CM_TX_FREQ = "max70cmTxFreq";
    public static final String SETTING_MIC_GAIN_BOOST = "micGainBoost";
    public static final String SETTING_DISABLE_ANIMATIONS = "disableAnimations";
    public static final String SETTING_APRS_POSITION_ACCURACY = "aprsPositionAccuracy";
    public static final String SETTING_APRS_BEACON_POSITION = "aprsBeaconPosition";
    public static final String SETTING_APRS_BEACON_FREQUENCY = "aprsBeaconFrequency"; // Legacy; migrated to the VHF setting.
    public static final String SETTING_APRS_VHF_BEACON_FREQUENCY = "aprsVhfBeaconFrequency";
    public static final String SETTING_APRS_UHF_BEACON_FREQUENCY = "aprsUhfBeaconFrequency";
    public static final String SETTING_APRS_ICON = "aprsIcon";
    public static final String SETTING_APRS_HISTORY_WINDOW = "aprsHistoryWindow";
    public static final String SETTING_APRS_DESTINATION_FILTER = "aprsDestinationFilter";
    public static final String SETTING_APRS_RETRY_MESSAGES = "aprsRetryMessages";
    public static final String SETTING_CALLSIGN = "callsign";
    public static final String SETTING_STICKY_PTT = "stickyPTT";
    public static final String SETTING_DIGIPEAT_PACKETS = "digipeatPackets";
    public static final String SETTING_APRS_IGATE = "aprsIgate";
    public static final String SETTING_APRS_IS_DISPLAY = "aprsIsDisplay";
    public static final String SETTING_REPEATERBOOK_API_TOKEN = "repeaterbookApiToken";

    public AppSetting(@NonNull String name, String value) {
        this.name = name;
        this.value = value;
    }

    @PrimaryKey(autoGenerate = false)
    @ColumnInfo(name = "name")
    @Getter
    @NonNull
    public String name;

    @ColumnInfo(name = "value")
    @Getter
    public String value;
}
