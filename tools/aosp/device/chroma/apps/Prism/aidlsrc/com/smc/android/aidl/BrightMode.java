package com.smc.android.aidl;

import android.os.Parcel;
import android.os.Parcelable;

/** Wire-compatible with VAVA's BrightMode: fields are written to the parcel in the order declared here. */
public class BrightMode implements Parcelable {
    public int brightMode;
    public int brightLevel;

    public BrightMode() {}

    private BrightMode(Parcel in) {
        brightMode = in.readInt();
        brightLevel = in.readInt();
    }

    @Override
    public void writeToParcel(Parcel dest, int flags) {
        dest.writeInt(brightMode);
        dest.writeInt(brightLevel);
    }

    @Override
    public int describeContents() {
        return 0;
    }

    public static final Creator<BrightMode> CREATOR = new Creator<BrightMode>() {
        @Override
        public BrightMode createFromParcel(Parcel in) {
            return new BrightMode(in);
        }

        @Override
        public BrightMode[] newArray(int size) {
            return new BrightMode[size];
        }
    };
}
