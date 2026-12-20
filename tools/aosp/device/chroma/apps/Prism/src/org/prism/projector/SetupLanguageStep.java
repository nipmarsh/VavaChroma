package org.prism.projector;

import android.content.Context;
import android.graphics.drawable.GradientDrawable;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;


import org.prism.projector.core.SetupLanguages;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/** Setup step 1 (mockup 01-language): one tile per supported language, focus and a green dot on the current one. */
final class SetupLanguageStep implements SetupStep {
    /** Each language's own name (as VAVA's wizard shows it). */
    private static final String[][] NATIVE = {{"en-US", "English"}, {"zh-TW", "中文 (繁體)"}, {"zh-CN", "中文 (简体)"},
            {"de-DE", "Deutsch"}, {"fr-FR", "Français"}, {"it-IT", "Italiano"}, {"ar-EG", "العربية"},
            {"es-ES", "Español"}, {"ja-JP", "日本語"}, {"pt-PT", "Português"}};

    private final SetupActivity host;
    private final FrameLayout page;
    private final List<String> tiles;
    private final List<View> views = new ArrayList<>();
    private final int current;

    SetupLanguageStep(SetupActivity host) {
        this.host = host;
        Context c = host;
        tiles = SetupLanguages.tiles(Locales.assetTags(c));
        current = SetupLanguages.currentIndex(tiles, Locale.getDefault().toLanguageTag());
        page = new FrameLayout(c);
        Ui.noClip(page);
        SetupUi.place(c, page, SetupUi.title(c, c.getText(R.string.setup_language_title)), 96, 176, -1, -1);
        Locale ui = Locale.getDefault();
        for (int i = 0; i < tiles.size(); i++) {
            final int idx = i;
            int col = i % SetupLanguages.COLUMNS, row = i / SetupLanguages.COLUMNS;
            FrameLayout t = HomeUi.tile(c, 300, 170);
            t.setClickable(true);
            t.setOnClickListener(v -> choose(idx));
            LinearLayout text = new LinearLayout(c);
            text.setOrientation(LinearLayout.VERTICAL);
            text.setGravity(Gravity.BOTTOM);
            int pad = Ui.px(c, 28);
            text.setPadding(pad, pad, pad, pad);
            TextView nm = HomeUi.label(c, nativeName(tiles.get(i)), 34, 600, Ui.INK_ON);
            nm.setTextDirection(View.TEXT_DIRECTION_LTR);
            nm.setTextAlignment(View.TEXT_ALIGNMENT_GRAVITY);
            nm.setGravity(Gravity.LEFT);           // Arabic sits at the left edge like the other names
            nm.setIncludeFontPadding(false);
            text.addView(nm, new LinearLayout.LayoutParams(-1, -2));
            TextView sub = HomeUi.label(c, displayName(tiles.get(i), ui), 22, 400, Ui.INK_DIM);
            sub.setTextAlignment(View.TEXT_ALIGNMENT_VIEW_START);
            sub.setIncludeFontPadding(false);
            LinearLayout.LayoutParams sp = new LinearLayout.LayoutParams(-2, -2);
            sp.topMargin = Ui.px(c, 6);
            text.addView(sub, sp);
            t.addView(text, new FrameLayout.LayoutParams(-1, -1));
            if (i == current) t.addView(dot(c), dotParams(c));
            SetupUi.place(c, page, t, 96 + col * (300 + 28), 320 + row * (170 + 32), 300, 170);
            views.add(t);
        }
    }

    private static View dot(Context c) {
        View d = new View(c);
        GradientDrawable g = new GradientDrawable();
        g.setShape(GradientDrawable.OVAL);
        g.setColor(Ui.GREEN);
        d.setBackground(g);
        return d;
    }

    private static FrameLayout.LayoutParams dotParams(Context c) {
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(Ui.px(c, 14), Ui.px(c, 14), Gravity.TOP | Gravity.END);
        lp.topMargin = Ui.px(c, 26);
        lp.rightMargin = Ui.px(c, 24);
        return lp;
    }

    static String nativeName(String tag) {
        for (String[] n : NATIVE) if (n[0].equals(tag)) return n[1];
        return Locale.forLanguageTag(tag).getDisplayLanguage(Locale.forLanguageTag(tag));
    }

    /** The language's name in the language now in use (Chinese by script, as the mockup). */
    static String displayName(String tag, Locale ui) {
        Locale l = Locale.forLanguageTag(tag);
        if ("zh".equals(l.getLanguage())) {
            // ICU's dialect name: "Traditional Chinese" / "Simplified Chinese" (Java's own says "Traditional Han")
            android.icu.util.ULocale u = android.icu.util.ULocale.forLanguageTag("zh-" + ("zh-TW".equals(tag) ? "Hant" : "Hans"));
            return u.getDisplayName(android.icu.util.ULocale.forLocale(ui));
        }
        return l.getDisplayLanguage(ui);
    }

    private void choose(int index) {
        host.languageChosen(tiles.get(index), !SetupLanguages.changesLanguage(index, current));
    }

    @Override
    public View view() {
        return page;
    }

    @Override
    public void shown() {
        // Back on this step after a pause (a screen over it): the focused tile stays; a new showing starts on the current language
        View f = page.findFocus();
        if (f != null && f.isShown()) return;
        if (!views.isEmpty()) views.get(current).requestFocus();
    }

    @Override
    public void hidden() {
    }

    @Override
    public boolean key(KeyEvent e) {
        int k = e.getKeyCode();
        char dir = k == KeyEvent.KEYCODE_DPAD_LEFT ? 'L' : k == KeyEvent.KEYCODE_DPAD_RIGHT ? 'R'
                : k == KeyEvent.KEYCODE_DPAD_UP ? 'U' : k == KeyEvent.KEYCODE_DPAD_DOWN ? 'D' : 0;
        if (dir == 0) return false;
        if (e.getAction() == KeyEvent.ACTION_DOWN) {
            int at = views.indexOf(page.findFocus());
            if (at < 0) {
                shown();
                return true;
            }
            int n = SetupLanguages.move(at, views.size(), SetupLanguages.COLUMNS, dir);
            if (n >= 0) views.get(n).requestFocus();
        }
        return true;
    }
}
