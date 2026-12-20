package org.prism.projector;

import android.app.Activity;
import android.os.Bundle;
import android.view.Gravity;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

/**
 * About > Disclaimer (VAVA's DisclaimerFragment): a #121212 page titled "Terms and Conditions" with VAVA's terms text
 * under it, white 14sp with 7dp extra line spacing, 80dp from the left and right. The text sits in a ScrollView down to
 * 40dp above the bottom (its edges fade), which has the focus, so Up/Down scroll it. Back closes. (VAVA's text view
 * is also fixed at 320dp, which cuts the text off after the first screenful; here it is as tall as its text so all of
 * it can be reached.)
 */
public class AboutDisclaimerActivity extends Activity {
    /** Optional string resources for the title and the text; without them the page shows Prism's disclaimer. */
    static final String EXTRA_TITLE = "title", EXTRA_TEXT = "text";

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        FrameLayout root = AboutUi.screen(this, AboutUi.SCREEN);
        LinearLayout page = new LinearLayout(this);
        page.setOrientation(LinearLayout.VERTICAL);
        root.addView(page, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        TextView title = new TextView(this);
        title.setText(getIntent().getIntExtra(EXTRA_TITLE, R.string.about_disclaimer_title));
        title.setTextColor(0xFFFFFFFF);
        Ui.text(title, 36);
        LinearLayout.LayoutParams tp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        tp.setMarginStart(Ui.px(this, 160));
        tp.topMargin = Ui.px(this, 120);
        page.addView(title, tp);

        ScrollView scroll = new ScrollView(this);
        TextView text = new TextView(this);
        text.setText(getIntent().getIntExtra(EXTRA_TEXT, R.string.about_disclaimer_text));
        text.setTextColor(0xFFFFFFFF);
        Ui.text(text, 28);
        text.setGravity(Gravity.START);
        text.setLineSpacing(Ui.px(this, 14), 1f);
        scroll.addView(text, new ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        // Down to 80 px above the screen's edge, and the last line fades out instead of being cut in half while more
        // text follows (UI walk S18).
        scroll.setVerticalScrollBarEnabled(false);
        scroll.setVerticalFadingEdgeEnabled(true);
        scroll.setFadingEdgeLength(Ui.px(this, 120));
        LinearLayout.LayoutParams sp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, 0, 1f);
        sp.setMarginStart(Ui.px(this, 160));
        sp.setMarginEnd(Ui.px(this, 160));
        sp.topMargin = Ui.px(this, 68);
        sp.bottomMargin = Ui.px(this, 80);
        page.addView(scroll, sp);
        scroll.requestFocus();
    }
}
