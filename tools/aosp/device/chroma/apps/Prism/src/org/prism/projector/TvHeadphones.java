package org.prism.projector;

import android.app.ActivityManager;
import android.app.ActivityTaskManager;
import android.content.Context;
import android.media.AudioAttributes;
import android.media.AudioDeviceAttributes;
import android.media.AudioDeviceCallback;
import android.media.AudioDeviceInfo;
import android.media.AudioDevicePort;
import android.media.AudioFormat;
import android.media.AudioManager;
import android.media.AudioSystem;
import android.os.Handler;
import android.os.SystemClock;
import android.util.Log;

import org.prism.projector.core.TvSoundRoute;

import java.util.ArrayList;

/**
 * HDMI and TV sound in Bluetooth headphones ({@link TvSoundRoute}): Android fetches it from the driver's "tv" input
 * (the chip's recorder, before the speaker level) and plays it as media sound, so the remote's volume works. The
 * projector's speakers are silent while the headphones are in use. Looks once a second, only while Bluetooth headphones are connected.
 */
final class TvHeadphones {
    private static final String TV_APP = "com.mediatek.wwtv.tvcenter";
    private static final long EVERY_MS = 1000;
    private static final int RATE = 48000;
    private static final AudioAttributes MEDIA = new AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
            .setContentType(AudioAttributes.CONTENT_TYPE_MOVIE).build();

    private final AudioManager audio;
    private final Handler worker = AudioActivity.worker();
    private final TvSoundRoute route = new TvSoundRoute();
    private final Runnable look = this::look;
    private int source = -1;

    static void start(Context c) {
        AudioActivity.worker().post(() -> new TvHeadphones(c.getApplicationContext()));
    }

    private TvHeadphones(Context app) {
        audio = app.getSystemService(AudioManager.class);
        speakers(true);     // Prism may have been stopped while they were silent
        audio.setAudioServerStateCallback(worker::post, new AudioManager.AudioServerStateCallback() {
            @Override
            public void onAudioServerDown() {
                route.stopped();
                source = -1;
            }

            @Override
            public void onAudioServerUp() {
                speakers(!route.busy());
                look();
            }
        });
        audio.registerAudioDeviceCallback(new AudioDeviceCallback() {      // called at once with what is connected
            @Override
            public void onAudioDevicesAdded(AudioDeviceInfo[] added) {
                look();
            }

            @Override
            public void onAudioDevicesRemoved(AudioDeviceInfo[] removed) {
                look();
            }
        }, worker);
    }

    private void look() {
        worker.removeCallbacks(look);
        try {
            boolean headphones = headphones();
            long now = SystemClock.elapsedRealtime();
            if (route.arrived(headphones)) speakers(false);
            int step = route.step(headphones, headphones && tvOnScreen(), now);
            if (step == TvSoundRoute.START) begin(now);
            if (step == TvSoundRoute.STOP) end();
            if (route.left(headphones)) {
                int level = TvSoundRoute.level(audio.getStreamVolume(AudioManager.STREAM_MUSIC),
                        audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC), audio.isStreamMute(AudioManager.STREAM_MUSIC));
                audio.setParameters("spk_volume=" + level);
                speakers(true);     // after their own level is back
            }
        } catch (RuntimeException e) {
            Log.w(HardwareGuard.TAG, "tv sound: " + e);
        }
        if (connected()) worker.postDelayed(look, EVERY_MS);
    }

    private void begin(long now) {
        AudioDevicePort tv = null;
        ArrayList<AudioDevicePort> ports = new ArrayList<>();
        AudioManager.listAudioDevicePorts(ports);
        for (AudioDevicePort p : ports) if (p.type() == AudioSystem.DEVICE_IN_TV_TUNER) tv = p;
        source = tv == null ? -1 : AudioSystem.startAudioSource(tv.buildConfig(RATE, AudioFormat.CHANNEL_IN_STEREO,
                AudioFormat.ENCODING_PCM_16BIT, null), MEDIA);
        route.started(source > 0, now);
        Log.i(HardwareGuard.TAG, "tv sound: to the headphones " + source);
    }

    private void end() {
        Log.i(HardwareGuard.TAG, "tv sound: back to the speakers, " + AudioSystem.stopAudioSource(source));
        source = -1;
        route.stopped();
    }

    private void speakers(boolean on) {
        audio.setParameters("speaker_mute=" + !on);
    }

    /** Media sound goes to Bluetooth now. */
    private boolean headphones() {
        for (AudioDeviceAttributes d : audio.getDevicesForAttributes(MEDIA)) {
            if (d.getType() == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP) return true;
        }
        return false;
    }

    private boolean connected() {
        if (route.busy()) return true;
        for (AudioDeviceInfo d : audio.getDevices(AudioManager.GET_DEVICES_OUTPUTS)) {
            if (d.getType() == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP) return true;
        }
        return false;
    }

    /** Also under one of our see-through panels. */
    private static boolean tvOnScreen() {
        for (ActivityManager.RunningTaskInfo t : ActivityTaskManager.getInstance().getTasks(5)) {
            if (t.isVisible && t.baseActivity != null && TV_APP.equals(t.baseActivity.getPackageName())) return true;
        }
        return false;
    }
}
