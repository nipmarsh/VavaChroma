package org.prism.projector.core;

import java.nio.charset.StandardCharsets;

/**
 * The General menu's Bluetooth mouse switch value (no Android). The value lives on the remote, not on the projector:
 * VAVA keeps no setting for it. VAVA's GFSettings reads it back each time the General list opens: BtMouseUtil, on
 * ACTION_GATT_SERVICES_DISCOVERED, calls {@code readCharacteristic} on 0000A002; BluetoothLeService.broadcastUpdate
 * sends {@code new String(value) + "\n" + "%02X "} per byte; BtMouseUtil.replaceBlank strips the blanks and
 * GeneralFragment's handler (what 0x6f) sets the switch on when that text contains "01", off otherwise.
 *
 * <p>{@link #read} takes such a read; {@link #written} takes the acknowledged write ({@code onCharacteristicWrite});
 * {@link #shown} is what the switch shows. An empty read (null) changes nothing (VAVA would show off).
 */
public final class BtMouseState {
    private Boolean on;

    /** VAVA's text for a characteristic value: raw bytes as text, then each byte as two hex digits, no blanks. */
    public static String vavaText(byte[] value) {
        StringBuilder hex = new StringBuilder();
        for (byte b : value) hex.append(String.format("%02X ", b));
        return (new String(value, StandardCharsets.UTF_8) + "\n" + hex).replaceAll("\t|\r|\n|\\s*", "");
    }

    /** On/off as VAVA's GeneralFragment reads it ("01" in the text); null when there is no value. */
    public static Boolean parse(byte[] value) {
        if (value == null || value.length == 0) return null;
        return vavaText(value).contains("01");
    }

    /** A read of the characteristic (the remote's real value). */
    public void read(byte[] value) {
        Boolean v = parse(value);
        if (v != null) on = v;
    }

    /** The write callback: an acknowledged write is the remote's value from now on; a refused one changes nothing. */
    public void written(byte[] value, boolean ok) {
        Boolean v = parse(value);
        if (ok && v != null) on = v;
    }

    public boolean known() {
        return on != null;
    }

    /** What the switch shows: the last read or acknowledged value; off before anything is known (VAVA's start). */
    public boolean shown() {
        return on != null && on;
    }
}
