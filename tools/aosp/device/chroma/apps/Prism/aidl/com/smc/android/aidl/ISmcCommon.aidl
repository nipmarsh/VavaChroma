package com.smc.android.aidl;

interface ISmcCommon {
    void setMcuDebugStatus(boolean on);
    boolean getMcuDebugStatus();
    void set6421DebugStatus(boolean on);
    boolean get6421DebugStatus();
    void enterMcuSoftwareUpgrades();
    void exitMcuSoftwareUpgrades();
    void enter6421SoftwareUpgrades();
    void exit6421SoftwareUpgrades();
    void nSendOtpScaleCmd(int a, int b, int c);
    void lightkey(int a, int b);
    void wifiDefaultCountryCodeSet(String code);
    String wifiCountryCodeGet();
}
