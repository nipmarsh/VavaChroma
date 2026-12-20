package com.smc.android.aidl;

interface IFanService {
    int setFanSpeed(int fan, int speed);
    int getFanSpeed(int fan);
    int setFanSpeeds(int speed);
    int[] getFanSpeeds();
}
