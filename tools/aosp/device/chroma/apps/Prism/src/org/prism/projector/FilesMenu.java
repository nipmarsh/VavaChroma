package org.prism.projector;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.util.Log;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

import org.prism.projector.core.CardBack;
import org.prism.projector.core.FileSort;

import java.util.ArrayList;
import java.util.List;

/**
 * Files' Menu panel (mockup 03) and its cards (mockups 04 and 05, and the delete question drawn like 05).
 * <p>The panel: a near-opaque dark glass panel at the right over the dimmed page, titled with the focused file's name
 * (or the folder's). Rows, as VAVA's: Set as screensaver (images only), Copy, Cut, Paste (All only; greyed and
 * skipped while nothing is copied), Delete, then Sort by (All only) under a divider. Copy, Cut, Delete and Set as
 * screensaver need a focused file or folder. Keys: Up/Down move (shake at the ends), OK or Right opens or applies,
 * Left and Back go up from Sort by, Back closes the first level, Menu closes.
 */
final class FilesMenu {
    private static final String TAG = PlayerEngine.TAG;

    /** What the panel reads and starts; the browser implements it. */
    interface Host {
        FrameLayout menuRoot();
        CharSequence menuTitle();
        /** A file or folder has the focus (Copy, Cut, Delete). */
        boolean hasItem();
        /** The focused item is an image file (Set as screensaver). */
        boolean itemIsImage();
        /** The real folder is shown (Paste, Sort by). */
        boolean inAll();
        /** Something is copied or cut. */
        boolean canPaste();
        FileSort.By sortBy();
        void applySort(FileSort.By by);
        void setScreensaver();
        void copy(boolean cut);
        void paste();
        void askDelete();
        void menuClosed();
    }

    private final Context c;
    private final Host host;
    private View dim;
    private LinearLayout panel;
    private final List<View> rowViews = new ArrayList<>();
    private final List<Runnable> oks = new ArrayList<>();
    private final List<Boolean> enabled = new ArrayList<>();
    private int focus;
    private boolean inSub;
    /** The Delete row of the first level, or -1 (Cancel or Back on the delete question comes back to it). */
    private int deleteRow = -1;

    FilesMenu(Context c, Host host) {
        this.c = c;
        this.host = host;
    }

    boolean isOpen() {
        return panel != null;
    }

    /** True when the panel has at least one row for the current focus (else nothing opens). */
    static boolean hasRows(Host h) {
        return h.hasItem() || h.inAll();
    }

