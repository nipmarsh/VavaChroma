package com.smc.android.aidl;

import android.os.Parcel;
import android.os.Parcelable;

/** Wire-compatible with VAVA's FanData: fields are written to the parcel in the order declared here. */
public class FanData implements Parcelable {
    public int fanType;
    public int fan0;
    public int fan1;
    public int fan2;
    public int temperature;

    public FanData() {}

    private FanData(Parcel in) {
        fanType = in.readInt();
        fan0 = in.readInt();
        fan1 = in.readInt();
        fan2 = in.readInt();
        temperature = in.readInt();
    }

    @Override
    public void writeToParcel(Parcel dest, int flags) {
        dest.writeInt(fanType);
        dest.writeInt(fan0);
        dest.writeInt(fan1);
        dest.writeInt(fan2);
        dest.writeInt(temperature);
    }

    @Override
    public int describeContents() {
        return 0;
    }

    public static final Creator<FanData> CREATOR = new Creator<FanData>() {
        @Override
        public FanData createFromParcel(Parcel in) {
            return new FanData(in);
        }

        @Override
        public FanData[] newArray(int size) {
            return new FanData[size];
        }
    };
}
