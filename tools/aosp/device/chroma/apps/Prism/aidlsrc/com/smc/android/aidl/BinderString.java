package com.smc.android.aidl;

import android.os.Parcel;
import android.os.Parcelable;

/**
 * Wire-compatible with VAVA's BinderString: one byte array. SmcService puts it under Bundle key "messageObj" in
 * the general-info (what=0) and version (what=3, 4, 5) events; the AT+Temperature? reply comes this way.
 */
public class BinderString implements Parcelable {
    private byte[] bytes;

    public BinderString(byte[] bytes) {
        this.bytes = bytes;
    }

    BinderString(Parcel in) {
        bytes = in.createByteArray();
    }

    @Override
    public void writeToParcel(Parcel dest, int flags) {
        dest.writeByteArray(bytes);
    }

    @Override
    public int describeContents() {
        return 0;
    }

    /** The text, decoded with the platform charset like VAVA's toString(). */
    @Override
    public String toString() {
        return bytes == null ? "" : new String(bytes);
    }

    public static final Creator<BinderString> CREATOR = new Creator<BinderString>() {
        @Override
        public BinderString createFromParcel(Parcel in) {
            return new BinderString(in);
        }

        @Override
        public BinderString[] newArray(int size) {
            return new BinderString[size];
        }
    };
}
