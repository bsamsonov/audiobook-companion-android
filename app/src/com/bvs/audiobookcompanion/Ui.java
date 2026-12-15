package com.bvs.audiobookcompanion;

import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.InsetDrawable;
import android.graphics.drawable.RippleDrawable;
import android.text.SpannableString;
import android.text.Spanned;
import android.text.style.ImageSpan;
import android.view.HapticFeedbackConstants;
import android.view.View;
import android.widget.Button;

/** Looks shared by the feed and the word card; the colors are in res/values*. */
final class Ui {
    private Ui() {}

    static int dp(Context c, int n) { return (int) (n * c.getResources().getDisplayMetrics().density); }

    /** A thin rounded scroll thumb in the text colour, a third opaque, with no track. */
    static void scrollbar(View view, int textColor) {
        Context c = view.getContext();
        GradientDrawable thumb = new GradientDrawable();
        thumb.setColor((textColor & 0x00FFFFFF) | 0x55000000);
        thumb.setCornerRadius(dp(c, 2));
        view.setVerticalScrollbarThumbDrawable(new InsetDrawable(thumb, dp(c, 1), 0, dp(c, 2), 0));
        view.setVerticalScrollbarTrackDrawable(null);
        view.setScrollBarSize(dp(c, 6));
        view.setScrollBarStyle(View.SCROLLBARS_INSIDE_OVERLAY);
    }

    static GradientDrawable rounded(Context c, int color, int radiusDp) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(c.getColor(color));
        d.setCornerRadius(dp(c, radiusDp));
        return d;
    }

    static final int MAIN = 0, SECOND = 1, PLAIN = 2;
    /** Height in dp of the buttons pressed on the run. */
    static final int BIG = 64;

    static Button button(Context c, boolean main) {
        Button b = new Button(c);
        b.setAllCaps(false);
        b.setTextSize(15);
        b.setMaxLines(1);
        b.setMinWidth(0);
        b.setMinimumWidth(0);
        b.setStateListAnimator(null);
        style(b, main ? MAIN : PLAIN);
        return b;
    }

    static Button bigButton(Context c, boolean main) {
        Button b = button(c, main);
        b.setTextSize(20);
        style(b, main ? MAIN : SECOND);
        b.setPadding(0, 0, 0, 0);
        return b;
    }

    /** MAIN is filled, SECOND pale, PLAIN only text. */
    static void style(Button b, int style) {
        if (Integer.valueOf(style).equals(b.getTag())) return;
        b.setTag(style);
        Context c = b.getContext();
        boolean main = style == MAIN;
        int on = c.getColor(main ? R.color.on_accent : R.color.accent);
        int off = c.getColor(R.color.muted);
        b.setTextColor(new ColorStateList(new int[][]{{-android.R.attr.state_enabled}, {}},
                new int[]{main ? on : off, on}));
        GradientDrawable shape = rounded(c, R.color.accent, 22);
        shape.setColor(main ? new ColorStateList(new int[][]{{-android.R.attr.state_enabled}, {}},
                new int[]{off, c.getColor(R.color.accent)})
                : ColorStateList.valueOf(style == SECOND ? c.getColor(R.color.selected) : 0));
        b.setBackground(new RippleDrawable(ColorStateList.valueOf(c.getColor(R.color.selected)), shape,
                rounded(c, R.color.accent, 22)));
        b.setPadding(dp(c, 16), 0, dp(c, 16), 0);
    }

    /** The icon next to the text, not at the edge of a wide button; as high as the capitals, in the color of the text. */
    static CharSequence withIcon(Context c, int icon, String text) {
        SpannableString s = new SpannableString("i  " + text);
        Drawable d = c.getDrawable(icon).mutate();
        d.setTint(c.getColor(R.color.on_accent));
        d.setBounds(0, 0, dp(c, 24), dp(c, 24));
        s.setSpan(new ImageSpan(d, ImageSpan.ALIGN_CENTER), 0, 1, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        return s;
    }

    /** "Hit": the strongest of the short ones that need no permission. Silent if the phone's touch vibration is off. */
    static void buzz(View v) { v.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS); }
}
