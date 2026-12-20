package com.smc.android.aidl;

import android.os.Parcel;
import android.os.Parcelable;

/** Wire-compatible with VAVA's ProjectorImageAllInfo: fields are written to the parcel in the order declared here. */
public class ProjectorImageAllInfo implements Parcelable {
    public byte display_mode;
    public byte brightness;
    public byte three_d_mode;

    public ProjectorImageAllInfo() {}

    private ProjectorImageAllInfo(Parcel in) {
        display_mode = in.readByte();
        brightness = in.readByte();
        three_d_mode = in.readByte();
    }

    @Override
    public void writeToParcel(Parcel dest, int flags) {
        dest.writeByte(display_mode);
        dest.writeByte(brightness);
        dest.writeByte(three_d_mode);
    }

    @Override
    public int describeContents() {
        return 0;
    }

    public static final Creator<ProjectorImageAllInfo> CREATOR = new Creator<ProjectorImageAllInfo>() {
        @Override
        public ProjectorImageAllInfo createFromParcel(Parcel in) {
            return new ProjectorImageAllInfo(in);
        }

        @Override
        public ProjectorImageAllInfo[] newArray(int size) {
            return new ProjectorImageAllInfo[size];
        }
    };
}
