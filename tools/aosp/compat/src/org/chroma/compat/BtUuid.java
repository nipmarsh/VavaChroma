package org.chroma.compat;

import android.bluetooth.BluetoothUuid;
import android.os.ParcelUuid;

/** Android 9 BluetoothUuid names, renamed in Android 13 (same values). */
public final class BtUuid {
    private BtUuid() {}

    public static final ParcelUuid AudioSink = BluetoothUuid.A2DP_SINK;
    public static final ParcelUuid AudioSource = BluetoothUuid.A2DP_SOURCE;
    public static final ParcelUuid AdvAudioDist = BluetoothUuid.ADV_AUDIO_DIST;
    public static final ParcelUuid Handsfree = BluetoothUuid.HFP;
    public static final ParcelUuid Handsfree_AG = BluetoothUuid.HFP_AG;
    public static final ParcelUuid HearingAid = BluetoothUuid.HEARING_AID;
    public static final ParcelUuid Hid = BluetoothUuid.HID;
    public static final ParcelUuid Hogp = BluetoothUuid.HOGP;
    public static final ParcelUuid ObexObjectPush = BluetoothUuid.OBEX_OBJECT_PUSH;

    public static boolean isUuidPresent(ParcelUuid[] uuidArray, ParcelUuid uuid) {
        if ((uuidArray == null || uuidArray.length == 0) && uuid == null) return true;
        if (uuidArray == null) return false;
        for (ParcelUuid element : uuidArray) {
            if (element.equals(uuid)) return true;
        }
        return false;
    }
}
