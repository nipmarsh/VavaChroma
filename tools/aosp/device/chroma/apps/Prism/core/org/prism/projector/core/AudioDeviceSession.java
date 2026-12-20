package org.prism.projector.core;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Output Device (VAVA OutPutDeviceFragment + AudioUtils.setDeviceStateLocked): Settings.Global
 * {@code sound_output_device}, 0 Built-in Speaker, 1 SPDIF, 2 HDMI ARC, 3 Headphone, default 0. OK runs VAVA's
 * sequence for the chosen output (also for the one in use) and the bar stays open. {@link #steps} is that sequence,
 * step by step in VAVA's order; the screen runs it on a worker thread.
 */
public final class AudioDeviceSession extends AudioValueSession {
    public static final String KEY = "sound_output_device";
    public static final String SYSTEM_AUDIO = "hdmi_system_audio_control_enabled";
    public static final String ARC = "hdmi_arc_control_enabled";
    public static final int DEFAULT = 0;
    public static final int BUILT_IN = 0, SPDIF = 1, HDMI_ARC = 2, HEADPHONE = 3;

    /** AudioManager device types VAVA passes to setWiredDeviceConnectionState. */
    public static final int WIRED_HEADPHONE = 0x8, OUT_HDMI_ARC = 0x40000;

    /** MtkTvFApiAudioTypes.EnumAoutPath ordinals VAVA mutes / unmutes (the only four it uses). */
    public static final int PATH_ALL = 0, PATH_SPDIF = 2, PATH_MAIN_SPEAKER = 4, PATH_HDMI_ARC = 7;

    /** How long VAVA sleeps after turning HDMI system audio off before turning it on again. */
    public static final long SYSTEM_AUDIO_GAP_MS = 500;
    /** How long VAVA waits after its OPEN_BT_VOICE broadcast before unmuting the main speaker. */
    public static final long SPEAKER_AFTER_BT_MS = 2000;

    /** One step of VAVA's sequence. */
    public static final class Step {
        /** Settings.Global.putInt(key, a). */
        public static final int PUT = 1;
        /** If Settings.Global.getInt(key, 0) == 1: putInt(key, 0) then sleep {@link #SYSTEM_AUDIO_GAP_MS}. */
        public static final int OFF_IF_ON = 2;
        /** AudioManager.setWiredDeviceConnectionState(a, b, "", ""). */
        public static final int WIRED = 3;
        /** MtkTvFApiAudio.setMute(path a, b != 0). */
        public static final int MUTE = 4;
        /** CLOSE_BT_VOICE broadcast if a Bluetooth audio device is connected; if sent, the pending speaker unmute is
         *  cancelled. */
        public static final int BT_CLOSE = 5;
        /** OPEN_BT_VOICE broadcast if a Bluetooth audio device is connected: then unmute the main speaker after
         *  {@link #SPEAKER_AFTER_BT_MS}; else unmute it now. */
        public static final int BT_OPEN_THEN_SPEAKER = 6;

        public final int op;
        public final String key;
        public final int a;
        public final int b;

        private Step(int op, String key, int a, int b) {
            this.op = op;
            this.key = key;
            this.a = a;
            this.b = b;
        }

        static Step put(String key, int v) {
            return new Step(PUT, key, v, 0);
        }

        @Override
        public String toString() {
            switch (op) {
                case PUT: return "put " + key + "=" + a;
                case OFF_IF_ON: return "off-if-on " + key;
                case WIRED: return "wired 0x" + Integer.toHexString(a) + "=" + b;
                case MUTE: return "mute path=" + a + " " + (b != 0);
                case BT_CLOSE: return "bt-close";
                case BT_OPEN_THEN_SPEAKER: return "bt-open-then-speaker";
                default: return "?";
            }
        }
    }

    private static Step mute(int path, boolean on) {
        return new Step(Step.MUTE, null, path, on ? 1 : 0);
    }

    private static Step wired(int type, int state) {
        return new Step(Step.WIRED, null, type, state);
    }

    /**
     * VAVA's whole OK on device {@code device}: AudioUtils.setDeviceStateLocked (it first stores the device, then
     * the output's own steps), then OutPutDeviceFragment stores the device once more. A value outside 0..3 only
     * stores the value (VAVA's switch has no case for it); the screen never offers one.
     */
    public static List<Step> steps(int device) {
        List<Step> s = new ArrayList<>();
        s.add(Step.put(KEY, device));
        switch (device) {
            case BUILT_IN:
                s.add(Step.put(SYSTEM_AUDIO, 0));
                s.add(Step.put(ARC, 0));
                s.add(wired(WIRED_HEADPHONE, 0));
                s.add(wired(OUT_HDMI_ARC, 0));
                s.add(mute(PATH_HDMI_ARC, true));
                s.add(mute(PATH_SPDIF, true));
                s.add(new Step(Step.BT_OPEN_THEN_SPEAKER, null, 0, 0));
                break;
            case SPDIF:
                s.add(new Step(Step.BT_CLOSE, null, 0, 0));
                s.add(new Step(Step.OFF_IF_ON, SYSTEM_AUDIO, 0, 0));
                s.add(Step.put(SYSTEM_AUDIO, 1));
                s.add(Step.put(ARC, 0));
                s.add(mute(PATH_HDMI_ARC, true));
                s.add(mute(PATH_ALL, true));
                s.add(mute(PATH_SPDIF, false));
                break;
            case HDMI_ARC:
                s.add(new Step(Step.BT_CLOSE, null, 0, 0));
                s.add(new Step(Step.OFF_IF_ON, SYSTEM_AUDIO, 0, 0));
                s.add(Step.put(SYSTEM_AUDIO, 1));
                s.add(Step.put(ARC, 1));
                s.add(wired(WIRED_HEADPHONE, 0));
                s.add(wired(OUT_HDMI_ARC, 1));
                s.add(mute(PATH_HDMI_ARC, false));
                s.add(mute(PATH_ALL, false));
                s.add(mute(PATH_SPDIF, true));
                s.add(mute(PATH_MAIN_SPEAKER, true));
                break;
            case HEADPHONE:
                s.add(new Step(Step.BT_CLOSE, null, 0, 0));
                s.add(Step.put(SYSTEM_AUDIO, 0));
                s.add(Step.put(ARC, 0));
                s.add(wired(WIRED_HEADPHONE, 1));
                s.add(wired(OUT_HDMI_ARC, 0));
                s.add(mute(PATH_ALL, false));
                s.add(mute(PATH_HDMI_ARC, true));
                s.add(mute(PATH_SPDIF, true));
                s.add(mute(PATH_MAIN_SPEAKER, true));
                break;
            default:
                break;
        }
        return Collections.unmodifiableList(s);
    }

    /** {@link #steps} followed by OutPutDeviceFragment's own second store of the device (the bar's OK). */
    public static List<Step> okSteps(int device) {
        List<Step> s = new ArrayList<>(steps(device));
        s.add(Step.put(KEY, device));
        return Collections.unmodifiableList(s);
    }

    /** The mute paths VAVA uses; HardwareGuard refuses any other. */
    public static boolean isMutePath(int path) {
        return path == PATH_ALL || path == PATH_SPDIF || path == PATH_MAIN_SPEAKER || path == PATH_HDMI_ARC;
    }

    /**
     * AudioUtils.doesClassMatch for A2DP (profile 1) or headset (profile 0): the device has the RENDER service
     * (0x40000), or its device class is one of 0x404, 0x408, 0x414, 0x418, 0x420, 0x428.
     */
    public static boolean isBtAudio(boolean hasRenderService, int deviceClass) {
        if (hasRenderService) return true;
        switch (deviceClass) {
            case 0x404: case 0x408:                     // headset profile
            case 0x414: case 0x418: case 0x428:         // A2DP profile
            case 0x420:                                 // both
                return true;
            default:
                return false;
        }
    }

    /** The Audio menu shows the Output Mode row for SPDIF and HDMI ARC only (SoundFragment.initData). */
    public static boolean showsOutputMode(int device) {
        return device == SPDIF || device == HDMI_ARC;
    }

    /** The menu's value text index (RightBaseFragment.getSoundDevice): 0..3 as is, anything else Built-in. */
    public static int labelIndex(int device) {
        return device >= BUILT_IN && device <= HEADPHONE ? device : BUILT_IN;
    }

    @Override
    public boolean isValid(int v) {
        return v >= BUILT_IN && v <= HEADPHONE;
    }
}
