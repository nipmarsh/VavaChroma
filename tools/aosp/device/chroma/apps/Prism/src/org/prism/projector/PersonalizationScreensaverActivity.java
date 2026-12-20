package org.prism.projector;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.drawable.BitmapDrawable;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import org.prism.projector.core.PersonalizationScreensaverSession;

import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * VAVA's Screensaver screen (GFSettings custom/ScreenSaverFragment, fragment_screen_saver, screen_saver_item): a full
 * #121212 screen, the title "Customized screensaver" and the line "Press Menu button to preview" with the
 * menu-key picture, and one row of pictures: the built-in default first, then every file of /sdcard/ScreenSaver.
 * The focused picture is 1.2 times bigger and fully lit (the others at half), its name turns #F0F0F0; the check mark
 * is on the one in use. OK writes the choice (see {@link PersonalizationScreensaverSession}); the Menu key shows the
 * focused picture full screen, and while it shows any key only closes it (Back included). Nothing is written on open
 * or on Back.
 *
 * <p>VAVA's preview view starts out visible (empty), so its first key press is only eaten by "closing" it; that looks
 * like a bug and is not copied ({@link #SWALLOW_FIRST_KEY}).
 *
 * <p>Test hook (alias {@code .ScreensaverHook}, WRITE_SECURE_SETTINGS holders only): {@code --ei position N} chooses
 * the picture at position N (0 = default; clamped), {@code --ez undo true} puts back the stored value read on open
 * ({@code --ez force true}: writes it even when equal).
 */
public class PersonalizationScreensaverActivity extends Activity {
    /** VAVA's first key press after opening only hides its (invisible) preview view; off here. */
    static final boolean SWALLOW_FIRST_KEY = false;

    private PersonalizationScreensaverSession session;
    private final List<Item> items = new ArrayList<>();
    private HorizontalScrollView scroll;
    private ImageView preview;
    private int currentFocus;
    private boolean swallowPending = SWALLOW_FIRST_KEY;
    private boolean closing;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService pool = Executors.newSingleThreadExecutor();
    private int previewToken;

    /** One picture of the row (screen_saver_item). */
    private final class Item {
        final int position;
        final LinearLayout view;
        final ImageView image;
        final TextView label;
        final PersonalizationUi.Check check;
        boolean loaded;
        boolean loading;
        Bitmap bitmap;

        Item(Context c, int position, String name) {
            this.position = position;
            view = new LinearLayout(c);
            view.setOrientation(LinearLayout.VERTICAL);
            view.setFocusable(true);
            view.setClickable(true);
            view.setAlpha(0.5f);
            PersonalizationUi.noClip(view);
            LinearLayout.LayoutParams vlp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT);
            vlp.setMarginEnd(Ui.px(c, 90));
            view.setLayoutParams(vlp);
            image = new ImageView(c);
            view.addView(image, new LinearLayout.LayoutParams(Ui.px(c, 440), Ui.px(c, 280)));
            LinearLayout caption = new LinearLayout(c);
            caption.setOrientation(LinearLayout.HORIZONTAL);
            caption.setGravity(Gravity.CENTER);
            label = new TextView(c);
            Ui.text(label, 28);
            label.setTextColor(Ui.INK);
            label.setGravity(Gravity.CENTER);
            label.setText(name == null ? getString(R.string.pers_default_image) : name);
            caption.addView(label, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT));
            check = new PersonalizationUi.Check(c);
            check.setVisibility(View.INVISIBLE);
            LinearLayout.LayoutParams cp = new LinearLayout.LayoutParams(Ui.px(c, 28), Ui.px(c, 28));
            cp.setMarginStart(Ui.px(c, 14));
            caption.addView(check, cp);
            LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(Ui.px(c, 440), ViewGroup.LayoutParams.WRAP_CONTENT);
            clp.topMargin = Ui.px(c, 20);
            view.addView(caption, clp);
            if (name == null) {                                    // the default picture needs no file: show it at once
                image.setBackground(PersonalizationUi.stretched(PersonalizationUi.defaultImage(), Ui.px(c, 10)));
                loaded = true;
            }
            view.setOnClickListener(v -> choose(position));
            view.setOnFocusChangeListener((v, has) -> {
                if (has) {
                    currentFocus = position;
                    v.setPivotX(v.getWidth() / 2f);
                    v.setPivotY(v.getHeight());
                    Grow.ease(v, 1.2f, 50);
                    v.setAlpha(1f);
                    label.setTextColor(Ui.INK_ON);
                } else {
                    Grow.ease(v, 1f, 50);
                    v.setAlpha(0.5f);
                    label.setTextColor(Ui.INK);
                }
            });
        }
    }

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        getWindow().clearFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND);
        session = new PersonalizationScreensaverSession(new PersonalizationSettings.Screensaver(this));
        session.open();                                          // lists the folder and reads the value: no write

        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(Ui.FOCUS_SCREEN);                // #121212, as the focus screen's
        PersonalizationUi.noClip(root);
        setContentView(root, new ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        TextView title = new TextView(this);
        title.setText(R.string.pers_custom_title);
        title.setTextColor(Ui.INK_ON);
        Ui.text(title, 36);
        FrameLayout.LayoutParams tp = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP | Gravity.START);
        tp.topMargin = Ui.px(this, 140);                         // 70dp
        tp.setMarginStart(Ui.px(this, 160));                     // 80dp
        root.addView(title, tp);

        PersonalizationUi.MenuKeyIcon icon = new PersonalizationUi.MenuKeyIcon(this);
        FrameLayout.LayoutParams ip = new FrameLayout.LayoutParams(Ui.px(this, 139), Ui.px(this, 40), Gravity.TOP | Gravity.END);
        ip.topMargin = Ui.px(this, 146);
        ip.setMarginEnd(Ui.px(this, 565));
        root.addView(icon, ip);

        TextView hint = new TextView(this);
        hint.setText(R.string.pers_press_menu);
        hint.setTextColor(Ui.INK_ON);
        Ui.text(hint, 28);
        FrameLayout.LayoutParams hp = new FrameLayout.LayoutParams(Ui.px(this, 405), Ui.px(this, 41), Gravity.TOP | Gravity.END);
        hp.topMargin = Ui.px(this, 146);
        hp.setMarginEnd(Ui.px(this, 160));
        root.addView(hint, hp);

        scroll = new HorizontalScrollView(this);
        scroll.setHorizontalScrollBarEnabled(false);
        scroll.setOverScrollMode(View.OVER_SCROLL_NEVER);
        PersonalizationUi.noClip(scroll);
        LinearLayout strip = new LinearLayout(this);
        strip.setOrientation(LinearLayout.HORIZONTAL);
        PersonalizationUi.noClip(strip);
        scroll.addView(strip, new ViewGroup.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        FrameLayout.LayoutParams sp = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP | Gravity.START);
        sp.topMargin = Ui.px(this, 386);                         // 193dp
        sp.setMarginStart(Ui.px(this, 120));                     // 60dp
        sp.setMarginEnd(Ui.px(this, 120));
        root.addView(scroll, sp);

        for (int i = 0; i < session.count(); i++) {
            Item it = new Item(this, i, session.fileAt(i));
            items.add(it);
            strip.addView(it.view);
        }
        showChecks();

        preview = new ImageView(this);
        preview.setVisibility(View.GONE);
        root.addView(preview, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        scroll.getViewTreeObserver().addOnScrollChangedListener(this::loadVisible);
        scroll.getViewTreeObserver().addOnGlobalLayoutListener(this::loadVisible);
        items.get(0).view.requestFocus();                        // VAVA focuses the first picture
        Log.i(PersonalizationSettings.TAG, "screensaver screen opened, " + (session.count() - 1) + " file(s), value="
                + session.openRaw() + ", checked=" + session.checked() + " (no writes on open, as VAVA)");
        if (b == null && viaHook(getIntent())) hook(getIntent());
    }

    private void showChecks() {
        for (Item it : items) it.check.setVisibility(it.position == session.checked() ? View.VISIBLE : View.INVISIBLE);
    }

    private void choose(int position) {
        if (closing) return;
        session.choose(position);
        showChecks();
    }

    // -----------------------------------------------------------------------------------------------------------
    // Pictures: decoded one at a time off the main thread, only for the part of the row near the screen
    // -----------------------------------------------------------------------------------------------------------

    private File fileOf(int position) {
        String name = session.fileAt(position);
        return name == null ? null : new File(PersonalizationSettings.SCREEN_SAVER_DIR, name);
    }

    private static Bitmap decode(File f, int reqW, int reqH) {
        BitmapFactory.Options o = new BitmapFactory.Options();
        o.inJustDecodeBounds = true;
        BitmapFactory.decodeFile(f.getPath(), o);
        if (o.outWidth <= 0 || o.outHeight <= 0) return null;
        int sample = 1;
        while (o.outWidth / (sample * 2) >= reqW && o.outHeight / (sample * 2) >= reqH) sample *= 2;
        BitmapFactory.Options d = new BitmapFactory.Options();
        d.inSampleSize = sample;
        return BitmapFactory.decodeFile(f.getPath(), d);
    }

    private void loadVisible() {
        int w = scroll.getWidth();
        int from = scroll.getScrollX() - w, to = scroll.getScrollX() + 2 * w;
        for (final Item it : items) {
            if (it.position == 0) continue;
            int left = it.view.getLeft(), right = it.view.getRight();
            boolean near = right >= from && left <= to && it.view.getWidth() > 0;
            if (near && !it.loaded && !it.loading) {
                it.loading = true;
                final File f = fileOf(it.position);
                final int rw = Ui.px(this, 440), rh = Ui.px(this, 280);
                pool.execute(() -> {
                    final Bitmap bmp = f == null ? null : decode(f, rw, rh);
                    main.post(() -> {
                        it.loading = false;
                        if (isDestroyed()) return;
                        if (bmp == null) return;
                        it.bitmap = bmp;
                        it.image.setBackground(new BitmapDrawable(getResources(), bmp));      // stretched, as VAVA's Glide target
                        it.loaded = true;
                    });
                });
            } else if (!near && it.loaded) {
                it.image.setBackground(null);                    // far from the screen: let the bitmap go
                it.bitmap = null;
                it.loaded = false;
            }
        }
    }

    /** The Menu key: the focused picture full screen. */
    private void showPreview() {
        final int pos = currentFocus;
        final int token = ++previewToken;
        if (pos == 0) {
            preview.setBackground(PersonalizationUi.stretched(PersonalizationUi.defaultImage(), 0));
            preview.setVisibility(View.VISIBLE);
            return;
        }
        final File f = fileOf(pos);
        final int rw = Ui.px(this, 1920), rh = Ui.px(this, 1080);
        pool.execute(() -> {
            final Bitmap bmp = f == null ? null : decode(f, rw, rh);
            main.post(() -> {
                if (isDestroyed() || token != previewToken || bmp == null) return;
                preview.setBackground(new BitmapDrawable(getResources(), bmp));
                preview.setVisibility(View.VISIBLE);
            });
        });
    }

    private void hidePreview() {
        previewToken++;                                          // a load still running is dropped
        preview.setVisibility(View.GONE);
        preview.setBackground(null);
    }

    // -----------------------------------------------------------------------------------------------------------
    // Test hook
    // -----------------------------------------------------------------------------------------------------------

    private static boolean viaHook(Intent i) {
        return i != null && i.getComponent() != null
                && "org.prism.projector.ScreensaverHook".equals(i.getComponent().getClassName());
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        if (viaHook(intent)) hook(intent);
    }

    private void hook(Intent i) {
        boolean force = i.getBooleanExtra("force", false);
        if (i.getBooleanExtra("undo", false)) {
            boolean ok = session.undo(force);
            showChecks();
            Log.i(PersonalizationSettings.TAG, "screensaver hook undo result=" + (ok ? "ok" : "failed"));
            return;
        }
        if (i.hasExtra("position")) {
            int p = i.getIntExtra("position", -1);
            int c = session.clamp(p);
            boolean ok = session.choose(c);
            showChecks();
            Log.i(PersonalizationSettings.TAG, "screensaver hook position=" + p + " (used " + c + ") result=" + (ok ? "ok" : "failed"));
        }
    }

    // -----------------------------------------------------------------------------------------------------------
    // Keys (ScreenSaverFragment.onKeyDown)
    // -----------------------------------------------------------------------------------------------------------

    @Override
    public boolean onKeyDown(int keyCode, KeyEvent event) {
        if (keyCode == KeyEvent.KEYCODE_MENU) {
            if (event.getRepeatCount() == 0) showPreview();
            return true;
        }
        if (swallowPending) {
            swallowPending = false;
            return true;
        }
        if (preview.getVisibility() == View.VISIBLE) {
            hidePreview();
            return true;                                         // any key only closes the preview, Back too
        }
        if ((keyCode == KeyEvent.KEYCODE_DPAD_CENTER || keyCode == KeyEvent.KEYCODE_ENTER) && event.getRepeatCount() > 0) {
            return true;
        }
        return super.onKeyDown(keyCode, event);
    }

    @Override
    public void onBackPressed() {
        if (closing) return;
        closing = true;
        super.onBackPressed();
    }

    @Override
    protected void onResume() {
        super.onResume();
        session.refresh();
        showChecks();
    }

    @Override
    protected void onDestroy() {
        pool.shutdownNow();
        super.onDestroy();
    }
}
