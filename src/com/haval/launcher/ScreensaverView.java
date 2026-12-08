package com.haval.launcher;

import android.content.Context;
import android.graphics.Color;
import android.graphics.Typeface;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/**
 * Full-screen parking screen: large clock, date, current weather and the
 * outside temperature reported by the car. Any touch dismisses it.
 *
 * <p>All sizes are derived from the shortest display side, so the same layout
 * works on a 1920×720 head unit and on a 1080×2400 phone in portrait; rotation
 * recreates the activity, which rebuilds this view from the saved state.
 *
 * <p>Night dimming is an overlay, not a theme change: when the car's
 * {@code backlight.daynight.state} is known it decides, otherwise the local
 * clock does (see {@link ThemeStore#isNight}). A light palette gets a stronger
 * dim so an explicitly selected "Арктика" does not glow in the dark.
 */
final class ScreensaverView extends FrameLayout {

    interface DismissListener {
        void onDismissedByTouch();
    }

    private final ThemeStore.Palette palette;
    private final DismissListener dismissListener;
    private final float unit;
    private final TextView clockView;
    private final TextView dateView;
    private final TextView weatherGlyphView;
    private final TextView weatherTempView;
    private final TextView weatherDescView;
    private final TextView weatherPlaceView;
    private final TextView outsideView;
    private final View nightDim;

