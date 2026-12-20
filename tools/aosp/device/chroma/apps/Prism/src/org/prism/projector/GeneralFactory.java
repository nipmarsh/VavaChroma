package org.prism.projector;

import android.app.Activity;
import android.app.job.JobScheduler;
import android.content.Context;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.drawable.ColorDrawable;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.os.SystemProperties;
import android.provider.Settings;
import android.util.Log;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

import org.prism.projector.core.FactoryReset;
import org.prism.projector.core.OtaStatus;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;

/**
 * General &gt; Restore Factory Settings: Prism's own erase of user data (spec
 * 2026-12-17-prism-erase-user-data-design.md). Never Android's or VAVA's factory reset: Prism only asks the root
 * helper ({@code chroma-ota erase}); the boot image's starter erases userdata before Android starts.
 * <p>Cards, in Prism's dark glass, alone on screen: the General panel is hidden while any card or the cooling screen
 * shows (one panel at a time, {@link Ui.Cover}) and comes back with the Restore row focused when the card goes
 * ({@link FactoryReset} has the rules):
 * <ul>
 * <li>confirmation: title, one line, Confirm / Cancel (VAVA's order), focus on Cancel, Back = Cancel;</li>
 * <li>refusal (an update is being installed) and failed ("Nothing was changed"): the line and OK, Back = OK;</li>
 * <li>progress: the line, no button; Back does nothing while it is up.</li>
 * </ul>
 * After Confirm, the cool-down ({@link CoolDownGate}, user decision 2026-12-18): the starter erases before Android's
 * fan control, so the erase is asked only once the projector is cool (fans held at 100 % and the light dimmed to
 * level 5 meanwhile, at most 5 min).
 * Already cool: the progress card as before. Else the cooling screen replaces the progress card and stays until the
 * restart; a refusal or failure takes it away (fans given back) and shows its card. Back does nothing meanwhile.
 * On Confirm the update's own work stops first (download paused, daily check cancelled) so no download writes into
 * the helper's folder; it starts again when the erase is refused or fails. Test builds only
 * ({@code ro.debuggable=1}): Settings.Global {@code prism_factory_dry=1} asks the starter for a dry run,
 * {@code prism_factory_bare=1} for a real erase without the testkit. Log lines: {@code factory <what>}.
 */
final class GeneralFactory {
    static final String OTA_DIR = "/data/chroma/ota";
    static final String KEY_DRY = "prism_factory_dry", KEY_BARE = "prism_factory_bare";
    private static final long POLL_MS = 500;

    private final Activity a;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final CoolDownGate gate;
    private ViewGroup under;
    private final Ui.Cover cover = new Ui.Cover();      // the General panel, hidden while a card shows
    private FrameLayout layer;
    private boolean busy;
    private long requestSec, requestAt;

    GeneralFactory(Activity a) {
        this.a = a;
        this.gate = new CoolDownGate(a, R.string.cooldown_title_reset);
    }

    /** The screen started / stopped: the cool-down's readings (so a cool projector erases at once). */
    void attach() {
        gate.attach();
    }

    void detach() {
        gate.detach();
    }

    /** The screen is destroyed. */
    void destroy() {
        gate.destroy();
        dismiss();
    }

    /** The running boot image can erase ({@code chroma-ota booted} wrote erase-ok at this start). */
    static boolean available() {
        return new File(OTA_DIR, FactoryReset.OK_FILE).isFile();
    }

    boolean isShowing() {
        return layer != null && layer.getParent() != null;
    }

    /** Back: ignored while the erase is being asked for, closes any other card (Cancel / OK). True when used. */
    boolean back() {
        if (busy) return true;
        if (!isShowing()) return false;
        dismiss();
        return true;
    }

    /** OK on the row: the confirmation card, or the refusal card while an update is being installed. */
    void open(ViewGroup under) {
        if (isShowing() || busy) return;
        this.under = under;
        File d = new File(OTA_DIR);
        OtaStatus s = OtaStatus.parse(readSmall(new File(d, "status"), OtaStatus.LINE_MAX + 2));
        FactoryReset.Card c = FactoryReset.before(s, new File(d, "pending").exists(), new File(d, "armed").exists(),
                new File(d, "oad-allow").exists());
        Log.i(HardwareGuard.TAG, "factory open card=" + c + " ota=" + s.line());
        if (c == FactoryReset.Card.REFUSED_UPDATE) {
            message(R.string.general_factory_refused_update);
            return;
        }
        card(a.getText(R.string.general_factory_title), a.getText(R.string.general_factory_body),
                new CharSequence[] {a.getText(R.string.general_factory_confirm), a.getText(R.string.general_factory_cancel)},
                1, i -> {
                    if (i == 0) confirm();
                    else dismiss();
                });
    }

