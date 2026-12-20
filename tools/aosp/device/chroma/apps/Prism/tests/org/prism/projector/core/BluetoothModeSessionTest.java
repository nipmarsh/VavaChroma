package org.prism.projector.core;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.util.ArrayList;
import java.util.List;
import org.junit.Test;

public class BluetoothModeSessionTest {
    private final List<String> calls = new ArrayList<>();
    private boolean adapter = true;
    /** A framework whose setTvMode really switches (Android 9) or the Android 13 stub. */
    private boolean stub;
    private int tvMode;

    private final BluetoothModeSession.Out out = new BluetoothModeSession.Out() {
        @Override
        public boolean hasAdapter() {
            return adapter;
        }

        @Override
        public boolean setTvMode(int mode) {
            calls.add("set" + mode);
            if (stub) return mode == 0;
            tvMode = mode;
            return true;
        }

        @Override
        public int getTvMode() {
            return stub ? 0 : tvMode;
        }

        @Override
        public void log(String line) {
        }
    };

    @Test
    public void vavaMapping() {
        assertEquals(BluetoothModeSession.ROW_PHONE, BluetoothModeSession.rowForMode(1));
        assertEquals(BluetoothModeSession.ROW_STEREO, BluetoothModeSession.rowForMode(0));
        assertEquals(1, BluetoothModeSession.modeForRow(BluetoothModeSession.ROW_PHONE));
        assertEquals(0, BluetoothModeSession.modeForRow(BluetoothModeSession.ROW_STEREO));
        assertEquals(0, BluetoothModeSession.clampMode(7));
        assertEquals(0, BluetoothModeSession.clampMode(-1));
        assertEquals(BluetoothModeSession.ROW_STEREO, BluetoothModeSession.rowForMode(2));
    }

    @Test
    public void openReadsAndWritesNothing() {
        tvMode = 1;
        BluetoothModeSession s = new BluetoothModeSession(out);
        assertEquals(BluetoothModeSession.ROW_PHONE, s.checkedRow());
        assertTrue(calls.isEmpty());
    }

    @Test
    public void clickSetsThenReReads() {
        BluetoothModeSession s = new BluetoothModeSession(out);
        assertEquals(BluetoothModeSession.ROW_STEREO, s.checkedRow());
        assertEquals(BluetoothModeSession.ROW_PHONE, s.click(0));
        assertEquals("[set1]", calls.toString());
        assertEquals(BluetoothModeSession.ROW_STEREO, s.click(5));        // clamped to row 1
        assertEquals("[set1, set0]", calls.toString());
    }

    @Test
    public void androidThirteenStubKeepsSpeakerChecked() {
        stub = true;
        BluetoothModeSession s = new BluetoothModeSession(out);
        assertEquals(BluetoothModeSession.ROW_PHONE == s.click(0) ? "phone" : "stereo", "stereo");
        assertEquals("[set1]", calls.toString());
    }

    @Test
    public void noAdapterSkipsTheCall() {
        adapter = false;
        BluetoothModeSession s = new BluetoothModeSession(out);
        assertEquals(BluetoothModeSession.ROW_STEREO, s.click(0));
        assertTrue(calls.isEmpty());
    }

    @Test
    public void undoRestoresTheModeReadOnOpen() {
        BluetoothModeSession s = new BluetoothModeSession(out);
        assertFalse(s.undo());
        assertTrue(calls.isEmpty());
        s.click(0);
        assertTrue(s.undo());
        assertEquals("[set1, set0]", calls.toString());
        assertEquals(0, s.mode());
    }
}
