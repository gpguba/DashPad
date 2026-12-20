package com.gerf.dashpad;

import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;

/** Small helpers for building the UI in code. */
final class Ui {
    static final int BG = 0xFF0B0D12;
    static final int CARD = 0xFF151922;
    static final int CARD2 = 0xFF1D2230;
    static final int LINE = 0xFF2A3142;
    static final int TEXT = 0xFFF2F4F8;
    static final int DIM = 0xFF8E97A9;
    static final int ACCENT = 0xFF7AA2FF;
    static final int ACCENT_BG = 0xFF22304F;
    static final int GOOD = 0xFF5BD69B;
    static final int BAD = 0xFFFF8A80;
    static final int WARN = 0xFFFFC46B;

    private Ui() {}

    static int dp(Context c, float v) {
        return Math.round(v * c.getResources().getDisplayMetrics().density);
    }

    static GradientDrawable round(int color, float radiusPx) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(color);
        g.setCornerRadius(radiusPx);
        return g;
    }

    static GradientDrawable round(int color, float radiusPx, int strokeColor, int strokePx) {
        GradientDrawable g = round(color, radiusPx);
        g.setStroke(strokePx, strokeColor);
        return g;
    }

    static Drawable ripple(Drawable content) {
        return new RippleDrawable(ColorStateList.valueOf(0x33FFFFFF), content, null);
    }

    static TextView text(Context c, CharSequence s, float sp, int color, boolean bold) {
        TextView t = new TextView(c);
        t.setText(s);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        t.setTextColor(color);
        if (bold) t.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        return t;
    }

    /** Flat rounded button. */
    static Button button(Context c, String label, int bg, View.OnClickListener l) {
        Button b = new Button(c);
        b.setText(label);
        b.setAllCaps(false);
        b.setTextColor(TEXT);
        b.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
        b.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        b.setStateListAnimator(null);
        b.setMinHeight(0);
        b.setMinimumHeight(0);
        b.setMinWidth(0);
        b.setMinimumWidth(0);
        int ph = dp(c, 10), pv = dp(c, 10);
        b.setPadding(ph, pv, ph, pv);
        b.setBackground(ripple(round(bg, dp(c, 12))));
        b.setOnClickListener(l);
        return b;
    }

    static LinearLayout card(Context c, String title) {
        LinearLayout l = col(c);
        int p = dp(c, 14);
        l.setPadding(p, p, p, p);
        l.setBackground(round(CARD, dp(c, 16)));
        if (title != null) {
            TextView t = text(c, title, 13, DIM, true);
            t.setLetterSpacing(0.06f);
            t.setPadding(0, 0, 0, dp(c, 8));
            l.addView(t);
        }
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = dp(c, 12);
        l.setLayoutParams(lp);
        return l;
    }

    /** A row of equal-width buttons. */
    static LinearLayout buttonRow(Context c, View... buttons) {
        LinearLayout r = row(c);
        for (int i = 0; i < buttons.length; i++) {
            LinearLayout.LayoutParams p = lp(0, dp(c, 48), 1);
            if (i > 0) p.leftMargin = dp(c, 8);
            r.addView(buttons[i], p);
        }
        LinearLayout.LayoutParams rp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        rp.topMargin = dp(c, 8);
        r.setLayoutParams(rp);
        return r;
    }

    static LinearLayout.LayoutParams lp(int w, int h, float weight) {
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(w, h);
        p.weight = weight;
        return p;
    }

    static View gap(Context c, int wDp, int hDp) {
        View v = new View(c);
        v.setLayoutParams(new LinearLayout.LayoutParams(dp(c, wDp), dp(c, hDp)));
        return v;
    }

    static LinearLayout row(Context c) {
        LinearLayout l = new LinearLayout(c);
        l.setOrientation(LinearLayout.HORIZONTAL);
        l.setGravity(Gravity.CENTER_VERTICAL);
        return l;
    }

    static LinearLayout col(Context c) {
        LinearLayout l = new LinearLayout(c);
        l.setOrientation(LinearLayout.VERTICAL);
        return l;
    }

    static void detach(View v) {
        if (v != null && v.getParent() instanceof ViewGroup) ((ViewGroup) v.getParent()).removeView(v);
    }

    static float clamp(float v, float lo, float hi) {
        return Math.max(lo, Math.min(hi, v));
    }
}
