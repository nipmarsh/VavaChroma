package org.prism.projector;

import android.app.Activity;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.os.SystemProperties;
import android.text.format.Formatter;
import android.util.Log;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

import org.prism.projector.core.OtaCheck;
import org.prism.projector.core.OtaHelperRules;
import org.prism.projector.core.OtaNotes;
import org.prism.projector.core.OtaProgress;
import org.prism.projector.core.OtaRequest;
import org.prism.projector.core.OtaResultNotice;
import org.prism.projector.core.OtaSchedule;
import org.prism.projector.core.OtaScreen;
import org.prism.projector.core.OtaStatus;

/**
 * Settings > About > Software update (VAVA's Check for Updates row): Prism's "Software update" screen (OTA from the project's GitHub releases), a
 * dark glass side panel. From the top: the installed version ({@code ro.chroma.version}); one status line (and the
 * install warning when the update is ready); the buttons of the state; the daily check switch with its line; the
 * privacy text as the panel's footer (also Help's answer 11). What each state shows is {@link OtaScreen#show}.
 *
 * <ul>
 * <li>Opening the screen makes no request: it shows the verdict of the last check (the daily job's or a "Check now"),
 *     re-verified from the cache ({@link OtaStore#cached}); none yet: only Check now.</li>
 * <li>Check now: {@link OtaCheckJob#checkNow} (60 s cool-down by hand, nothing inside the day after a 403/429:
 *     {@link OtaSchedule#manualAllowed}; held back, the cached verdict).</li>
 * <li>What's new: the release notes in the projector's language, English when the release has none in it
 *     ({@link OtaNotes}), fetched with {@link OtaHttp} (GitHub hosts only), plain text, on a glass page; Back closes
 *     it. Nothing opens when they cannot be fetched.</li>
 * <li>Download / Pause / Resume: {@link OtaDownloadService} START / STOP (a Pause keeps every {@code .part}).</li>
 * <li>When the download wrote {@code incoming/READY}, the screen itself writes {@code incoming/REQUEST} and sets {@code sys.chroma.ota=stage}: the root
 *     helper checks the files again and makes the rollback copy ({@code status_verifying}); then {@code STAGED}:
 *     "Ready to install", the warning and Install now, the only control that sets {@code sys.chroma.ota=apply}.</li>
 * <li>Check now on "Ready to install" ({@code STAGED}): when the check names another release, or none newer than the
 *     running build ({@link OtaHelperRules#clearStaged}), the screen rings {@code clear} (still "Checking" until the
 *     clear has ended, at most {@link #CLEAR_WAIT_MS}), then shows the new release with Download, or "up to date".
 *     The room of the dropped copies comes back before the new download's space check.</li>
 * <li>The helper's fallback flag ({@link OtaHelperRules#FALLBACK_PATH}) saying an install would be refused: no
 *     Download or Resume, "Install failed" + Check now (the text of the helper's own fallback refusal). Under a
 *     stage-time {@code REFUSED fallback / boot_size} with the flag back to {@code ok}: {@code stage} once more by
 *     itself (the helper stages the files it kept), once per status line and screen opening.</li>
 * <li>While the helper's stage or apply checks run (or Install was just pressed): "Checking the download..." with a
 *     percent bar from the helper's progress file ({@link OtaProgress}), no button; then "Restarting to install..."
 *     once the helper has asked the restart ({@link OtaScreen#during}).</li>
 * <li>Install now first cools the projector ({@link CoolDownGate}, user decision 2026-12-18: MBOOT writes for
 *     minutes with the light on and no Android fan control): already cool, apply is asked at once; else the cooling
 *     screen (fans held at 100 %, light dimmed to level 5, at most 5 min) and then apply; the cooling screen stays
 *     until the restart, and goes
 *     (fans given back) when the helper answers anything but APPLYING. Back does nothing meanwhile.</li>
 * <li>The helper's status file is read once a second while the screen is visible, so Back and reopening during a
 *     stage or an install shows the right state. A helper result (installed, rolled back, refused...) stays shown
 *     until the user acts (Check now, Download): that result line is then remembered as seen.</li>
 * </ul>
 */
public class AboutUpdateActivity extends Activity {
    private static final String TAG = HardwareGuard.TAG;
    static final String STATUS_PATH = "/data/chroma/ota/status";
    static final String PROP = "sys.chroma.ota";
    private static final long POLL_MS = 1_000, STAGE_RETRY_MS = 10_000;
    private static final String PREFS = "ota_screen", KEY_SEEN = "seen_status";
    /** The helper line a clear was rung for (never twice for one line), and the line + mtime an Install was pressed on. */
    private static final String KEY_CLEARED = "cleared_status", KEY_INSTALL_LINE = "install_line",
            KEY_INSTALL_MTIME = "install_mtime";

