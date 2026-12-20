package com.smc.android.aidl;

import android.os.Message;

interface IEventClient {
    boolean onEvent(in Message msg);
}
