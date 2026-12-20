package org.prism.projector.core;

/**
 * Which input the projector jumps to when it boots (VAVA ProjectorSettings {@code HomeActivity}), plain Java.
 * Input numbers are {@link InputIds} (VAVA's hardware ids: HDMI1 = 7, HDMI3 = 5); there is no second table.
 *
 * <p>Order: a CEC wake (register bank 0x0e offset 0x39 = 0x14/0x24/0x34 for CEC port 1/2/3) goes to that port's
 * input whatever the setting; port 1 = {@link InputIds#HDMI3} and port 3 = {@link InputIds#HDMI1} (VAVA's
 * reversal, kept). Otherwise Global {@code general_default_boot_channel}: 0 last source (from
 * {@code general_last_channel}: only a bar input counts, else home), 1 home, 2..4 HDMI 1..3, 5 AV; any other value
 * goes home. A wake read that failed (-1) falls to the setting.
 *
 * <p>The jump runs once per boot, not once per process: {@link #decide(GeneralStore, int, int)} compares the
 * system's boot count with a marker it stores itself.
 */
public final class BootInput {
    /**
     * The result "go to the home screen": no input. Its own constant (it happens to equal {@link InputIds#NONE},
     * which also means "no input"; tests keep it away from every real input id).
     */
    public static final int HOME = -1;
    /** The result "this boot already did its jump": do nothing (not even home). */
    public static final int DONE = Integer.MIN_VALUE;

    public static final int WAKE_REG_BANK = 0x0e, WAKE_REG = 0x39;
    public static final int WAKE_CEC_PORT1 = 0x14, WAKE_CEC_PORT2 = 0x24, WAKE_CEC_PORT3 = 0x34;
    public static final String KEY_BOOT_CHANNEL = GeneralBootChannelSession.KEY;
    public static final String KEY_LAST_CHANNEL = InputSwitchSession.LAST;
    /** Global key where the boot count of the last jump is kept. */
    public static final String KEY_BOOT_MARKER = "prism_boot_input_boot_count";

    private BootInput() {}

    /** The pure rule; see the class comment. */
    public static int decide(int wakeReason, int bootChannel, int lastChannel) {
        if (wakeReason == WAKE_CEC_PORT1) return InputIds.HDMI3;
        if (wakeReason == WAKE_CEC_PORT2) return InputIds.HDMI2;
        if (wakeReason == WAKE_CEC_PORT3) return InputIds.HDMI1;
        switch (bootChannel) {
            case 0: return InputIds.valid(lastChannel) ? lastChannel : HOME;
            case 1: return HOME;
            case 2: return InputIds.HDMI1;
            case 3: return InputIds.HDMI2;
            case 4: return InputIds.HDMI3;
            case 5: return InputIds.AV;
            default: return HOME;
        }
    }

    /**
     * Reads both settings from the store and decides, once per boot. {@code bootCount} is the system's
     * Settings.Global BOOT_COUNT. Returns {@link #DONE} (fail closed: no jump) when the boot count is unknown
     * (negative), when this boot count already jumped, or when the marker could not be written (better no jump than
     * a jump on every start). The caller must handle DONE explicitly: it is not an input and not home
     * ({@code InputIds.valid(DONE)} is false). A missing general_default_boot_channel reads as 0 (last signal),
     * VAVA's default; Task 5 must confirm on the device whether an unset key is null or a read failure.
     */
    public static int decide(GeneralStore store, int wakeReason, int bootCount) {
        if (bootCount < 0) return DONE;
        String mark = Integer.toString(bootCount);
        if (mark.equals(store.get(GeneralStore.GLOBAL, KEY_BOOT_MARKER))) return DONE;
        if (!store.put(GeneralStore.GLOBAL, KEY_BOOT_MARKER, mark)) return DONE;
        int channel = GeneralStore.intOf(store.get(GeneralStore.GLOBAL, KEY_BOOT_CHANNEL), 0);
        int last = GeneralStore.intOf(store.get(GeneralStore.GLOBAL, KEY_LAST_CHANNEL), InputIds.NONE);
        return decide(wakeReason, channel, last);
    }

    /**
     * What {@link #decide(GeneralStore, int, int)} would answer, with no write at all (not even the boot marker):
     * for the dry-run test hook. {@link #DONE} when the boot count is unknown or this boot already jumped.
     */
    public static int peek(GeneralStore store, int wakeReason, int bootCount) {
        if (bootCount < 0) return DONE;
        if (Integer.toString(bootCount).equals(store.get(GeneralStore.GLOBAL, KEY_BOOT_MARKER))) return DONE;
        int channel = GeneralStore.intOf(store.get(GeneralStore.GLOBAL, KEY_BOOT_CHANNEL), 0);
        int last = GeneralStore.intOf(store.get(GeneralStore.GLOBAL, KEY_LAST_CHANNEL), InputIds.NONE);
        return decide(wakeReason, channel, last);
    }

    /** The one writer of "home": VAVA's goHome() stores general_last_channel = 0. */
    public static boolean recordHome(GeneralStore store) {
        return store.put(GeneralStore.GLOBAL, InputSwitchSession.LAST, "0");
    }
}
