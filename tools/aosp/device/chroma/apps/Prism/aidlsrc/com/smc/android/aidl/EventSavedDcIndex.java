package com.smc.android.aidl;

import android.os.Parcel;
import android.os.Parcelable;

/** Wire-compatible with VAVA's EventSavedDcIndex: fields are written to the parcel in the order declared here. */
public class EventSavedDcIndex implements Parcelable {
    public int systemMode;
    public int dcIndex;

    public EventSavedDcIndex() {}

    private EventSavedDcIndex(Parcel in) {
        systemMode = in.readInt();
        dcIndex = in.readInt();
    }

    @Override
    public void writeToParcel(Parcel dest, int flags) {
        dest.writeInt(systemMode);
        dest.writeInt(dcIndex);
    }

    @Override
    public int describeContents() {
        return 0;
    }

    public static final Creator<EventSavedDcIndex> CREATOR = new Creator<EventSavedDcIndex>() {
        @Override
        public EventSavedDcIndex createFromParcel(Parcel in) {
            return new EventSavedDcIndex(in);
        }

        @Override
        public EventSavedDcIndex[] newArray(int size) {
            return new EventSavedDcIndex[size];
        }
    };
}
