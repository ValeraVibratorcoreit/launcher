package com.haval.launcher;

import android.content.Context;
import android.graphics.drawable.GradientDrawable;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.TextView;

/** Small programmatic-UI helpers shared by the launcher's screens. */
final class Ui {

    private Ui() {
    }

    static int dp(Context context, float value) {
        return Math.round(value * context.getResources().getDisplayMetrics().density * scale(context));
    }

    /** Proportional UI scale derived from screen width, so sizes track any display. */
    static float scale(Context context) {
        android.util.DisplayMetrics m = context.getResources().getDisplayMetrics();
        float widthDp = m.widthPixels / m.density;
        float heightDp = m.heightPixels / m.density;
        float factor = widthDp / 640f;
        if (m.widthPixels > m.heightPixels) {
            // Landscape head unit: the home screen needs about 520 units of
            // height, so on a dense short screen (e.g. 1920×720 at 1.5–2×)
            // shrink to fit instead of overflowing.
            factor = Math.min(factor, heightDp / 520f);
        }
        return Math.max(0.6f, Math.min(1.35f, factor));
    }

    static boolean isPortrait(Context context) {
        android.util.DisplayMetrics m = context.getResources().getDisplayMetrics();
        return m.heightPixels > m.widthPixels * 1.15f;
    }

    static GradientDrawable round(int color, int radiusPx) {
        GradientDrawable drawable = new GradientDrawable();
        drawable.setColor(color);
        drawable.setCornerRadius(radiusPx);
        return drawable;
    }

    static GradientDrawable round(int color, int radiusPx, int strokePx, int strokeColor) {
        GradientDrawable drawable = round(color, radiusPx);
        drawable.setStroke(strokePx, strokeColor);
        return drawable;
    }

    static TextView text(Context context, int sizeSp, int color, boolean bold) {
        TextView view = new TextView(context);
        view.setTextColor(color);
        view.setTextSize(TypedValue.COMPLEX_UNIT_SP, Math.max(9f, sizeSp * scale(context)));
        if (bold) {
            view.setTypeface(view.getTypeface(), android.graphics.Typeface.BOLD);
        }
        return view;
    }

    static TextView label(Context context, int sizeSp, int color, boolean bold, String value) {
        TextView view = text(context, sizeSp, color, bold);
        view.setText(value);
        return view;
    }

    static LinearLayout column(Context context) {
        LinearLayout view = new LinearLayout(context);
        view.setOrientation(LinearLayout.VERTICAL);
        return view;
    }

    static LinearLayout row(Context context) {
        LinearLayout view = new LinearLayout(context);
        view.setOrientation(LinearLayout.HORIZONTAL);
        view.setGravity(Gravity.CENTER_VERTICAL);
        return view;
    }

    static LinearLayout.LayoutParams weight(float weight) {
        return new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, weight);
    }

    /** Share of a row's width, own height (for rows that wrap their content). */
    static LinearLayout.LayoutParams weightW(float weight) {
        return new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, weight);
    }

    static LinearLayout.LayoutParams weightV(float weight) {
        return new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, weight);
    }

    static LinearLayout.LayoutParams wrap() {
        return new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
    }

    static LinearLayout.LayoutParams matchW(int height) {
        return new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, height);
    }

    static View gap(Context context, int size) {
        View view = new View(context);
        view.setLayoutParams(new LinearLayout.LayoutParams(size, size));
        return view;
    }
}