    void dismiss() {
        main.removeCallbacksAndMessages(null);
        busy = false;
        if (layer != null && layer.getParent() != null) ((ViewGroup) layer.getParent()).removeView(layer);
        layer = null;
        if (under != null) under.setDescendantFocusability(ViewGroup.FOCUS_AFTER_DESCENDANTS);
        cover.show();       // the list again, the Restore row focused as before
    }

    // ---------------------------------------------------------------------------------------------------------

    private void confirm() {
        busy = true;
        card(null, a.getText(R.string.general_factory_progress), new CharSequence[0], -1, null);
        stopOta();
        gate.run(this::removeCard, this::erase);
    }

    /** The cooling screen appeared: it takes the progress card's place (busy stays: Back does nothing; the list
     *  stays hidden). */
    private void removeCard() {
        if (layer != null && layer.getParent() != null) ((ViewGroup) layer.getParent()).removeView(layer);
        layer = null;
    }

    /** Cool (or the cool-down's time is up): ask the erase. */
    private void erase() {
        if (!busy) return;
        boolean dbg = "1".equals(SystemProperties.get("ro.debuggable", ""));
        String word = FactoryReset.word(dbg, dbg && setting(KEY_DRY), dbg && setting(KEY_BARE));
        requestSec = System.currentTimeMillis() / 1000;
        requestAt = SystemClock.elapsedRealtime();
        Log.i(HardwareGuard.TAG, "factory confirm request=" + word);
        if (!request(word)) {
            done(FactoryReset.Wait.FAILED);
            return;
        }
        main.postDelayed(this::poll, POLL_MS);
    }

    private void poll() {
        if (!busy) return;
        FactoryReset.Line l = FactoryReset.parse(readSmall(new File(OTA_DIR, FactoryReset.STATUS_FILE),
                FactoryReset.LINE_MAX + 2));
        FactoryReset.Wait w = FactoryReset.during(l, requestSec, SystemClock.elapsedRealtime() - requestAt);
        switch (w) {
            case WAIT:
            case RESTARTING:
                main.postDelayed(this::poll, POLL_MS);
                return;
            default:
                Log.i(HardwareGuard.TAG, "factory answer=" + (l == null ? "none" : l.line()));
                done(w);
        }
    }

    private void done(FactoryReset.Wait w) {
        busy = false;
        gate.end();
        startOta();
        message(w == FactoryReset.Wait.REFUSED_UPDATE ? R.string.general_factory_refused_update
                : R.string.general_factory_failed);
    }

    /** The update's own work stops: the download paused (its files kept), the daily check cancelled. */
    private void stopOta() {
        try {
            a.startForegroundService(new Intent(a, OtaDownloadService.class).setAction(OtaDownloadService.ACTION_STOP));
        } catch (RuntimeException e) {
            Log.w(HardwareGuard.TAG, "factory: download service: " + e);
        }
        JobScheduler js = a.getSystemService(JobScheduler.class);
        if (js != null) js.cancel(OtaCheckJob.JOB_ID);
    }

    private void startOta() {
        try {
            OtaCheckJob.apply(a);
        } catch (RuntimeException e) {
            Log.w(HardwareGuard.TAG, "factory: update check: " + e);
        }
    }

    private boolean setting(String key) {
        try {
            return Settings.Global.getInt(a.getContentResolver(), key, 0) == 1;
        } catch (RuntimeException e) {
            return false;
        }
    }

    /**
     * {@code incoming/REQUEST} holding exactly the word (REQUEST.tmp, sync, rename, 0600, as the update screen does),
     * then {@code sys.chroma.ota=erase}. Nothing is set when the file cannot be written.
     */
    private static boolean request(String word) {
        byte[] b = FactoryReset.content(word);
        if (b == null) return false;
        File tmp = new File(OtaDownloadService.INCOMING, org.prism.projector.core.OtaRequest.TMP);
        File req = new File(OtaDownloadService.INCOMING, org.prism.projector.core.OtaRequest.FILE);
        try {
            tmp.delete();
            try (FileOutputStream out = new FileOutputStream(tmp)) {
                tmp.setReadable(false, false);
                tmp.setWritable(false, false);
                tmp.setReadable(true, true);
                tmp.setWritable(true, true);
                out.write(b);
                out.getFD().sync();
            }
            if (!tmp.renameTo(req)) throw new IOException("rename");
        } catch (IOException | RuntimeException e) {
            tmp.delete();
            Log.w(HardwareGuard.TAG, "factory: request file: " + e);
            return false;
        }
        try {
            SystemProperties.set(AboutUpdateActivity.PROP, FactoryReset.ERASE);
            return true;
        } catch (RuntimeException e) {
            req.delete();
            Log.w(HardwareGuard.TAG, "factory: " + e);
            return false;
        }
    }

