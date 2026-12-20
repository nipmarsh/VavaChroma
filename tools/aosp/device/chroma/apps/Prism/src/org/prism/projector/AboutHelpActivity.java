package org.prism.projector;

import android.app.Activity;
import android.content.Intent;
import android.graphics.Typeface;
import android.os.Bundle;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

/**
 * About > Help, in Prism's dark glass look: a page with a left column (title "Help", tabs "Q&A" and "Project") and
 * the right side. Q&A lists Prism's own questions; OK opens the written answer. Project says where to get help: the
 * project page, never VAVA (VAVA does not support Prism). The tab with the focus is 34 px primary ink; while a
 * question has the focus its tab is blue. Focusing a tab switches the right side. Back closes.
 * An answer with an animation (res/raw/help_aN.mp4, tools/make-help-anims.swift) opens on this screen as a
 * {@link HelpAnswerPage}: the clip above the same answer text; Back closes the page and returns to its question. An
 * answer without a clip opens in AboutDisclaimerActivity, as before. Answer 11 (what the update check sends) is the
 * Software update screen's footer text itself ({@code about_help_a11} = {@code @string/ota_help}). Answer 12 is
 * Settings &gt; Toolbox (Developer options, Network debugging).
 */
public class AboutHelpActivity extends Activity {
    private Ui.ChildCover cover;        // this screen hidden while a child screen shows (one panel at a time)
    static final int[] QUESTIONS = {R.string.about_help_q1, R.string.about_help_q2, R.string.about_help_q3,
        R.string.about_help_q4, R.string.about_help_q5, R.string.about_help_q6, R.string.about_help_q7,
        R.string.about_help_q8, R.string.about_help_q9, R.string.about_help_q10, R.string.about_help_q11,
        R.string.about_help_q12};
    static final int[] ANSWERS = {R.string.about_help_a1, R.string.about_help_a2, R.string.about_help_a3,
        R.string.about_help_a4, R.string.about_help_a5, R.string.about_help_a6, R.string.about_help_a7,
        R.string.about_help_a8, R.string.about_help_a9, R.string.about_help_a10, R.string.about_help_a11,
        R.string.about_help_a12};

    private TextView tabQuestion, tabContact;
    private View list, contact;
    private LinearLayout questions;          // the question rows
    private ScrollView questionScroll;
    private TextView lastTab;                 // HelpFragment.lastFocusMenu: the tab that last lost the focus
    private FrameLayout frame;
    private LinearLayout page;                // the tabs and the questions, under an open answer
    private HelpAnswerPage answer;            // the open answer page with its clip, or null
    private View answerFrom;                  // the question it was opened from

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        frame = AboutUi.screen(this, AboutUi.HELP_LIST);
        cover = new Ui.ChildCover(this, findViewById(android.R.id.content));
        page = new LinearLayout(this);
        page.setOrientation(LinearLayout.HORIZONTAL);
        frame.addView(page, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        // left column: 3 of 10 parts, #121212
        LinearLayout left = new LinearLayout(this);
        left.setOrientation(LinearLayout.VERTICAL);
        left.setBackgroundColor(AboutUi.SCREEN);
        page.addView(left, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 3f));
        TextView title = new TextView(this);
        title.setText(R.string.about_help_title);
        title.setTextColor(Ui.INK_ON);
        Ui.text(title, 42);
        title.setGravity(Gravity.START);
        LinearLayout.LayoutParams tp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        tp.topMargin = Ui.px(this, 152);
        tp.setMarginStart(Ui.px(this, 120));
        tp.setMarginEnd(Ui.px(this, 120));
        left.addView(title, tp);
        tabQuestion = tab(R.string.about_help_qa);
        tabContact = tab(R.string.about_help_project);
        left.addView(tabQuestion, tabParams(216));
        left.addView(tabContact, tabParams(20));

