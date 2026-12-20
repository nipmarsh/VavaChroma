package com.smc.android.aidl;

import android.os.Parcel;
import android.os.Parcelable;

/** Wire-compatible with VAVA's TrapezoidSetting: fields are written to the parcel in the order declared here. */
public class TrapezoidSetting implements Parcelable {
    public int CoordinatesIndex;
    public int TopLeftX;
    public int TopLeftY;
    public int TopMiddleX;
    public int TopMiddleY;
    public int TopRightX;
    public int TopRightY;
    public int LeftMiddleX;
    public int LeftMiddleY;
    public int MiddleX;
    public int MiddleY;
    public int RightMiddleX;
    public int RightMiddleY;
    public int BottomLeftX;
    public int BottomLeftY;
    public int BottomMiddleX;
    public int BottomMiddleY;
    public int BottomRightX;
    public int BottomRightY;

    public TrapezoidSetting() {}

    private TrapezoidSetting(Parcel in) {
        CoordinatesIndex = in.readInt();
        TopLeftX = in.readInt();
        TopLeftY = in.readInt();
        TopMiddleX = in.readInt();
        TopMiddleY = in.readInt();
        TopRightX = in.readInt();
        TopRightY = in.readInt();
        LeftMiddleX = in.readInt();
        LeftMiddleY = in.readInt();
        MiddleX = in.readInt();
        MiddleY = in.readInt();
        RightMiddleX = in.readInt();
        RightMiddleY = in.readInt();
        BottomLeftX = in.readInt();
        BottomLeftY = in.readInt();
        BottomMiddleX = in.readInt();
        BottomMiddleY = in.readInt();
        BottomRightX = in.readInt();
        BottomRightY = in.readInt();
    }

    @Override
    public void writeToParcel(Parcel dest, int flags) {
        dest.writeInt(CoordinatesIndex);
        dest.writeInt(TopLeftX);
        dest.writeInt(TopLeftY);
        dest.writeInt(TopMiddleX);
        dest.writeInt(TopMiddleY);
        dest.writeInt(TopRightX);
        dest.writeInt(TopRightY);
        dest.writeInt(LeftMiddleX);
        dest.writeInt(LeftMiddleY);
        dest.writeInt(MiddleX);
        dest.writeInt(MiddleY);
        dest.writeInt(RightMiddleX);
        dest.writeInt(RightMiddleY);
        dest.writeInt(BottomLeftX);
        dest.writeInt(BottomLeftY);
        dest.writeInt(BottomMiddleX);
        dest.writeInt(BottomMiddleY);
        dest.writeInt(BottomRightX);
        dest.writeInt(BottomRightY);
    }

    @Override
    public int describeContents() {
        return 0;
    }

    public static final Creator<TrapezoidSetting> CREATOR = new Creator<TrapezoidSetting>() {
        @Override
        public TrapezoidSetting createFromParcel(Parcel in) {
            return new TrapezoidSetting(in);
        }

        @Override
        public TrapezoidSetting[] newArray(int size) {
            return new TrapezoidSetting[size];
        }
    };
}
