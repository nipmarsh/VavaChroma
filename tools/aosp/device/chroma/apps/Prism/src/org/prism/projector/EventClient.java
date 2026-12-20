package org.prism.projector;

import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.Message;
import android.os.Parcelable;
import android.util.Log;

import com.smc.android.aidl.BinderString;
import com.smc.android.aidl.EventSavedDcIndex;
import com.smc.android.aidl.FanData;
import com.smc.android.aidl.IEventClient;

/**
 * Receives SmcService's events, exactly as VAVA's own client library does (com.smc.android.jar,
 * SmcProjectorManager: an IEventClient.Stub given to IProjectorService.addClient; onEvent drops what &gt; 10,
 * copies the message to a Handler and returns true; the handler reads the parcelable under Bundle key
 * "messageObj" with this class loader). SmcService calls every client in turn on its own event thread
 * (DeskDdpEventListener.onEvent, RemoteCallbackList broadcast) and waits for each answer, so onEvent only
 * copies the message and returns.
 *
 * <p>Events (SmcProjectorManager$EventHandler, packed-switch 0..9): 0 general info (BinderString, e.g. the
 * AT+Temperature? reply), 1 power off (arg1), 2 DC index, 3 MCU firmware (BinderString), 4 DDP firmware
 * (BinderString), 5 FPGA firmware (BinderString), 6 mode selection (arg1), 7 fan RPM and temperature (FanData),
 * 8 fan duty and temperature (FanData), 9 saved DC index (EventSavedDcIndex).
 *
 * <p>Implements the one IEventClient method and calls nothing on the service.
 */
final class EventClient extends IEventClient.Stub {
    static final String TAG = "Prism";

    static final int GENERAL_INFO = 0, POWER_OFF = 1, DC_INDEX = 2, MCU_FW = 3, DDP_FW = 4, FPGA_FW = 5,
            MODE_SELECTION = 6, FAN_RPM = 7, FAN_DUTY = 8, SAVED_DC_INDEX = 9;
    private static final int LAST_EVENT = 10;     // VAVA's library ignores anything above
    private static final String KEY = "messageObj";

    /** Called on the handler's thread (the main thread unless a looper is given). */
    interface Sink {
        void onGeneralInfo(String text);
        void onFanAndTemperature(boolean rpm, int fan0, int fan1, int fan2, int temperature);
        void onSavedDcIndex(int systemMode, int dcIndex);
        void onOtherEvent(int what, String text);
    }

    private final Handler handler;

    EventClient(Sink sink) {
        this(sink, Looper.getMainLooper());
    }

    /** Sink called on {@code looper}'s thread (HardwareGuard.main's fan hold: no main looper there). */
    EventClient(Sink sink, Looper looper) {
        handler = new Handler(looper) {
            @Override
            public void handleMessage(Message m) {
                try {
                    dispatch(sink, m);
                } catch (RuntimeException e) {
                    // a parcel we cannot read must never stop the app
                    Log.w(TAG, "status event" + m.what + "=unreadable " + e);
                }
            }
        };
    }

    @Override
    public boolean onEvent(Message msg) {
        if (msg == null || msg.what > LAST_EVENT) return false;
        Message copy = handler.obtainMessage();
        copy.copyFrom(msg);
        handler.sendMessage(copy);
        return true;
    }

    private static Parcelable payload(Message m) {
        Bundle b = m.peekData();
        if (b == null) return null;
        b.setClassLoader(EventClient.class.getClassLoader());
        return b.getParcelable(KEY);
    }

    private static void dispatch(Sink sink, Message m) {
        switch (m.what) {
            case GENERAL_INFO: {
                Parcelable p = payload(m);
                sink.onGeneralInfo(p instanceof BinderString ? p.toString() : null);
                break;
            }
            case FAN_RPM:
            case FAN_DUTY: {
                Parcelable p = payload(m);
                if (p instanceof FanData) {
                    FanData f = (FanData) p;
                    sink.onFanAndTemperature(m.what == FAN_RPM, f.fan0, f.fan1, f.fan2, f.temperature);
                } else {
                    sink.onOtherEvent(m.what, "no FanData");
                }
                break;
            }
            case SAVED_DC_INDEX: {
                Parcelable p = payload(m);
                if (p instanceof EventSavedDcIndex) {
                    EventSavedDcIndex e = (EventSavedDcIndex) p;
                    sink.onSavedDcIndex(e.systemMode, e.dcIndex);
                } else {
                    sink.onOtherEvent(m.what, "no EventSavedDcIndex");
                }
                break;
            }
            case MCU_FW:
            case DDP_FW:
            case FPGA_FW: {
                Parcelable p = payload(m);
                sink.onOtherEvent(m.what, p instanceof BinderString ? p.toString() : null);
                break;
            }
            default:
                // power off, DC index, mode selection: only logged (DC index carries EventDcIndex, not read here)
                sink.onOtherEvent(m.what, "arg1=" + m.arg1 + " arg2=" + m.arg2);
        }
    }
}