    ScreensaverView(Context context, ThemeStore.Palette palette, boolean night,
                    DismissListener listener) {
        super(context);
        this.palette = palette;
        this.dismissListener = listener;
        android.util.DisplayMetrics metrics = getResources().getDisplayMetrics();
        this.unit = Math.min(metrics.widthPixels, metrics.heightPixels);
        boolean landscape = metrics.widthPixels > metrics.heightPixels;

        setBackgroundColor(palette.bg);
        setClickable(true);
        setFocusable(true);
        setContentDescription("Заставка стоянки. Коснитесь экрана, чтобы выйти");

        LinearLayout content = Ui.column(context);
        content.setGravity(Gravity.CENTER_HORIZONTAL);
        int pad = px(0.045f);
        content.setPadding(pad, pad, pad, pad);

        clockView = text(unit * (landscape ? 0.27f : 0.26f), palette.ink, true);
        clockView.setIncludeFontPadding(false);
        clockView.setSingleLine(true);
        content.addView(clockView, Ui.wrap());

        dateView = text(unit * 0.045f, palette.muted, false);
        dateView.setSingleLine(true);
        LinearLayout.LayoutParams dateParams = Ui.wrap();
        dateParams.topMargin = px(0.006f);
        content.addView(dateView, dateParams);

        content.addView(gap(px(0.045f)));

        LinearLayout weatherRow = Ui.row(context);
        weatherRow.setGravity(Gravity.CENTER_VERTICAL);
        weatherGlyphView = text(unit * 0.14f, palette.accent, false);
        weatherGlyphView.setText("—");
        weatherRow.addView(weatherGlyphView, Ui.wrap());
        weatherRow.addView(gapH(px(0.03f)));

        weatherTempView = text(unit * 0.11f, palette.ink, true);
        weatherTempView.setText("—");
        weatherTempView.setIncludeFontPadding(false);
        weatherTempView.setSingleLine(true);
        weatherRow.addView(weatherTempView, Ui.wrap());
        weatherRow.addView(gapH(px(0.035f)));

        LinearLayout weatherInfo = Ui.column(context);
        weatherDescView = text(unit * 0.042f, palette.ink, false);
        weatherDescView.setMaxLines(2);
        weatherDescView.setEllipsize(TextUtils.TruncateAt.END);
        weatherDescView.setText("Погода");
        weatherInfo.addView(weatherDescView, Ui.wrap());
        weatherPlaceView = text(unit * 0.034f, palette.muted, false);
        weatherPlaceView.setSingleLine(true);
        weatherPlaceView.setEllipsize(TextUtils.TruncateAt.END);
        weatherInfo.addView(weatherPlaceView, Ui.wrap());
        weatherRow.addView(weatherInfo, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        content.addView(weatherRow, Ui.matchW(ViewGroup.LayoutParams.WRAP_CONTENT));

        content.addView(gap(px(0.035f)));

        outsideView = text(unit * 0.05f, palette.ink, true);
        outsideView.setGravity(Gravity.CENTER);
        outsideView.setText("За бортом —");
        int pillH = px(0.028f);
        int pillV = px(0.013f);
        outsideView.setPadding(pillH, pillV, pillH, pillV);
        outsideView.setBackground(Ui.round(palette.soft, px(999f), px(0.0018f), palette.line));
        content.addView(outsideView, Ui.wrap());

        content.addView(gap(px(0.04f)));

        TextView hint = text(unit * 0.032f, palette.muted, false);
        hint.setGravity(Gravity.CENTER);
        hint.setText("Стоянка · коснитесь экрана, чтобы выйти");
        content.addView(hint, Ui.wrap());

        addView(content, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.CENTER));

        nightDim = new View(context);
        nightDim.setBackgroundColor(Color.BLACK);
        nightDim.setClickable(false);
        nightDim.setFocusable(false);
        addView(nightDim, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        setNight(night);
    }

    /** Re-applied when the car's day/night state changes while the screen is up. */
    void setNight(boolean night) {
        float alpha = 0f;
        if (night) {
            alpha = palette.light ? 0.55f : 0.35f;
        }
        nightDim.setAlpha(alpha);
    }

    void refreshClock() {
        Date now = new Date();
        clockView.setText(new SimpleDateFormat("HH:mm", Locale.getDefault()).format(now));
        String pattern = Ui.isPortrait(getContext()) ? "EE, d MMMM" : "EEEE, d MMMM";
        dateView.setText(new SimpleDateFormat(pattern, new Locale("ru")).format(now));
    }

    void setCarState(CarState state) {
        float outside = state == null ? Float.NaN : state.outsideTempC;
        outsideView.setText("За бортом " + temp(outside));
    }

    void setWeather(WeatherService.WeatherData data) {
        if (data == null) {
            return;
        }
        weatherTempView.setText(temp(data.temp));
        weatherGlyphView.setText(WeatherService.glyph(data.code));
        String description = WeatherService.describe(data.code);
        if (!Float.isNaN(data.apparent)) {
            description += " · ощущается " + temp(data.apparent);
        }
        weatherDescView.setText(description);
        String place = data.place == null ? "" : data.place;
        if (!Float.isNaN(data.wind)) {
            place = (place.isEmpty() ? "" : place + " · ") + "ветер " + Math.round(data.wind) + " км/ч";
        }
        weatherPlaceView.setText(place);
    }

    @Override
    public boolean onTouchEvent(MotionEvent event) {
        if (event.getActionMasked() == MotionEvent.ACTION_DOWN && dismissListener != null) {
            dismissListener.onDismissedByTouch();
        }
        return true;
    }

    private TextView text(float sizePx, int color, boolean bold) {
        TextView view = new TextView(getContext());
        view.setTextColor(color);
        view.setTextSize(TypedValue.COMPLEX_UNIT_PX, Math.max(1f, sizePx));
        if (bold) {
            view.setTypeface(Typeface.DEFAULT_BOLD);
        }
        return view;
    }

    private int px(float fractionOfShortestSide) {
        return Math.max(1, Math.round(unit * fractionOfShortestSide));
    }

    private View gap(int height) {
        return Ui.gap(getContext(), height);
    }

    private View gapH(int width) {
        View view = new View(getContext());
        view.setLayoutParams(new LinearLayout.LayoutParams(width, 1));
        return view;
    }

    private static String temp(float value) {
        return Float.isNaN(value) ? "—" : Math.round(value) + "°";
    }
}
