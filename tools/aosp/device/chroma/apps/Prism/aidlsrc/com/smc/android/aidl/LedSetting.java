package com.smc.android.aidl;

import android.os.Parcel;
import android.os.Parcelable;

/** Wire-compatible with VAVA's LedSetting: fields are written to the parcel in the order declared here. */
public class LedSetting implements Parcelable {
    public int id;
    public int status;
    public int freq;

    public LedSetting() {}

    private LedSetting(Parcel in) {
        id = in.readInt();
        status = in.readInt();
        freq = in.readInt();
    }

    @Override
    public void writeToParcel(Parcel dest, int flags) {
        dest.writeInt(id);
        dest.writeInt(status);
        dest.writeInt(freq);
    }

    @Override
    public int describeContents() {
        return 0;
    }

    public static final Creator<LedSetting> CREATOR = new Creator<LedSetting>() {
        @Override
        public LedSetting createFromParcel(Parcel in) {
            return new LedSetting(in);
        }

        @Override
        public LedSetting[] newArray(int size) {
            return new LedSetting[size];
        }
    };
}