        // right side: 7 of 10 parts
        list = questionList();
        page.addView(list, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 7f));
        contact = contactBox();
        contact.setVisibility(View.GONE);
        page.addView(contact, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 7f));

        tabQuestion.setFocusableInTouchMode(true);
        tabQuestion.requestFocus();
    }

    private LinearLayout.LayoutParams tabParams(int topMargin) {
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Ui.px(this, 110));
        p.topMargin = Ui.px(this, topMargin);
        p.setMarginStart(Ui.px(this, 80));
        p.setMarginEnd(Ui.px(this, 110));
        return p;
    }

    /** A left tab: 28 px secondary ink, 110 high, the glass focus look. */
    private TextView tab(int text) {
        TextView t = new TextView(this);
        t.setText(text);
        t.setTextColor(Ui.INK);
        Ui.text(t, 28);
        t.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
        t.setPaddingRelative(Ui.px(this, 40), 0, Ui.px(this, 40), 0);
        t.setFocusable(true);
        t.setBackground(AboutUi.focusBg(Ui.px(this, 24), 0));
        t.setOnFocusChangeListener((v, has) -> tabFocus((TextView) v, has));
        return t;
    }

    private void tabFocus(TextView t, boolean has) {
        if (has) {
            TextView other = t == tabQuestion ? tabContact : tabQuestion;     // no blue left on the other tab
            other.setTextColor(Ui.INK);
            other.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, Ui.px(this, 28));
            t.setTextColor(Ui.INK_ON);
            t.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, Ui.px(this, 34));
            boolean questions = t == tabQuestion;
            list.setVisibility(questions ? View.VISIBLE : View.GONE);
            contact.setVisibility(questions ? View.GONE : View.VISIBLE);
        } else {
            lastTab = t;
            t.setTextColor(Ui.INK);
            t.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, Ui.px(this, 28));
        }
    }

    private View questionList() {
        ScrollView scroll = new ScrollView(this);
        scroll.setVerticalScrollBarEnabled(false);
        scroll.setOverScrollMode(View.OVER_SCROLL_NEVER);
        scroll.setClipToPadding(false);
        scroll.setPadding(Ui.px(this, 80), 0, Ui.px(this, 80), Ui.px(this, 12));
        LinearLayout items = new LinearLayout(this);
        items.setOrientation(LinearLayout.VERTICAL);
        scroll.addView(items, new ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        questions = items;
        questionScroll = scroll;
        for (int i = 0; i < QUESTIONS.length; i++) {
            final int question = i;
            LinearLayout item = new LinearLayout(this);
            item.setGravity(Gravity.CENTER_VERTICAL);
            item.setFocusable(true);
            item.setBackground(AboutUi.focusBg(Ui.px(this, 8), 0));
            final TextView label = new TextView(this);
            label.setText(QUESTIONS[i]);
            label.setSingleLine(true);
            label.setTextColor(Ui.INK_ON);
            label.setAlpha(0.8f);
            Ui.text(label, 28);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.MATCH_PARENT);
            lp.setMarginStart(Ui.px(this, 30));
            item.addView(label, lp);
            item.setOnFocusChangeListener((v, has) -> itemFocus(v, label, has));
            item.setOnClickListener(v -> openAnswer(v, question));
            items.addView(item, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Ui.px(this, 140)));
        }
        return withTop(scroll, 110);               // marginTop 55dp
    }

    /** The answer: on this screen with its clip when there is one, else in AboutDisclaimerActivity as before. */
    private void openAnswer(View from, int question) {
        int clip = HelpClipView.clipFor(this, question);
        if (clip == 0) {
            startActivity(new Intent(this, AboutDisclaimerActivity.class)
                    .putExtra(AboutDisclaimerActivity.EXTRA_TITLE, QUESTIONS[question])
                    .putExtra(AboutDisclaimerActivity.EXTRA_TEXT, ANSWERS[question]));
            return;
        }
        closeAnswer();
        answerFrom = from;
        page.setDescendantFocusability(ViewGroup.FOCUS_BLOCK_DESCENDANTS);   // arrows stay in the answer
        answer = new HelpAnswerPage(this, QUESTIONS[question], ANSWERS[question], clip);
        frame.addView(answer, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        answer.focus();
        answer.play();
    }

    boolean closeAnswer() {                     // TileHelpActivity uses it too
        if (answer == null) return false;
        answer.release();
        frame.removeView(answer);
        answer = null;
        page.setDescendantFocusability(ViewGroup.FOCUS_AFTER_DESCENDANTS);
        if (answerFrom != null) answerFrom.requestFocus();
        answerFrom = null;
        return true;
    }

    @Override
    public void onBackPressed() {
        if (!closeAnswer()) super.onBackPressed();
    }

    /** Right from the Q&A tab: the first question, not the nearest row by position (UI walk S12). */
    @Override
    public boolean onKeyDown(int keyCode, KeyEvent e) {
        if (keyCode == KeyEvent.KEYCODE_DPAD_RIGHT && answer == null && getCurrentFocus() == tabQuestion
                && questions != null && questions.getChildCount() > 0) {
            questionScroll.scrollTo(0, 0);
            questions.getChildAt(0).requestFocus();
            return true;
        }
        // Left from a question: its own tab, Q&A (the nearest tab by position could be Project, leaving Q&A blue: N12)
        View f = getCurrentFocus();
        if (keyCode == KeyEvent.KEYCODE_DPAD_LEFT && answer == null && f != null && f.getParent() == questions) {
            tabQuestion.requestFocus();
            return true;
        }
        return super.onKeyDown(keyCode, e);
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (answer != null) answer.play();
    }

    @Override
    protected void onPause() {
        if (answer != null) answer.pause();       // never plays while not on screen
        super.onPause();
        if (cover != null) cover.paused();
    }

    @Override
    protected void onDestroy() {
        if (answer != null) answer.release();
        super.onDestroy();
    }

    private View withTop(View v, int top) {
        LinearLayout h = new LinearLayout(this);
        h.setOrientation(LinearLayout.VERTICAL);
        h.addView(v, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        h.setPadding(0, Ui.px(this, top), 0, 0);
        return h;
    }

    /** HelpAdapter's focus listener: focused 32 px, primary ink, full alpha; else 28 px at 0.8 alpha. */
    private void itemFocus(View item, TextView label, boolean has) {
        if (has) {
            item.setElevation(Ui.px(this, 10));
            label.setAlpha(1f);
            label.setTextColor(Ui.INK_ON);
            label.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, Ui.px(this, 32));
            if (lastTab != null) {                     // HelpFragment.updateLastFocusMenu: the tab we came from turns blue
                lastTab.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, Ui.px(this, 34));
                lastTab.setTextColor(AboutUi.TAB_ON);
            }
        } else {
            item.setElevation(0f);
            label.setAlpha(0.8f);
            label.setTextColor(Ui.INK_ON);
            label.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, Ui.px(this, 28));
        }
    }

    /** The project side: "Prism project" (bold) and where to ask for help (never VAVA), centred in the right side. */
    private View contactBox() {
        LinearLayout box = new LinearLayout(this);
        box.setGravity(Gravity.CENTER);
        box.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        TextView head = new TextView(this);
        head.setText(R.string.about_help_project_head);
        head.setTextColor(Ui.INK_ON);
        Ui.text(head, 32);
        head.setTypeface(Typeface.DEFAULT_BOLD);
        col.addView(head, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        TextView body = new TextView(this);
        body.setText(getString(R.string.about_help_project_text, getString(R.string.prism_project_url)));
        body.setTextColor(Ui.INK_ON);
        Ui.text(body, 32);
        // 900 px: the issues address stays on one line (600 px wrapped it as "VavaChroma/ issues": UI walk N12)
        LinearLayout.LayoutParams bp = new LinearLayout.LayoutParams(Ui.px(this, 900), ViewGroup.LayoutParams.WRAP_CONTENT);
        bp.topMargin = Ui.px(this, 44);
        col.addView(body, bp);
        box.addView(col, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        return box;
    }

    // One panel on screen at a time (Ui.ChildCover): hidden while a screen started from here is on top, shown again
    // with the same row focused when it is gone.
    @Override
    public void startActivityForResult(Intent intent, int requestCode, Bundle options) {
        if (cover != null) cover.opening();
        try {
            super.startActivityForResult(intent, requestCode, options);
        } catch (RuntimeException e) {
            if (cover != null) cover.cancel();
            throw e;
        }
    }

    @Override
    public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        if (cover != null) cover.windowFocus(hasFocus);
    }
}
