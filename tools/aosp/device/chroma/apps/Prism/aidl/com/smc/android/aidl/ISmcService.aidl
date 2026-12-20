package com.smc.android.aidl;

import com.smc.android.aidl.IFanService;
import com.smc.android.aidl.ILedService;
import com.smc.android.aidl.ILightService;
import com.smc.android.aidl.IMotorService;
import com.smc.android.aidl.IProjectorService;
import com.smc.android.aidl.ISmcCommon;

interface ISmcService {
    IProjectorService getIProjectorService();
    ISmcCommon getISmcCommon();
    ILedService getILedService();
    IMotorService getIMotorService();
    IFanService getIFanService();
    ILightService getILightService();
}
