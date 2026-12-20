package com.smc.android.aidl;

import android.os.Parcel;
import android.os.Parcelable;

/** Wire-compatible with VAVA's MotorCorrectResult: fields are written to the parcel in the order declared here. */
public class MotorCorrectResult implements Parcelable {
    public int min;
    public int max;
    public int step;
    public int status;

    public MotorCorrectResult() {}

    private MotorCorrectResult(Parcel in) {
        min = in.readInt();
        max = in.readInt();
        step = in.readInt();
        status = in.readInt();
    }

    @Override
    public void writeToParcel(Parcel dest, int flags) {
        dest.writeInt(min);
        dest.writeInt(max);
        dest.writeInt(step);
        dest.writeInt(status);
    }

    @Override
    public int describeContents() {
        return 0;
    }

    public static final Creator<MotorCorrectResult> CREATOR = new Creator<MotorCorrectResult>() {
        @Override
        public MotorCorrectResult createFromParcel(Parcel in) {
            return new MotorCorrectResult(in);
        }

        @Override
        public MotorCorrectResult[] newArray(int size) {
            return new MotorCorrectResult[size];
        }
    };
}
