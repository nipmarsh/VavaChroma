package com.smc.android.aidl;

import android.os.IBinder;
import com.smc.android.aidl.BrightMode;
import com.smc.android.aidl.ProjectorImageAllInfo;
import com.smc.android.aidl.TrapezoidSetting;

interface IProjectorService {
    void addClient(IBinder client);
    void removeClient(IBinder client);
    void dcIndexSelection();
    void getSavedDCIndex();
    void getMcuTemperature();
    void getFanDutyAndTemperature();
    void getFanRPMAndTemperature();
    void setFanSpeed(int fan0, int fan1, int fan2);
    void autoControlTemperature(boolean enable);
    String getMcuFwVersion();
    String getFpgaFwVersion();
    String getDdpVersion();
    void init();
    void setBlackScreen(int value);
    void setProjectionMirrorType(int type);
    int getProjectionMirrorType();
    void setUserTestPattern(int pattern);
    void setVKeyStone(int value);
    int getVKeyStone();
    void setPowerOnOffMode(int mode);
    void setLedOnOff(boolean on);
    void setFreeze(boolean freeze);
    void setRGBLEDLevel(int r, int g, int b);
    void setModeSelection(int mode);
    void setActuator(boolean on);
    void setActuatorPattern(boolean on);
    void setImageAll(in ProjectorImageAllInfo info);
    void setDisplyModeInfo(byte a, byte b, byte c);
    void setBrightMode(in BrightMode mode);
    BrightMode getBrightMode();
    void setDdp3dEnable(boolean enable);
    boolean getDdp3dEnabled();
    void setFanSpeedMax(boolean max);
    void setTrapzoidCorrection(int index, in TrapezoidSetting setting);
    TrapezoidSetting getTrapzoidCorrection();
    void setGeneralStrCmd(String cmd);
    void sendPassthroughCmd(int a, int b);
}