    void open() {
        FrameLayout root = host.menuRoot();
        dim = new View(c);
        dim.setBackgroundColor(0x73000000);
        root.addView(dim, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT));
        showMain(0);
        Log.i(TAG, "media files menu open");
    }

    /** Opens the panel with the Delete row focused: back from the delete question (one panel at a time). */
    void openAtDelete() {
        open();
        if (deleteRow >= 0) focusRow(deleteRow, 1);
    }

    void close() {
        if (panel == null) return;
        FrameLayout root = host.menuRoot();
        root.removeView(panel);
        root.removeView(dim);
        panel = null;
        dim = null;
        Log.i(TAG, "media files menu closed");
        host.menuClosed();
    }

    private void begin(CharSequence head) {
        FrameLayout root = host.menuRoot();
        if (panel != null) root.removeView(panel);
        panel = new LinearLayout(c);
        panel.setOrientation(LinearLayout.VERTICAL);
        // Over a page, not a picture: a near-opaque dark glass, so the header and clock do not show through.
        panel.setBackground(Ui.shape(0xF2141418, Ui.fx(c, PhotoMenu.RADIUS),
                Math.max(1, Math.round(Ui.fx(c, 1.5f))), 0x1FFFFFFF));
        panel.setPadding(Ui.px(c, PhotoMenu.PAD), Ui.px(c, 14), Ui.px(c, PhotoMenu.PAD), Ui.px(c, PhotoMenu.PAD));
        Ui.noClip(panel);
        TextView h = MediaUi.label(c, head, 34, 700, Ui.INK_ON);
        h.setGravity(Gravity.CENTER_VERTICAL);
        h.setPadding(Ui.px(c, 26), 0, Ui.px(c, 26), 0);
        panel.addView(h, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Ui.px(c, 84)));
        FrameLayout.LayoutParams lp = MediaUi.at(Ui.px(c, PhotoMenu.PANEL_W), ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.END | Gravity.TOP);
        int e = Ui.px(c, PhotoMenu.EDGE);
        lp.setMargins(e, e, e, e);
        root.addView(panel, lp);
        rowViews.clear();
        oks.clear();
        enabled.clear();
    }

    private LinearLayout row(boolean on) {
        LinearLayout r = new LinearLayout(c);
        r.setOrientation(LinearLayout.HORIZONTAL);
        r.setGravity(Gravity.CENTER_VERTICAL);
        r.setFocusable(on);
        r.setFocusableInTouchMode(on);
        r.setDefaultFocusHighlightEnabled(false);
        r.setBackground(MediaUi.focusBg(c, Ui.fx(c, PhotoMenu.ROW_RADIUS)));
        r.setPadding(Ui.px(c, 26), 0, Ui.px(c, 26), 0);
        if (!on) r.setAlpha(0.4f);
        return r;
    }

    private void add(LinearLayout r, boolean on, Runnable ok) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                Ui.px(c, PhotoMenu.ROW_H));
        lp.bottomMargin = Ui.px(c, 6);
        panel.addView(r, lp);
        rowViews.add(r);
        oks.add(ok);
        enabled.add(on);
    }

    private TextView labelled(LinearLayout r, int glyph, CharSequence label) {
        r.addView(new FilesActivity.Glyph(c, glyph, Ui.INK_ON, 1.8f),
                new LinearLayout.LayoutParams(Ui.px(c, 32), Ui.px(c, 32)));
        TextView l = MediaUi.label(c, label, 27, 500, Ui.INK_ON);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        lp.leftMargin = Ui.px(c, 20);
        r.addView(l, lp);
        return l;
    }

    private void action(int glyph, int label, boolean on, Runnable ok) {
        LinearLayout r = row(on);
        labelled(r, glyph, c.getText(label));
        add(r, on, () -> {
            close();
            ok.run();
        });
    }

    private void showMain(int at) {
        inSub = false;
        begin(host.menuTitle());
        if (host.hasItem() && host.itemIsImage()) {
            action(FilesActivity.Glyph.SAVER, R.string.media_set_screensaver, true, host::setScreensaver);
        }
        if (host.hasItem()) {
            action(FilesActivity.Glyph.COPY, R.string.media_copy, true, () -> host.copy(false));
            action(FilesActivity.Glyph.CUT, R.string.media_cut, true, () -> host.copy(true));
        }
        if (host.inAll()) action(FilesActivity.Glyph.PASTE, R.string.media_paste, host.canPaste(), host::paste);
        deleteRow = host.hasItem() ? rowViews.size() : -1;
        if (host.hasItem()) action(FilesActivity.Glyph.BIN, R.string.media_delete, true, host::askDelete);
        if (host.inAll()) {
            if (!rowViews.isEmpty()) {
                View line = new View(c);
                line.setBackgroundColor(Ui.LINE);
                LinearLayout.LayoutParams dp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                        Math.max(1, Ui.px(c, 2)));
                dp.setMargins(Ui.px(c, 26), Ui.px(c, 10), Ui.px(c, 26), Ui.px(c, 16));
                panel.addView(line, dp);
            }
            LinearLayout r = row(true);
            labelled(r, FilesActivity.Glyph.SORT, c.getText(R.string.media_sort_by));
            TextView v = MediaUi.label(c, sortLabel(c, host.sortBy()), 24, 400, 0);
            v.setTextColor(Ui.valueInk());
            v.setDuplicateParentStateEnabled(true);
            r.addView(v, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT));
            Ui.Chevron ch = new Ui.Chevron(c);
            ch.setDuplicateParentStateEnabled(true);
            LinearLayout.LayoutParams cp = new LinearLayout.LayoutParams(Ui.px(c, 14), Ui.px(c, 24));
            cp.leftMargin = Ui.px(c, 14);
            r.addView(ch, cp);
            add(r, true, this::showSort);
        }
        focusRow(at < 0 ? rowViews.size() - 1 : at, 1);
    }

    static CharSequence sortLabel(Context c, FileSort.By by) {
        switch (by) {
            case DATE: return c.getText(R.string.media_sort_date);
            case SIZE: return c.getText(R.string.media_sort_size);
            case TYPE: return c.getText(R.string.media_sort_type);
            default: return c.getText(R.string.media_sort_name);
        }
    }

    private void showSort() {
        inSub = true;
        begin(c.getText(R.string.media_sort_by));
        final FileSort.By[] all = FileSort.By.values();
        final List<MusicPlayerActivity.Glyph> radios = new ArrayList<>();
        int sel = 0;
        for (int i = 0; i < all.length; i++) {
            final int k = i;
            LinearLayout r = row(true);
            MusicPlayerActivity.Glyph rd = new MusicPlayerActivity.Glyph(c, MusicPlayerActivity.Glyph.RADIO, Ui.INK_ON);
            boolean on = all[i] == host.sortBy();
            if (on) sel = i;
            rd.setOn(on);
            LinearLayout.LayoutParams rp = new LinearLayout.LayoutParams(Ui.px(c, 30), Ui.px(c, 30));
            rp.rightMargin = Ui.px(c, 20);
            r.addView(rd, rp);
            r.addView(MediaUi.label(c, sortLabel(c, all[i]), 27, 500, Ui.INK_ON),
                    new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            radios.add(rd);
            add(r, true, () -> {
                host.applySort(all[k]);
                for (int j = 0; j < radios.size(); j++) radios.get(j).setOn(j == k);
            });
        }
        focusRow(sel, 1);
    }

    /** Focuses row i, or the next enabled one in direction dir; false when there is none. */
    private boolean focusRow(int i, int dir) {
        for (int j = i; j >= 0 && j < rowViews.size(); j += dir) {
            if (enabled.get(j)) {
                focus = j;
                rowViews.get(j).requestFocus();
                return true;
            }
        }
        return dir > 0 && focusRow(i - 1, -1);
    }

    boolean onKey(KeyEvent e) {
        int code = e.getKeyCode();
        boolean down = e.getAction() == KeyEvent.ACTION_DOWN;
        boolean first = down && e.getRepeatCount() == 0;
        switch (code) {
            case KeyEvent.KEYCODE_BACK:
            case KeyEvent.KEYCODE_DPAD_LEFT:
                if (!first) return true;
                if (inSub) showMain(-1);
                else if (code == KeyEvent.KEYCODE_BACK) close();
                return true;
            case KeyEvent.KEYCODE_MENU:
                if (first) close();
                return true;
            case KeyEvent.KEYCODE_DPAD_UP:
            case KeyEvent.KEYCODE_DPAD_DOWN:
                if (down) {
                    int d = code == KeyEvent.KEYCODE_DPAD_DOWN ? 1 : -1;
                    int to = focus + d;
                    while (to >= 0 && to < rowViews.size() && !enabled.get(to)) to += d;
                    if (to < 0 || to >= rowViews.size()) MediaUi.shake(rowViews.get(focus));
                    else focusRow(to, d);
                }
                return true;
            case KeyEvent.KEYCODE_DPAD_RIGHT:
                if (first && !inSub && focus < oks.size() && enabled.get(focus)) oks.get(focus).run();
                return true;
            case KeyEvent.KEYCODE_DPAD_CENTER:
            case KeyEvent.KEYCODE_ENTER:
            case KeyEvent.KEYCODE_NUMPAD_ENTER:
                if (first && focus < oks.size() && enabled.get(focus)) oks.get(focus).run();
                return true;
            default:
                return true;
        }
    }

    // -----------------------------------------------------------------------------------------------------------
    // Cards
    // -----------------------------------------------------------------------------------------------------------

    /** The card look over the dimmed page: near-opaque dark glass, like the panel. */
    private static LinearLayout cardBox(Context c) {
        LinearLayout l = new LinearLayout(c);
        l.setOrientation(LinearLayout.VERTICAL);
        l.setPadding(Ui.px(c, 76), Ui.px(c, 60), Ui.px(c, 76), Ui.px(c, 56));
        l.setBackground(Ui.shape(0xF2141418, Ui.fx(c, 40), Math.max(1, Math.round(Ui.fx(c, 1.5f))), 0x1FFFFFFF));
        Ui.noClip(l);
        return l;
    }

    static TextView pill(Context c, CharSequence s) {
        TextView b = MediaUi.label(c, s, 27, 600, 0);
        b.setTextColor(Ui.buttonInk());
        b.setGravity(Gravity.CENTER);
        b.setFocusable(true);
        b.setFocusableInTouchMode(true);
        b.setDefaultFocusHighlightEnabled(false);
        b.setBackground(Ui.buttonBg(c, Ui.fx(c, 36)));
        b.setPadding(Ui.px(c, 44), 0, Ui.px(c, 44), 0);
        b.setMinWidth(Ui.px(c, 190));
        return b;
    }

    /**
     * A modal card on {@code root}; {@link #dismiss} removes it. One panel at a time (ruling 2026-12-19): the page
     * under it (grid, category panel, header) is hidden while it shows, and comes back with the same tile focused.
     */
    abstract static class Card {
        final FrameLayout root;
        final Context c;
        final View dim;
        final LinearLayout box;
        final long shownAt = android.os.SystemClock.uptimeMillis();
        private final Ui.Cover cover = new Ui.Cover();

        Card(FrameLayout root, int width) {
            this.root = root;
            c = root.getContext();
            cover.hideChildren(root);       // before the card is added: the focused tile is remembered
            dim = new View(c);
            dim.setBackgroundColor(0x73000000);
            dim.setClickable(true);
            root.addView(dim, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT));
            box = cardBox(c);
            root.addView(box, MediaUi.at(width > 0 ? Ui.px(c, width) : ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER));
        }

        void dismiss() {
            root.removeView(box);
            root.removeView(dim);
            cover.show();
        }

        boolean showing() {
            return box.getParent() != null;
        }

        /** Every key while the card shows. */
        abstract boolean onKey(KeyEvent e);
    }

    /** What a question card's buttons do: button 0 or 1, the Always box, or -1 for Back. */
    interface Answer {
        void done(int button, boolean always);
    }

    /**
     * A question (mockup 05): the text, an optional name under it, an optional "Always" check box, and two pill
     * buttons; {@code focusFirst} picks which button starts focused. Left/Right move between the buttons, Up/Down
     * between the box and the buttons, OK answers (or ticks the box), Back answers -1.
     */
    static final class Question extends Card {
        private final TextView b0, b1;
        private final CheckBox check;
        private final Answer answer;
        private View focused;

        Question(FrameLayout root, CharSequence text, CharSequence name, boolean always, CharSequence button0,
                 CharSequence button1, int focusFirst, Answer answer) {
            super(root, 820);
            this.answer = answer;
            TextView t = MediaUi.label(c, text, 34, 600, Ui.INK_ON);
            box.addView(t);
            if (name != null) {
                TextView n = MediaUi.label(c, name, 27, 500, Ui.INK_DIM);
                n.setSingleLine(true);
                n.setEllipsize(android.text.TextUtils.TruncateAt.MIDDLE);
                LinearLayout.LayoutParams np = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT);
                np.topMargin = Ui.px(c, 14);
                box.addView(n, np);
            }
            if (always) {
                LinearLayout r = new LinearLayout(c);
                r.setOrientation(LinearLayout.HORIZONTAL);
                r.setGravity(Gravity.CENTER_VERTICAL);
                r.setFocusable(true);
                r.setFocusableInTouchMode(true);
                r.setDefaultFocusHighlightEnabled(false);
                r.setBackground(MediaUi.focusBg(c, Ui.fx(c, 18)));
                r.setPadding(Ui.px(c, 14), Ui.px(c, 8), Ui.px(c, 24), Ui.px(c, 8));
                this.check = new CheckBox(c);
                r.addView(this.check, new LinearLayout.LayoutParams(Ui.px(c, 32), Ui.px(c, 32)));
                TextView l = MediaUi.label(c, c.getText(R.string.media_always), 27, 500, Ui.INK_ON);
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT);
                lp.leftMargin = Ui.px(c, 18);
                r.addView(l, lp);
                LinearLayout.LayoutParams rp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT);
                rp.topMargin = Ui.px(c, 40);
                rp.leftMargin = -Ui.px(c, 14);
                box.addView(r, rp);
                this.check.row = r;
            } else {
                this.check = null;
            }
            LinearLayout buttons = new LinearLayout(c);
            buttons.setOrientation(LinearLayout.HORIZONTAL);
            buttons.setGravity(Gravity.END);
            Ui.noClip(buttons);
            b0 = pill(c, button0);
            b1 = pill(c, button1);
            buttons.addView(b0, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, Ui.px(c, 72)));
            LinearLayout.LayoutParams p1 = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
                    Ui.px(c, 72));
            p1.leftMargin = Ui.px(c, 24);
            buttons.addView(b1, p1);
            LinearLayout.LayoutParams bp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT);
            bp.topMargin = Ui.px(c, always ? 36 : 48);
            box.addView(buttons, bp);
            focus(focusFirst == 0 ? b0 : b1);
        }

        private void focus(View v) {
            focused = v;
            v.requestFocus();
        }

        @Override boolean onKey(KeyEvent e) {
            boolean first = e.getAction() == KeyEvent.ACTION_DOWN && e.getRepeatCount() == 0;
            if (!first) return true;
            switch (e.getKeyCode()) {
                case KeyEvent.KEYCODE_BACK:
                    dismiss();
                    answer.done(-1, false);
                    return true;
                case KeyEvent.KEYCODE_DPAD_LEFT:
                    if (focused == b1) focus(b0);
                    else MediaUi.shake(focused);
                    return true;
                case KeyEvent.KEYCODE_DPAD_RIGHT:
                    if (focused == b0) focus(b1);
                    else MediaUi.shake(focused);
                    return true;
                case KeyEvent.KEYCODE_DPAD_UP:
                    if (check != null && focused != check.row) focus(check.row);
                    else MediaUi.shake(focused);
                    return true;
                case KeyEvent.KEYCODE_DPAD_DOWN:
                    if (check != null && focused == check.row) focus(b0);
                    else MediaUi.shake(focused);
                    return true;
                case KeyEvent.KEYCODE_DPAD_CENTER:
                case KeyEvent.KEYCODE_ENTER:
                case KeyEvent.KEYCODE_NUMPAD_ENTER:
                    if (check != null && focused == check.row) {
                        check.set(!check.on);
                        return true;
                    }
                    dismiss();
                    answer.done(focused == b0 ? 0 : 1, check != null && check.on);
                    return true;
                default:
                    return true;
            }
        }
    }

    /** The copy progress card (mockup 04): Source, Target, the file bar, the total bar and Stop copy. */
    static final class CopyCard extends Card {
        private final TextView source, target, fileName, fileBytes, count, totalBytes, stop;
        private final FilesActivity.Bar fileBar, totalBar;
        private final Runnable onStop, onBack;
        private boolean stopSent;

        /** {@code onBack}: Back when the copy no longer runs, or a second Back after Stop: close the card here. */
        CopyCard(FrameLayout root, boolean move, Runnable onStop, Runnable onBack) {
            super(root, 1040);
            this.onStop = onStop;
            this.onBack = onBack;
            box.addView(MediaUi.label(c, c.getText(move ? R.string.media_cut : R.string.media_copy), 40, 700,
                    Ui.INK_ON));
            source = pathRows(R.string.media_copy_source, 30);
            target = pathRows(R.string.media_copy_target, 20);
            fileBar = bar(48);
            fileName = new TextView(c);
            fileBytes = new TextView(c);
            texts(fileName, fileBytes);
            totalBar = bar(36);
            count = new TextView(c);
            totalBytes = new TextView(c);
            texts(count, totalBytes);
            LinearLayout b = new LinearLayout(c);
            b.setGravity(Gravity.END);
            Ui.noClip(b);
            stop = pill(c, c.getText(R.string.media_stop_copy));
            b.addView(stop, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, Ui.px(c, 72)));
            LinearLayout.LayoutParams bp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT);
            bp.topMargin = Ui.px(c, 44);
            box.addView(b, bp);
            stop.requestFocus();
        }

        private TextView pathRows(int label, int top) {
            TextView l = MediaUi.label(c, c.getText(label), 26, 500, Ui.INK);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.topMargin = Ui.px(c, top);
            box.addView(l, lp);
            TextView v = MediaUi.label(c, "", 28, 500, Ui.INK_ON);
            v.setSingleLine(true);
            v.setEllipsize(android.text.TextUtils.TruncateAt.MIDDLE);
            LinearLayout.LayoutParams vp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT);
            vp.topMargin = Ui.px(c, 6);
            box.addView(v, vp);
            return v;
        }

        private FilesActivity.Bar bar(int top) {
            FilesActivity.Bar b = new FilesActivity.Bar(c);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                    Ui.px(c, 6));
            lp.topMargin = Ui.px(c, top);
            box.addView(b, lp);
            return b;
        }

        private void texts(TextView left, TextView right) {
            LinearLayout r = new LinearLayout(c);
            r.setOrientation(LinearLayout.HORIZONTAL);
            for (TextView t : new TextView[] {left, right}) {
                t.setTextColor(Ui.INK);
                Ui.text(t, 24, 500);
                t.setSingleLine(true);
                MediaUi.tabular(t);
            }
            left.setEllipsize(android.text.TextUtils.TruncateAt.MIDDLE);
            right.setGravity(Gravity.END);
            r.addView(left, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            LinearLayout.LayoutParams rp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT);
            rp.leftMargin = Ui.px(c, 24);
            r.addView(right, rp);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.topMargin = Ui.px(c, 14);
            box.addView(r, lp);
        }

        void update(CharSequence src, CharSequence tgt, String name, long fileDone, long fileSize, int index,
                    int total, long done, long bytes) {
            source.setText(src);
            target.setText(tgt);
            fileName.setText(name);
            fileBytes.setText(org.prism.projector.core.StorageText.size(fileDone) + " / "
                    + org.prism.projector.core.StorageText.size(fileSize));
            fileBar.set(fileSize <= 0 ? 1f : (float) fileDone / fileSize);
            count.setText(index + " / " + total);
            totalBytes.setText(org.prism.projector.core.StorageText.size(done) + " / "
                    + org.prism.projector.core.StorageText.size(bytes));
            totalBar.set(bytes <= 0 ? 1f : (float) done / bytes);
        }

        @Override boolean onKey(KeyEvent e) {
            boolean first = e.getAction() == KeyEvent.ACTION_DOWN && e.getRepeatCount() == 0;
            int k = e.getKeyCode();
            if (first && (k == KeyEvent.KEYCODE_DPAD_CENTER || k == KeyEvent.KEYCODE_ENTER
                    || k == KeyEvent.KEYCODE_NUMPAD_ENTER)) {
                stopNow();
            } else if (first && k == KeyEvent.KEYCODE_BACK) {
                // never a trap (audit S13): Back is Stop copy while it runs; after Stop, or with no copy running, it
                // closes the card
                if (CardBack.copy(FileCopyService.running, stopSent) == CardBack.Action.STOP) stopNow();
                else onBack.run();
            }
            return true; // the copy runs on; Stop copy (or Back) ends it
        }

        private void stopNow() {
            stopSent = true;
            stop.setEnabled(false);
            onStop.run();
        }
    }

    /**
     * A text-only card while something runs (VAVA's "Deleting, please wait…"); keys wait. A delete stuck on a stalled
     * stick cannot trap the remote: after {@link CardBack#BUSY_ESCAPE_MS} Back closes the card (the work goes on).
     */
    static final class Busy extends Card {
        private final Runnable onBack;

        Busy(FrameLayout root, CharSequence text, Runnable onBack) {
            super(root, 640);
            this.onBack = onBack;
            box.addView(MediaUi.label(c, text, 30, 600, Ui.INK_ON));
        }

        @Override boolean onKey(KeyEvent e) {
            if (e.getKeyCode() == KeyEvent.KEYCODE_BACK && e.getAction() == KeyEvent.ACTION_DOWN
                    && e.getRepeatCount() == 0
                    && CardBack.busy(shownAt, android.os.SystemClock.uptimeMillis()) == CardBack.Action.CLOSE) {
                dismiss();
                onBack.run();
            }
            return true;
        }
    }

    /** The "Always" box: a rounded square, white with a dark tick when on. */
    static final class CheckBox extends View {
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF r = new RectF();
        private final Path tick = new Path();
        boolean on;
        View row;

        CheckBox(Context c) {
            super(c);
            p.setStrokeCap(Paint.Cap.ROUND);
            p.setStrokeJoin(Paint.Join.ROUND);
        }

        void set(boolean v) {
            on = v;
            invalidate();
        }

        @Override protected void onDraw(Canvas cv) {
            float s = Math.min(getWidth(), getHeight());
            float sw = s / 14f;
            r.set(sw, sw, s - sw, s - sw);
            if (on) {
                p.setStyle(Paint.Style.FILL);
                p.setColor(Ui.INK_ON);
                cv.drawRoundRect(r, s * 0.22f, s * 0.22f, p);
                p.setStyle(Paint.Style.STROKE);
                p.setStrokeWidth(sw * 1.4f);
                p.setColor(0xFF141418);
                tick.reset();
                tick.moveTo(s * 0.27f, s * 0.52f);
                tick.lineTo(s * 0.44f, s * 0.68f);
                tick.lineTo(s * 0.74f, s * 0.34f);
                cv.drawPath(tick, p);
            } else {
                p.setStyle(Paint.Style.STROKE);
                p.setStrokeWidth(sw);
                p.setColor(0xB3FFFFFF);
                cv.drawRoundRect(r, s * 0.22f, s * 0.22f, p);
            }
        }
    }
}