    // Process-wide (the screen may close and open again while a check or a download runs)
    private static volatile boolean checking;
    private static volatile OtaCheck.Kind lastKind;
    private static volatile String lastVersion, notesUrl;
    private static volatile int lastSerial;
    private static volatile long lastBytes;
    private static long stageAskedAt;
    /** Pressed and not yet seen by the service / the helper: shown at once as downloading / verifying. */
    private static final long PENDING_MS = 5_000;
    private long downloadPendingUntil, stagePendingUntil, applyPendingUntil;
    /** The helper's line when Install was pressed: while it is still that line, the apply has not answered yet. */
    private String applyPendingLine;
    /** The helper's line when the stage was re-sent: while it is still that line, the stage has not started yet. */
    private String stagePendingLine;
    /** This opening already rang {@code stage} by itself once (REFUSED interrupted, or a stale STAGING). */
    private boolean autoStaged;
    /** Download pressed after a REFUSED / VERIFY_FAILED: {@code clear} rang, the download starts when it has ended. */
    private boolean downloadAfterClear;
    private long clearAskedAt;
    private static final long CLEAR_WAIT_MS = 60_000;
    /** Check now pressed on STAGED: that helper line, judged against the check's verdict once it is in. */
    private String checkOnStagedLine;
    /** {@code clear} rang for a staged release the check superseded: "checking" until it has ended. */
    private boolean clearingStaged;
    private long clearStagedAt;
    /** The status line a kept download was re-staged for (helper m2): one ring per line, per screen opening. */
    private String restagedKey;

    private final Handler handler = new Handler(Looper.getMainLooper());
    private Ui.Panel panel;
    private TextView status, warning, percent;
    private LinearLayout progressRow;
    private FilesActivity.Bar progressBar;
    /** The helper's apply runs or was just asked: Install is not offered again (refresh). */
    private boolean applyBusy;
    /** The cool-down before the apply's restart. */
    private CoolDownGate cool;
    private LinearLayout buttons;
    private List<String> shownButtons = Collections.emptyList();
    private OtaStatus helperRaw = OtaStatus.IDLE, helperShown = OtaStatus.IDLE;
    private FrameLayout notesPage;
    private final Ui.Cover notesCover = new Ui.Cover();     // the side panel, hidden while the notes page shows
    private View notesFrom;
    private boolean notesBusy, visible;

    private final Runnable poll = new Runnable() {
        @Override
        public void run() {
            refresh();
            if (visible) handler.postDelayed(this, POLL_MS);
        }
    };

    private final BroadcastReceiver progress = new BroadcastReceiver() {
        @Override
        public void onReceive(Context c, Intent i) {
            if (i.getBooleanExtra("end", false)) refresh();     // the end code itself: OtaDownloadService.lastEnd
        }
    };

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        cool = new CoolDownGate(this, R.string.cooldown_title_update);
        cool.keepDimUntilRestart();
        panel = Ui.sidePanel(this, R.string.ota_title);
        LinearLayout list = panel.list;

        String installed = AboutInfo.softwareVersion();
        TextView ver = line(28, Ui.INK_ON);
        ver.setText(getString(R.string.ota_current_version, installed));
        list.addView(ver, lineParams(16, 8));

        status = line(28, Ui.INK_ON);
        list.addView(status, lineParams(8, 8));
        progressRow = new LinearLayout(this);
        progressRow.setOrientation(LinearLayout.HORIZONTAL);
        progressRow.setGravity(Gravity.CENTER_VERTICAL);
        progressRow.setPaddingRelative(Ui.px(this, 28), 0, Ui.px(this, 28), 0);
        progressBar = new FilesActivity.Bar(this);
        progressRow.addView(progressBar, new LinearLayout.LayoutParams(0, Ui.px(this, 8), 1f));
        percent = new TextView(this);
        percent.setTextColor(Ui.INK_ON);
        Ui.text(percent, 26);
        LinearLayout.LayoutParams pp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        pp.setMarginStart(Ui.px(this, 16));
        progressRow.addView(percent, pp);
        progressRow.setVisibility(View.GONE);
        list.addView(progressRow, lineParams(4, 8));
        warning = line(26, Ui.INK);
        warning.setText(R.string.ota_install_warning);
        warning.setVisibility(View.GONE);
        list.addView(warning, lineParams(0, 8));

        buttons = new LinearLayout(this);
        buttons.setOrientation(LinearLayout.VERTICAL);
        Ui.noClip(buttons);
        LinearLayout.LayoutParams bp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        bp.topMargin = Ui.px(this, 12);
        list.addView(buttons, bp);

        list.addView(autoCheckRow());

        TextView help = line(24, Ui.INK);
        help.setAlpha(0.8f);
        help.setText(R.string.ota_help);
        list.addView(help, lineParams(20, 12));

