package org.prism.projector;

import android.app.Activity;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.view.KeyEvent;
import android.widget.LinearLayout;
import android.widget.TextView;

import org.prism.projector.core.TemperatureReply;

/**
 * Read-only status page: the temperatures of MonitorService's own AT+Temperature? replies (received passively),
 * whether the light screen would be locked and why, and SmcService's stored projection mode and keystone plus
 * the fan speeds. Sends nothing to the MCU/DDP. Reads nothing while the service is missing and says so; recovers
 * by itself when the service comes back.
 */
public class StatusActivity extends Activity implements HardwareGuard.Listener {
    private static final long TICK_MS = 1000;
    /** Timer re-read: stored values only (projection mode, keystone). */
    private static final long REREAD_MS = 10000;
    /** OK re-reads everything at most this often (VAVA's own poll is 5 s); key repeats are ignored. */
    static final long OK_MIN_MS = 5000;

    private HardwareGuard guard;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private android.widget.ScrollView scroll;
    private TextView service, fans, projection, keystone, middle, temps, tempsAge, heat;
    private boolean started;
    private long lastOkMs = -OK_MIN_MS;

    private final Runnable tick = new Runnable() {
        @Override
        public void run() {
            showHeat();
            handler.postDelayed(this, TICK_MS);
        }
    };

    private final Runnable reread = new Runnable() {
        @Override
        public void run() {
            read(false);
            handler.postDelayed(this, REREAD_MS);
        }
    };

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        if (!PrismApp.debuggable()) {           // developer texts: test builds only (PrismApp also refuses it)
            finish();
            return;
        }
        guard = HardwareGuard.get(this);
        Ui.Panel panel = Ui.sidePanel(this, R.string.status);      // styled as a VAVA sub-menu panel
        LinearLayout list = panel.list;

        scroll = panel.scroll;
        scroll.setFocusable(false);                // nothing to select here: no focus, D-pad up/down scrolls (onKeyDown)
        scroll.setFocusableInTouchMode(false);
        scroll.setDescendantFocusability(android.view.ViewGroup.FOCUS_BLOCK_DESCENDANTS);

        service = Ui.infoRow(list, R.string.row_service);
        temps = Ui.infoRow(list, R.string.row_temps);
        tempsAge = Ui.infoRow(list, R.string.row_temps_age);
        heat = Ui.infoRow(list, R.string.row_heat);
        fans = Ui.infoRow(list, R.string.row_fans);
        projection = Ui.infoRow(list, R.string.row_projection);
        keystone = Ui.infoRow(list, R.string.row_keystone);
        middle = Ui.infoRow(list, R.string.row_keystone_middle);
    }

    @Override
    protected void onStart() {
        super.onStart();
        started = true;
        guard.setDeathListener(() -> onServiceChanged(false));
        guard.start(this);
        showService(guard.available());
        handler.post(tick);
        handler.post(reread);
        read(true);
    }

    @Override
    protected void onStop() {
        started = false;
        handler.removeCallbacks(tick);
        handler.removeCallbacks(reread);
        guard.setDeathListener(null);
        guard.stop(this);
        super.onStop();
    }

    @Override
    public boolean onKeyDown(int keyCode, KeyEvent event) {
        if (keyCode == KeyEvent.KEYCODE_DPAD_CENTER || keyCode == KeyEvent.KEYCODE_ENTER) {
            long now = SystemClock.elapsedRealtime();
            if (event.getRepeatCount() == 0 && now - lastOkMs >= OK_MIN_MS) {
                lastOkMs = now;
                read(true);
            }
            return true;      // repeats and too-early presses are swallowed
        }
        if (keyCode == KeyEvent.KEYCODE_DPAD_DOWN || keyCode == KeyEvent.KEYCODE_DPAD_UP) {
            int step = Ui.px(this, 152);
            scroll.smoothScrollBy(0, keyCode == KeyEvent.KEYCODE_DPAD_DOWN ? step : -step);
            return true;
        }
        return super.onKeyDown(keyCode, event);
    }

    private void read(boolean withFans) {
        if (!guard.available()) return;          // sends nothing while the service is missing
        guard.readStatusAsync(withFans, this::showStatus);
    }

    private void showService(boolean ok) {
        if (ok) {
            service.setText(R.string.row_service_ok);
            service.setTextColor(Ui.INK);
        } else {
            service.setText(R.string.not_available);
            service.setTextColor(Ui.WARN);
            for (TextView v : new TextView[] {fans, projection, keystone, middle, temps}) v.setText(R.string.none);
        }
        showHeat();
    }

    private void showStatus(HardwareGuard.Status s) {
        if (!started) return;
        if (s == null) {
            showService(guard.available());
            return;
        }
        if (s.fanSpeeds != null) fans.setText(HardwareGuard.join(s.fanSpeeds));
        projection.setText(s.projectionMode < 0 ? getString(R.string.unreadable) : String.valueOf(s.projectionMode));
        if (s.keystone == null) {
            keystone.setText(R.string.unreadable);
            middle.setText(R.string.unreadable);
        } else {
            StringBuilder b = new StringBuilder();
            for (int i = 1; i < s.keystone.length; i++) {
                if (i == 9 || i == 10) continue;
                if (b.length() > 0) b.append(i % 2 == 1 ? "   " : ", ");
                b.append(s.keystone[i]);
            }
            keystone.setText(b);
            middle.setText(s.keystone[9] + ", " + s.keystone[10]);
        }
    }

    private void showHeat() {
        int[] t = guard.lastTemperatures();
        long at = guard.lastTemperatureMs();
        if (t != null) temps.setText(TemperatureReply.format(t).replace(",", "   ").replace(":", " "));
        tempsAge.setText(at < 0 ? getString(R.string.none)
                : getString(R.string.seconds_ago, (int) ((SystemClock.elapsedRealtime() - at) / 1000)));
        String src = guard.heatLockSource();
        int text = src == null ? R.string.heat_open
                : "signal".equals(src) ? R.string.heat_signal
                : "stale".equals(src) ? R.string.heat_stale : R.string.heat_temperature;
        heat.setText(text);
        heat.setTextColor(src == null ? Ui.INK : Ui.WARN);
    }

    @Override
    public void onServiceChanged(boolean available) {
        if (!started) return;
        showService(available);
        if (available) read(true);      // once per (re)connection; a non-death error never re-enters here
    }

    @Override
    public void onTemperatures(int[] values) {
        showHeat();
    }
}
