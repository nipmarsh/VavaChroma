package com.smc.android.aidl;

import com.smc.android.aidl.LedSetting;

interface ILedService {
    void setLedConfiguration(in LedSetting setting);
    LedSetting getLedConfiguration();
}
