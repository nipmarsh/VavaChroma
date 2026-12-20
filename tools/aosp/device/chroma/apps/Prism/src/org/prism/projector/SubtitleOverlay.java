package org.prism.projector;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Rect;
import android.graphics.RectF;
import android.view.Gravity;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.TextView;

/**
 * Subtitles over the video surface: a text view (external files and built-in text tracks) centred near the bottom,
 * and an image view for bitmap cues (VobSub, PGS) placed by their box inside the video picture. Appearance (size,
 * colour, position) is set by the Video menu (Task 7); the defaults are M (48 px), white, position 0 (60 px above the
 * bottom).
 */
final class SubtitleOverlay extends FrameLayout {
    static final int BOTTOM_MARGIN = 60, POSITION_STEP = 20;

    private final TextView text;
    private final ImageView image;
    private final Rect video = new Rect();
    private RectF box;
    private int sizePx = 48, colour = 0xFFFFFFFF, position;

    SubtitleOverlay(Context c) {
        super(c);
        setFocusable(false);
        text = new TextView(c);
        text.setGravity(Gravity.CENTER);
        text.setMaxLines(4);
        text.setShadowLayer(Ui.fx(c, 6), 0, Ui.fx(c, 2), 0xE6000000);
        image = new ImageView(c);
        image.setScaleType(ImageView.ScaleType.FIT_XY);
        addView(image, new LayoutParams(0, 0));
        addView(text, new LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL));
        image.setVisibility(GONE);
        text.setVisibility(GONE);
        applyStyle();
    }

    /** Size in 1080p px (36 / 48 / 60), ARGB colour, position 0..10 (steps of 20 px above the bottom margin). */
    void setStyle(int size, int argb, int pos) {
        sizePx = size;
        colour = argb;
        position = Math.max(0, Math.min(10, pos));
        applyStyle();
    }

    private void applyStyle() {
        Context c = getContext();
        Ui.text(text, sizePx, 500);
        text.setTextColor(colour);
        LayoutParams lp = (LayoutParams) text.getLayoutParams();
        int side = Ui.px(c, 160);
        lp.setMargins(side, 0, side, Ui.px(c, BOTTOM_MARGIN + POSITION_STEP * position));
        text.setLayoutParams(lp);
    }

    /** Raises the cues by {@code px} 1080p px (0 = their own place): they stay readable above the control bar. */
    void setLift(int px) {
        float y = -Ui.px(getContext(), px);
        text.setTranslationY(y);
        image.setTranslationY(y);
    }

    /** The video picture's place on screen (for image cues). */
    void setVideoRect(int left, int top, int right, int bottom) {
        video.set(left, top, right, bottom);
        placeImage();
    }

    void setText(CharSequence s) {
        boolean show = s != null && s.length() > 0;
        if (show) text.setText(s);
        text.setVisibility(show ? VISIBLE : GONE);
    }

    /** A bitmap cue and its box as fractions of the video picture; null clears it. */
    void setImage(Bitmap b, RectF where) {
        if (b == null || where == null) {
            image.setImageDrawable(null);
            image.setVisibility(GONE);
            box = null;
            return;
        }
        image.setImageBitmap(b);
        box = new RectF(where);
        image.setVisibility(VISIBLE);
        placeImage();
    }

    private void placeImage() {
        if (box == null) return;
        Rect v = video.isEmpty() ? new Rect(0, 0, getWidth(), getHeight()) : video;
        LayoutParams lp = (LayoutParams) image.getLayoutParams();
        lp.gravity = Gravity.TOP | Gravity.START;
        lp.leftMargin = v.left + Math.round(box.left * v.width());
        lp.topMargin = v.top + Math.round(box.top * v.height());
        lp.width = Math.max(1, Math.round(box.width() * v.width()));
        lp.height = Math.max(1, Math.round(box.height() * v.height()));
        image.setLayoutParams(lp);
    }

    void clear() {
        setText(null);
        setImage(null, null);
    }

    @Override protected void onLayout(boolean changed, int l, int t, int r, int b) {
        super.onLayout(changed, l, t, r, b);
        if (changed && video.isEmpty() && box != null) post(this::placeImage);
    }
}