        registerReceiver(progress, new IntentFilter(OtaDownloadService.ACTION_PROGRESS), Context.RECEIVER_NOT_EXPORTED);
        refresh();
    }

    @Override
    protected void onStart() {
        super.onStart();
        cool.attach();
    }

    @Override
    protected void onStop() {
        cool.detach();
        super.onStop();
    }

    @Override
    protected void onResume() {
        super.onResume();
        visible = true;
        if (!checking) loadLastCheck();      // every time: the daily job may have found something since
        handler.removeCallbacks(poll);
        handler.post(poll);
    }

    @Override
    protected void onPause() {
        visible = false;
        handler.removeCallbacks(poll);
        super.onPause();
    }

    @Override
    protected void onDestroy() {
        handler.removeCallbacksAndMessages(null);
        cool.destroy();
        try {
            unregisterReceiver(progress);
        } catch (IllegalArgumentException e) {
            // not registered
        }
        super.onDestroy();
    }

    @Override
    public void onBackPressed() {
        if (cool.back()) return;        // cooling before the restart: nothing to go back to
        if (notesPage != null) {
            closeNotes();
            return;
        }
        super.onBackPressed();
    }

    // ---------------------------------------------------------------------------------------------------------
    // Building
    // ---------------------------------------------------------------------------------------------------------

    private TextView line(int size, int color) {
        TextView t = new TextView(this);
        t.setTextColor(color);
        Ui.text(t, size);
        t.setLineSpacing(Ui.px(this, 6), 1f);
        t.setPaddingRelative(Ui.px(this, 28), 0, Ui.px(this, 28), 0);
        return t;
    }

    private LinearLayout.LayoutParams lineParams(int top, int bottom) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = Ui.px(this, top);
        lp.bottomMargin = Ui.px(this, bottom);
        return lp;
    }

    /** The daily check switch, its line under the label (as General's switch rows, two lines high). */
    private View autoCheckRow() {
        final OtaStore store = new OtaStore(this);
        final GeneralRows.Row r = GeneralRows.toggle(this, getText(R.string.ota_setting_auto_check), store.autoCheck());
        r.view.removeView(r.label);
        r.view.removeViewAt(0);                     // the spacer: the column takes the room
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setGravity(Gravity.CENTER_VERTICAL);
        col.setDuplicateParentStateEnabled(true);
        r.label.setMaxWidth(Integer.MAX_VALUE);
        col.addView(r.label, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));
        TextView s = new TextView(this);
        Ui.text(s, 24);
        s.setTextColor(Ui.INK);
        s.setAlpha(0.8f);
        s.setText(R.string.ota_setting_auto_check_summary);
        LinearLayout.LayoutParams sp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        sp.topMargin = Ui.px(this, 4);
        col.addView(s, sp);
        r.view.addView(col, 0, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        r.view.setMinimumHeight(Ui.px(this, Ui.ROW_H));
        r.view.setPaddingRelative(r.view.getPaddingStart(), Ui.px(this, 16), r.view.getPaddingEnd(), Ui.px(this, 16));
        LinearLayout.LayoutParams lp = (LinearLayout.LayoutParams) r.view.getLayoutParams();
        lp.height = ViewGroup.LayoutParams.WRAP_CONTENT;
        lp.topMargin = Ui.px(this, 12);
        r.view.setLayoutParams(lp);
        r.view.setOnClickListener(v -> r.toggle.toggle(() -> {
            store.setAutoCheck(r.toggle.isOn());
            Log.i(TAG, "ota screen: daily check " + (r.toggle.isOn() ? "on" : "off"));
        }));
        return r.view;
    }

    /** The text of a key of {@link OtaScreen} (an {@code ota_*} string approved by the user). */
    private static int text(String key) {
        switch (key) {
            case "status_installing": return R.string.ota_status_installing;
            case "status_restarting": return R.string.ota_status_restarting;
            case "notice_update_kept": return R.string.ota_notice_update_kept;
            case "status_installed": return R.string.ota_status_installed;
            case "status_rolled_back": return R.string.ota_status_rolled_back;
            case "error_install_failed": return R.string.ota_error_install_failed;
            case "error_verify_failed": return R.string.ota_error_verify_failed;
            case "error_restart_first": return R.string.ota_error_restart_first;
            case "error_not_newer": return R.string.ota_error_not_newer;
            case "error_no_space": return R.string.ota_error_no_space;
            case "status_verifying": return R.string.ota_status_verifying;
            case "status_unpacking": return R.string.update_status_unpacking;
            case "status_preparing": return R.string.update_status_preparing;
            case "status_ready": return R.string.ota_status_ready;
            case "status_downloading": return R.string.ota_status_downloading;
            case "status_waiting_network": return R.string.ota_status_waiting_network;
            case "status_paused": return R.string.ota_status_paused;
            case "status_download_failed": return R.string.ota_status_download_failed;
            case "status_withdrawn": return R.string.ota_status_withdrawn;
            case "status_checking": return R.string.ota_status_checking;
            case "status_available": return R.string.ota_status_available;
            case "status_up_to_date": return R.string.ota_status_up_to_date;
            case "status_check_failed": return R.string.ota_status_check_failed;
            case OtaScreen.BUTTON_CHECK: return R.string.ota_button_check;
            case OtaScreen.BUTTON_NOTES: return R.string.ota_button_release_notes;
            case OtaScreen.BUTTON_DOWNLOAD: return R.string.ota_button_download;
            case OtaScreen.BUTTON_PAUSE: return R.string.ota_button_pause;
            case OtaScreen.BUTTON_RESUME: return R.string.ota_button_resume;
            case OtaScreen.BUTTON_INSTALL: return R.string.ota_button_install;
            default: return 0;
        }
    }

    /** The one-time result notice's text after an update's restart ({@link OtaResultNoticeJob}). */
    static String noticeText(Context c, OtaResultNotice.Notice n) {
        int id = text(n.key);
        return id == 0 ? null : c.getString(id, n.args);
    }

    // ---------------------------------------------------------------------------------------------------------
    // State
    // ---------------------------------------------------------------------------------------------------------

    /** The last check's verdict, from the cache (no request); none when no check was ever made. */
    private void loadLastCheck() {
        final Context app = getApplicationContext();
        new Thread(() -> {
            try {
                OtaStore store = new OtaStore(app);
                OtaCheck.Result r = store.cached(OtaStore.publicKey(), OtaStore.currentSerial());
                boolean never = store.lastCheck() <= 0 && r.manifest == null;
                if (!checking) {
                    if (never) {
                        lastKind = null;
                    } else {
                        take(r);
                    }
                }
            } catch (RuntimeException e) {
                Log.w(TAG, "ota screen: cache: " + e);
            }
            runOnUiThread(this::refresh);
        }, "ota-screen-load").start();
    }

    private static void take(OtaCheck.Result r) {
        lastKind = r.kind;
        if (r.manifest != null) {
            lastVersion = r.manifest.version;
            lastSerial = r.manifest.serial;
            lastBytes = OtaScreen.downloadBytes(r.manifest);
            notesUrl = r.manifest.notesUrl;
        }
    }

    /** The helper's status, a result the user has already moved on from counting as IDLE. */
    private OtaStatus effective(OtaStatus raw) {
        if (!raw.isResult()) return raw;
        String seen = getSharedPreferences(PREFS, MODE_PRIVATE).getString(KEY_SEEN, "");
        return raw.line().equals(seen) ? OtaStatus.IDLE : raw;
    }

    /** The user acts: the helper result on screen is remembered as seen, the download's last end is forgotten. */
    private void moveOn() {
        if (helperRaw.isResult()) {
            getSharedPreferences(PREFS, MODE_PRIVATE).edit().putString(KEY_SEEN, helperRaw.line()).apply();
        }
        OtaDownloadService.forgetEnd();
        forgetInstallPress();
    }

    private void forgetInstallPress() {
        getSharedPreferences(PREFS, MODE_PRIVATE).edit().remove(KEY_INSTALL_LINE).remove(KEY_INSTALL_MTIME).apply();
    }

    private static String readStatus() {
        return readSmall(STATUS_PATH);
    }

    /** At most a status line's worth of a small helper file; null when it cannot be read (no file). */
    private static String readSmall(String path) {
        File f = new File(path);
        try (FileInputStream in = new FileInputStream(f)) {
            byte[] b = new byte[OtaStatus.LINE_MAX + 2];
            int n = 0, r;
            while (n < b.length && (r = in.read(b, n, b.length - n)) > 0) n += r;
            return new String(b, 0, n, StandardCharsets.UTF_8);
        } catch (IOException | RuntimeException e) {
            return null;
        }
    }

    private void refresh() {
        if (isDestroyed()) return;
        helperRaw = OtaStatus.parse(readStatus());
        OtaStatus helper = effective(helperRaw);
        long now = SystemClock.elapsedRealtime();
        // a stage cut short (REFUSED interrupted, or STAGING left by a killed helper): ring stage again, once
        if (!autoStaged && OtaHelperRules.stageAgain(helper, statusAgeMs(), serviceRunning(OtaHelperRules.STAGE_SERVICE),
                false)) {
            autoStaged = true;
            stagePendingLine = helperRaw.line();
            stagePendingUntil = now + PENDING_MS;
            if (request(OtaRequest.STAGE)) Log.i(TAG, "ota screen: stage cut short (" + helper.state + "), asked again");
        }
        if (downloadAfterClear) {
            if (OtaHelperRules.clearDone(SystemProperties.get(PROP, ""),
                    serviceRunning(OtaHelperRules.CLEAR_SERVICE))) {
                downloadAfterClear = false;
                downloadPendingUntil = now + PENDING_MS;
                service(OtaDownloadService.ACTION_START);
                Log.i(TAG, "ota screen: kept copies cleared, download started");
            } else if (now - clearAskedAt > CLEAR_WAIT_MS) {
                downloadAfterClear = false;
                Log.w(TAG, "ota screen: clear did not end, download not started");
            }
        }
        // a stage-time REFUSED fallback / boot_size whose files stay in incoming/, the fallback flag now ok: stage again
        String fallback = readSmall(OtaHelperRules.FALLBACK_PATH);
        if (!OtaDownloadService.running && OtaHelperRules.restageKept(helperRaw, fallback)) {
            String key = OtaHelperRules.restageKey(helperRaw);
            if (!key.equals(restagedKey) && OtaHelperRules.stageFree(SystemProperties.get(PROP, ""),
                    serviceRunning(OtaHelperRules.STAGE_SERVICE))) {
                restagedKey = key;
                stagePendingLine = helperRaw.line();
                stagePendingUntil = now + PENDING_MS;
                if (request(OtaRequest.STAGE)) Log.i(TAG, "ota screen: fallback ok, kept download staged again");
            }
        }
        // Check now on STAGED: another release (or none newer) found: drop the staged one, then offer the new one
        if (checkOnStagedLine != null && !checking) {
            String line = checkOnStagedLine;
            checkOnStagedLine = null;
            if (line.equals(helperRaw.line()) && OtaHelperRules.clearStaged(helperRaw, lastKind, lastSerial)) {
                if (request(OtaRequest.CLEAR)) {
                    clearingStaged = true;
                    clearStagedAt = now;
                    Log.i(TAG, "ota screen: staged " + helperRaw.serial + " superseded (" + lastKind + " "
                            + lastSerial + "), clear asked");
                }
            }
        }
        if (clearingStaged) {
            if (OtaHelperRules.clearDone(SystemProperties.get(PROP, ""),
                    serviceRunning(OtaHelperRules.CLEAR_SERVICE))) {
                clearingStaged = false;
                Log.i(TAG, "ota screen: staged copy cleared, helper now " + helperRaw.state);
            } else if (now - clearStagedAt > CLEAR_WAIT_MS) {
                clearingStaged = false;
                Log.w(TAG, "ota screen: clear of the staged copy did not end");
            } else {
                helper = OtaStatus.IDLE;     // shown as "checking" below
            }
        }
        // a stage just re-sent (helper NO_SPACE > Download): "verifying" until the helper writes a new line
        if (now < stagePendingUntil && helperRaw.line().equals(stagePendingLine)) {
            helper = STAGING;
        } else {
            stagePendingUntil = 0;
        }
        boolean running = OtaDownloadService.running;
        String end = running ? null : OtaDownloadService.lastEnd;
        // Download just pressed: "downloading" at once, until the service runs or ends
        if (running || end != null) downloadPendingUntil = 0;
        boolean starting = now < downloadPendingUntil || downloadAfterClear;
        // READY while an install waits for its second good start (INSTALLED, REFUSED 0 pending): the helper keeps it
        boolean readyFile = !running && new File(OtaDownloadService.INCOMING, OtaDownloadService.READY).isFile();
        // (a clear of the staged copy empties incoming/: no READY shown or staged meanwhile)
        boolean ready = readyFile && !clearingStaged && OtaHelperRules.readyShown(helperRaw);
        boolean paused = running && OtaDownloadService.paused;
        OtaScreen.DownloadState dl = new OtaScreen.DownloadState(running || starting,
                paused && OtaDownloadService.noNetwork,
                running ? OtaDownloadService.percent : 0, ready && !starting, end, OtaDownloadService.lastMissing,
                !starting && !clearingStaged && OtaHelperRules.readyNeedsRestart(readyFile, helperRaw));
        if (!starting && !clearingStaged && OtaHelperRules.ringStageForReady(readyFile, helperRaw, helper)) askStage();
        helperShown = helper;
        SharedPreferences p = getSharedPreferences(PREFS, MODE_PRIVATE);
        String pressed = p.getString(KEY_INSTALL_LINE, null);
        if (pressed != null && !pressed.equals(helperRaw.line())) forgetInstallPress();   // the helper moved on
        boolean refusedAgain = OtaHelperRules.installRefusedAgain(helper, statusMtime(),
                p.getString(KEY_INSTALL_LINE, null), p.getLong(KEY_INSTALL_MTIME, Long.MAX_VALUE));
        OtaScreen.View v = OtaScreen.show(lastKind, lastVersion, lastSerial, lastBytes, helper, dl,
                checking || clearingStaged, refusedAgain, OtaHelperRules.fallbackRefuses(fallback));
        if (running) v = OtaScreen.unpacking(v, OtaDownloadService.work);
        // Install just pressed: "checking" until the helper's apply service runs or its line changes
        boolean applyRunning = serviceRunning(OtaHelperRules.APPLY_SERVICE);
        if (applyRunning || !helperRaw.line().equals(applyPendingLine)) applyPendingUntil = 0;
        applyBusy = applyRunning || now < applyPendingUntil;
        boolean stageRunning = serviceRunning(OtaHelperRules.STAGE_SERVICE);
        OtaProgress prog = applyBusy || stageRunning ? OtaProgress.parse(readSmall(OtaProgress.PATH)) : null;
        OtaScreen.View shown = OtaScreen.during(v, helper, applyBusy, stageRunning, prog);
        render(shown);
        // the cooling is over: its card says the last check (with its percent), then the restart (user 2026-12-24)
        if (coolAsked && (applyBusy || helperRaw.state == OtaStatus.State.APPLYING)) {
            cool.stage(getString(text(shown.statusKey), shown.args), shown.progress, getText(R.string.ota_install_warning));
        }
        // apply asked after the cooling screen: anything but APPLYING once the helper has answered = no restart
        if (coolAsked && !applyBusy && helperRaw.state != OtaStatus.State.APPLYING) {
            coolAsked = false;
            cool.end();
        }
    }

    /** Apply was asked from behind the cooling screen. */
    private boolean coolAsked;

    private static final OtaStatus STAGING = OtaStatus.parse("STAGING 0");

    /** incoming/READY: the helper checks the download again and makes the rollback copy (once, not every second). */
    private static void askStage() {
        long now = SystemClock.elapsedRealtime();
        if (stageAskedAt != 0 && now - stageAskedAt < STAGE_RETRY_MS) return;
        stageAskedAt = now;
        // still "stage" while the stage service does not run: free (a foreign app may have set it)
        if (!OtaHelperRules.stageFree(SystemProperties.get(PROP, ""), serviceRunning(OtaHelperRules.STAGE_SERVICE))) {
            return;
        }
        if (request(OtaRequest.STAGE)) Log.i(TAG, "ota screen: download ready, stage asked");
    }

    /** As the screen does, without it: when a download ends ({@link OtaDownloadService}) and after a start. */
    static void stageInBackground(boolean justDownloaded) {
        boolean ready = !OtaDownloadService.running
                && new File(OtaDownloadService.INCOMING, OtaDownloadService.READY).isFile();
        if (OtaHelperRules.stageInBackground(ready, OtaStatus.parse(readStatus()), justDownloaded)) askStage();
    }

    private void render(OtaScreen.View v) {
        if (v.statusKey == null) {
            status.setVisibility(View.GONE);
        } else {
            Object[] args = new Object[v.args.length];
            for (int i = 0; i < args.length; i++) {
                Object a = v.args[i];
                args[i] = a instanceof OtaScreen.Bytes ? Formatter.formatFileSize(this, ((OtaScreen.Bytes) a).n) : a;
            }
            status.setText(getString(text(v.statusKey), args));
            status.setVisibility(View.VISIBLE);
        }
        warning.setVisibility(v.warning ? View.VISIBLE : View.GONE);
        if (v.progress >= 0) {
            progressBar.set(v.progress / 100f);
            percent.setText(String.format(Locale.getDefault(), "%d%%", v.progress));
            progressRow.setVisibility(View.VISIBLE);
        } else {
            progressRow.setVisibility(View.GONE);
        }
        if (v.buttons.equals(shownButtons)) return;
        View focus = getCurrentFocus();
        // opened while a check runs: the panel's list itself holds the focus (no row to take it), so nothing would be
        // highlighted when the buttons come
        boolean hadFocus = focus == null || focus == status || isInside(focus, buttons)
                || (focus instanceof ViewGroup && isInside(buttons, (ViewGroup) focus));
        buttons.removeAllViews();
        shownButtons = new ArrayList<>(v.buttons);
        for (final String key : shownButtons) {
            LinearLayout row = Ui.row(this, getText(text(key)), true);
            row.setOnClickListener(x -> onButton(key, x));
            buttons.addView(row);
        }
        if (buttons.getChildCount() > 0) {
            if (hadFocus && notesPage == null) buttons.getChildAt(0).requestFocus();
            status.setFocusable(false);
        } else if (hadFocus && notesPage == null) {
            // no button (a check runs): the focus waits on the status line and comes back to the first button, never
            // on the daily-check switch below, where the next OK would turn the daily checks off (UI walk S4)
            status.setFocusable(true);
            if (status.getVisibility() != View.VISIBLE || !status.requestFocus()) {
                panel.list.requestFocus(View.FOCUS_DOWN);
            }
        }
    }

    private static boolean isInside(View v, ViewGroup g) {
        for (Object p = v; p instanceof View; p = ((View) p).getParent()) if (p == g) return true;
        return false;
    }

    // ---------------------------------------------------------------------------------------------------------
    // Buttons
    // ---------------------------------------------------------------------------------------------------------

    private void onButton(String key, View from) {
        OtaScreen.Action a = OtaScreen.action(key, helperShown);
        Log.i(TAG, "ota screen: " + key + " (" + a.name().toLowerCase(Locale.ROOT) + ")");
        switch (a) {
            case CHECK:
                // on "Ready to install": the check's verdict may drop the staged release (refresh)
                checkOnStagedLine = helperShown.state == OtaStatus.State.STAGED && !clearingStaged
                        ? helperRaw.line() : null;
                moveOn();
                check();
                break;
            case NOTES:
                openNotes(from);
                break;
            case DOWNLOAD:
                if (OtaHelperRules.clearBeforeDownload(helperRaw,
                        getSharedPreferences(PREFS, MODE_PRIVATE).getString(KEY_CLEARED, null))) {
                    // the helper keeps staged/ + rollback/ after a refusal: clear them first; clear also empties
                    // incoming/, so the download starts only once it has ended (refresh)
                    moveOn();
                    if (request(OtaRequest.CLEAR)) {
                        getSharedPreferences(PREFS, MODE_PRIVATE).edit()
                                .putString(KEY_CLEARED, helperRaw.line()).apply();
                        downloadAfterClear = true;
                        clearAskedAt = SystemClock.elapsedRealtime();
                    }
                    break;
                }
                startDownload();
                break;
            case RESUME:
                startDownload();
                break;
            case STAGE:
                // helper NO_SPACE: the files stay in staged/; the helper checks the room again and stages from there.
                // Not marked as seen: if the helper finds too little room again it may write the very same line.
                OtaDownloadService.forgetEnd();
                stagePendingLine = helperRaw.line();
                stagePendingUntil = SystemClock.elapsedRealtime() + PENDING_MS;
                request(OtaRequest.STAGE);
                break;
            case PAUSE:
                service(OtaDownloadService.ACTION_STOP);
                break;
            case INSTALL:
                if (applyBusy || cool.running()) break;     // already asked: cooling, or the helper is checking
                cool.run(null, this::install);
                break;
            default:
                break;
        }
        refresh();
    }

    /** Cool (or the cool-down's time is up): apply, as Install now always did. */
    private void install() {
        if (isDestroyed() || applyBusy || !shownButtons.contains(OtaScreen.BUTTON_INSTALL)) {
            Log.i(TAG, "ota screen: install no longer offered after the cool-down");
            cool.end();
            return;
        }
        coolAsked = cool.isShowing();
        applyPendingLine = helperRaw.line();
        applyPendingUntil = SystemClock.elapsedRealtime() + PENDING_MS;
        if (OtaHelperRules.installAgain(helperShown)) {
            // a retry (REFUSED rearm/armed/restart, INSTALL_INCOMPLETE): the same line written again = failed again, no loop
            getSharedPreferences(PREFS, MODE_PRIVATE).edit().putString(KEY_INSTALL_LINE, helperRaw.line())
                    .putLong(KEY_INSTALL_MTIME, statusMtime()).apply();
        }
        request(OtaRequest.APPLY);
        refresh();
    }

    /**
     * Asks the root helper: first {@code incoming/REQUEST} holding exactly the command (REQUEST.tmp, fsync, rename,
     * mode 0600: the helper acts only on a property value that matches it, since any app can set the property while
     * SELinux is permissive), then {@code sys.chroma.ota}. Nothing is set when the file cannot be written.
     */
    private void startDownload() {
        moveOn();
        downloadPendingUntil = SystemClock.elapsedRealtime() + PENDING_MS;
        service(OtaDownloadService.ACTION_START);
    }

    private static boolean serviceRunning(String service) {
        return "running".equals(SystemProperties.get(OtaHelperRules.serviceProperty(service), ""));
    }

    /** Age of the status file (now - its mtime); -1 when unknown. */
    private static long statusMtime() {
        return new File(STATUS_PATH).lastModified();
    }

    private static long statusAgeMs() {
        long m = new File(STATUS_PATH).lastModified();
        return m <= 0 ? -1 : System.currentTimeMillis() - m;
    }

    private static boolean request(String command) {
        byte[] b = OtaRequest.content(command);
        if (b == null) return false;
        File tmp = new File(OtaDownloadService.INCOMING, OtaRequest.TMP);
        File req = new File(OtaDownloadService.INCOMING, OtaRequest.FILE);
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
            Log.w(TAG, "ota screen: " + command + ": request file: " + e);
            return false;
        }
        try {
            SystemProperties.set(PROP, command);
            return true;
        } catch (RuntimeException e) {
            req.delete();     // no property set: no request left waiting for a later, foreign trigger
            Log.w(TAG, "ota screen: " + command + ": " + e);
            return false;
        }
    }

    private void service(String action) {
        try {
            startForegroundService(new Intent(this, OtaDownloadService.class).setAction(action));
        } catch (RuntimeException e) {
            Log.w(TAG, "ota screen: download service: " + e);
        }
    }

    private void check() {
        if (checking) return;
        checking = true;
        final Context app = getApplicationContext();
        new Thread(() -> {
            OtaCheck.Result r;
            boolean fresh = false;
            try {
                synchronized (AboutUpdateActivity.class) {
                    OtaStore store = new OtaStore(app);
                    long now = System.currentTimeMillis();
                    fresh = OtaSchedule.manualAllowed(now, store.lastManual(), store.rateLimitedAt());
                    if (fresh) {
                        store.setLastManual(now);
                        r = OtaCheckJob.checkNow(app);
                    } else {
                        r = store.cached(OtaStore.publicKey(), OtaStore.currentSerial());
                    }
                }
            } catch (Throwable t) {
                r = OtaCheck.Result.of(OtaCheck.Kind.FAILED);
            }
            take(r);
            checking = false;
            Log.i(TAG, "ota screen: check result=" + r.kind.name().toLowerCase(Locale.ROOT)
                    + (fresh ? "" : " (held: cached result)"));
            runOnUiThread(this::refresh);
        }, "ota-screen-check").start();
        refresh();
    }

    // ---------------------------------------------------------------------------------------------------------
    // What's new
    // ---------------------------------------------------------------------------------------------------------

    private void openNotes(View from) {
        final String url = notesUrl;
        if (notesBusy || url == null) return;
        notesBusy = true;
        final String key = OtaNotes.key(getResources().getConfiguration().getLocales().get(0));
        final Context app = getApplicationContext();
        new Thread(() -> {
            String text = null;
            try {
                OtaStore store = new OtaStore(app);
                long now = System.currentTimeMillis();
                if (OtaSchedule.requestAllowed(now, store.rateLimitedAt())) {
                    OtaHttp http = OtaHttp.forDevice().withDeadline(OtaHttp.CHECK_LIMIT_MS);
                    for (String u : OtaNotes.urls(url, key)) {
                        OtaCheck.Response resp = http.get(u, null);
                        if (resp.code == 403 || resp.code == 429) {
                            store.setRateLimited(now);   // a day without requests; not a check
                            break;
                        }
                        if (resp.code == 200) text = OtaNotes.text(resp.body);
                        if (text != null) break;
                    }
                }
            } catch (IOException | RuntimeException e) {
                Log.w(TAG, "ota screen: notes: " + e);
            }
            final String shown = text;
            Log.i(TAG, "ota screen: notes " + (shown != null ? "shown" : "not available") + " (" + key + ")");
            runOnUiThread(() -> {
                notesBusy = false;
                if (shown != null && !isDestroyed() && notesPage == null) showNotes(shown, from);
            });
        }, "ota-screen-notes").start();
    }

    /** The notes on a glass page left of the panel, the panel hidden meanwhile (one panel at a time): the title,
     *  then the text (scrolls with Up/Down). */
    private void showNotes(String text, View from) {
        notesFrom = from;
        FrameLayout page = new FrameLayout(this);
        Ui.glass(page, Ui.PANEL_RADIUS);
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setPadding(Ui.px(this, 44), Ui.px(this, 12), Ui.px(this, 44), Ui.px(this, 32));
        col.addView(Ui.title(this, getText(R.string.ota_button_release_notes)),
                new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Ui.px(this, 120)));
        ScrollView scroll = new ScrollView(this);
        scroll.setVerticalScrollBarEnabled(false);
        scroll.setFocusable(true);
        scroll.setFocusableInTouchMode(true);
        TextView body = new TextView(this);
        body.setTextColor(Ui.INK_ON);
        Ui.text(body, 28);
        body.setLineSpacing(Ui.px(this, 8), 1f);
        body.setText(text);
        scroll.addView(body, new ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));
        col.addView(scroll, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        page.addView(col, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT));
        int gap = Ui.px(this, Ui.EDGE_GAP);
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT, Gravity.START | Gravity.TOP);
        lp.setMargins(gap, gap, Ui.px(this, Ui.PANEL_W) + gap * 2, gap);
        notesCover.hide(panel.box);
        panel.list.setDescendantFocusability(ViewGroup.FOCUS_BLOCK_DESCENDANTS);
        panel.root.addView(page, lp);
        notesPage = page;
        scroll.requestFocus();
    }

    private void closeNotes() {
        panel.root.removeView(notesPage);
        notesPage = null;
        panel.list.setDescendantFocusability(ViewGroup.FOCUS_AFTER_DESCENDANTS);
        notesCover.show();
        if (notesFrom != null && notesFrom.isAttachedToWindow()) {
            notesFrom.requestFocus();
        } else if (buttons.getChildCount() > 0) {
            // the state changed while the notes showed: the buttons were rebuilt, so the first one takes the focus
            buttons.getChildAt(0).requestFocus();
        } else if (getCurrentFocus() == null) {
            panel.list.requestFocus();
        }
        notesFrom = null;
    }
}
