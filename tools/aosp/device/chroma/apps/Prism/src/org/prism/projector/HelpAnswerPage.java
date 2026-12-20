package org.prism.projector;

import android.content.Context;
import android.view.Gravity;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

/**
 * A Help answer with its animation, shown inside AboutHelpActivity (no new activity, no manifest change). Same page
 * as AboutDisclaimerActivity shows for an answer (#0A0A0D page, 36 px title at 160/120, 28 px text with 14 px extra line
 * spacing, 160 px side margins), with the clip's glass card between the title and the text. The scroll view has the
 * focus, so Up/Down scroll a long answer; Back closes the page (AboutHelpActivity). The texts are the translated
 * strings, unchanged; the clip holds no text.
 */
final class HelpAnswerPage extends FrameLayout {
    private final HelpClipView clip;
    private final ScrollView scroll;

    HelpAnswerPage(Context c, int title, int text, int clipRes) {
        super(c);
        setBackgroundColor(AboutUi.SCREEN);
        setClickable(true);                                     // nothing under the page reacts
        LinearLayout page = new LinearLayout(c);
        page.setOrientation(LinearLayout.VERTICAL);
        addView(page, new LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        TextView t = new TextView(c);
        t.setText(title);
        t.setTextColor(0xFFFFFFFF);
        Ui.text(t, 36);
        LinearLayout.LayoutParams tp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        tp.setMarginStart(Ui.px(c, 160));
        tp.topMargin = Ui.px(c, 120);
        page.addView(t, tp);

        scroll = new ScrollView(c);
        scroll.setVerticalScrollBarEnabled(false);
        scroll.setFocusable(true);
        LinearLayout col = new LinearLayout(c);
        col.setOrientation(LinearLayout.VERTICAL);
        scroll.addView(col, new ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        clip = new HelpClipView(c, clipRes);                    // 984 = the 960 px clip + 2 x 12 px padding: shown 1:1, text stays sharp
        LinearLayout.LayoutParams cp = new LinearLayout.LayoutParams(Ui.px(c, 984), ViewGroup.LayoutParams.WRAP_CONTENT);
        cp.gravity = Gravity.START;
        col.addView(clip, cp);

        TextView body = new TextView(c);
        body.setText(text);
        body.setTextColor(0xFFFFFFFF);
        Ui.text(body, 28);
        body.setGravity(Gravity.START);
        body.setLineSpacing(Ui.px(c, 14), 1f);
        LinearLayout.LayoutParams bp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        bp.topMargin = Ui.px(c, 40);
        col.addView(body, bp);

        LinearLayout.LayoutParams sp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f);
        sp.setMarginStart(Ui.px(c, 160));
        sp.setMarginEnd(Ui.px(c, 160));
        sp.topMargin = Ui.px(c, 48);
        sp.bottomMargin = Ui.px(c, 60);
        page.addView(scroll, sp);
    }

    /** Puts the focus on the text (Up/Down scroll it); call once the page is attached. */
    void focus() { scroll.requestFocus(); }

    void play() { clip.play(); }

    void pause() { clip.pause(); }

    void release() { clip.release(); }
}
