package com.smc.android.aidl;

import android.os.Parcel;
import android.os.Parcelable;

/** Wire-compatible with VAVA's EventDcIndex: fields are written to the parcel in the order declared here. */
public class EventDcIndex implements Parcelable {
    public int status;
    public int systemMode;
    public int dcIndex;
    public int x;
    public int y;
    public int luminance;

    public EventDcIndex() {}

    private EventDcIndex(Parcel in) {
        status = in.readInt();
        systemMode = in.readInt();
        dcIndex = in.readInt();
        x = in.readInt();
        y = in.readInt();
        luminance = in.readInt();
    }

    @Override
    public void writeToParcel(Parcel dest, int flags) {
        dest.writeInt(status);
        dest.writeInt(systemMode);
        dest.writeInt(dcIndex);
        dest.writeInt(x);
        dest.writeInt(y);
        dest.writeInt(luminance);
    }

    @Override
    public int describeContents() {
        return 0;
    }

    public static final Creator<EventDcIndex> CREATOR = new Creator<EventDcIndex>() {
        @Override
        public EventDcIndex createFromParcel(Parcel in) {
            return new EventDcIndex(in);
        }

        @Override
        public EventDcIndex[] newArray(int size) {
            return new EventDcIndex[size];
        }
    };
}