    // ---------------------------------------------------------------------------------------------------------
    // Cards (the glass card of Network's confirmations, with a title line)

    private interface Choice {
        void chosen(int index);
    }

    private void message(int text) {
        card(null, a.getText(text), new CharSequence[] {a.getText(R.string.general_factory_ok)}, 0, i -> dismiss());
    }

    /** Replaces any card on show; {@code focus}: the item that takes the focus (-1: none, no item). */
    private void card(CharSequence title, CharSequence line, CharSequence[] items, int focus, Choice choice) {
        if (layer != null && layer.getParent() != null) ((ViewGroup) layer.getParent()).removeView(layer);
        Context c = a;
        FrameLayout l = new FrameLayout(c);
        l.setClickable(true);
        l.setFocusable(items.length == 0);       // the progress card keeps the focus away from the panel
        l.setFocusableInTouchMode(items.length == 0);
        l.setBackground(new ColorDrawable(Color.TRANSPARENT));
        LinearLayout p = new LinearLayout(c);
        p.setOrientation(LinearLayout.VERTICAL);
        p.setGravity(Gravity.CENTER_HORIZONTAL);
        Ui.glass(p, 48);
        int pad = Ui.px(c, 48);
        p.setPadding(pad, pad, pad, Ui.px(c, items.length == 0 ? 48 : 36));
        Ui.noClip(p);
        if (title != null) {
            TextView t = new TextView(c);
            t.setText(title);
            t.setTextColor(Ui.INK_ON);
            t.setGravity(Gravity.CENTER);
            Ui.text(t, 34, 600);
            LinearLayout.LayoutParams tp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT);
            tp.setMargins(0, 0, 0, Ui.px(c, 20));
            p.addView(t, tp);
        }
        TextView t = new TextView(c);
        t.setText(line);
        t.setTextColor(Ui.INK_ON);
        t.setGravity(Gravity.CENTER);
        Ui.text(t, 28, 500);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.setMargins(0, 0, 0, items.length == 0 ? 0 : Ui.px(c, 40));
        p.addView(t, lp);
        View first = null;
        for (int i = 0; i < items.length; i++) {
            final int index = i;
            FrameLayout item = new FrameLayout(c);
            item.setFocusable(true);
            item.setClickable(true);
            item.setBackground(Ui.buttonBg(c, Ui.fx(c, 44)));
            item.setStateListAnimator(Ui.focusScale(item, Ui.ROW_SCALE));
            TextView il = new TextView(c);
            il.setText(items[i]);
            il.setSingleLine(true);
            il.setTextColor(Ui.buttonInk());
            il.setDuplicateParentStateEnabled(true);
            Ui.text(il, 30, 600);
            item.addView(il, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER));
            item.setOnClickListener(v -> choice.chosen(index));
            LinearLayout.LayoutParams ip = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Ui.px(c, 88));
            ip.bottomMargin = Ui.px(c, 12);
            p.addView(item, ip);
            if (i == focus) first = item;
        }
        l.addView(p, new FrameLayout.LayoutParams(Ui.px(c, 720), ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER));
        cover.hide(under);      // one panel at a time: the card alone (the row focused now is remembered)
        if (under != null) under.setDescendantFocusability(ViewGroup.FOCUS_BLOCK_DESCENDANTS);
        ViewGroup content = a.findViewById(android.R.id.content);
        content.addView(l, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT));
        layer = l;
        p.setAlpha(0f);
        p.animate().alpha(1f).setDuration(250).start();
        if (first != null) first.requestFocus();
        else l.requestFocus();
    }

    static String readSmall(File f, int max) {
        try (FileInputStream in = new FileInputStream(f)) {
            byte[] b = new byte[max];
            int n = 0, r;
            while (n < b.length && (r = in.read(b, n, b.length - n)) > 0) n += r;
            return new String(b, 0, n, StandardCharsets.UTF_8);
        } catch (IOException | RuntimeException e) {
            return null;
        }
    }
}
