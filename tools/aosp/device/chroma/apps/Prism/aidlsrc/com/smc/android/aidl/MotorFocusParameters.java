package com.smc.android.aidl;

import android.os.Parcel;
import android.os.Parcelable;

/** Wire-compatible with VAVA's MotorFocusParameters: fields are written to the parcel in the order declared here. */
public class MotorFocusParameters implements Parcelable {
    public int motorMode;
    public int direction;
    public int circleNumber;

    public MotorFocusParameters() {}

    private MotorFocusParameters(Parcel in) {
        motorMode = in.readInt();
        direction = in.readInt();
        circleNumber = in.readInt();
    }

    @Override
    public void writeToParcel(Parcel dest, int flags) {
        dest.writeInt(motorMode);
        dest.writeInt(direction);
        dest.writeInt(circleNumber);
    }

    @Override
    public int describeContents() {
        return 0;
    }

    public static final Creator<MotorFocusParameters> CREATOR = new Creator<MotorFocusParameters>() {
        @Override
        public MotorFocusParameters createFromParcel(Parcel in) {
            return new MotorFocusParameters(in);
        }

        @Override
        public MotorFocusParameters[] newArray(int size) {
            return new MotorFocusParameters[size];
        }
    };
}
