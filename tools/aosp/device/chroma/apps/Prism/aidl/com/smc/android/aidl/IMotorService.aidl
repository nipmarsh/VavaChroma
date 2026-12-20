package com.smc.android.aidl;

import com.smc.android.aidl.MotorCorrectResult;
import com.smc.android.aidl.MotorFocusParameters;

interface IMotorService {
    int setMotorFocus(in MotorFocusParameters params);
    MotorCorrectResult autoCorrect();
    int getMotorGpioStatus();
}
