package com.haval.launcher;

import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.Shader;
import android.graphics.drawable.Drawable;

/** Layered colour bands behind the translucent surfaces. Rebuild only on resize. */
final class Wallpaper extends Drawable {
    private final ThemeStore.Palette palette;
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path ribbon = new Path();
    private Shader sky, sweep;

    Wallpaper(ThemeStore.Palette palette) {
        this.palette = palette;
    }

    @Override protected void onBoundsChange(Rect bounds) {
        float w = bounds.width(), h = bounds.height();
        if (w == 0 || h == 0) return;
        int[] colors = palette.light ? new int[]{0xffbbdafa, 0xffe6e5ff, 0xffa4d5fb}
                : new int[]{Ui.mix(palette.bg, palette.accent, .20f), palette.bg,
                        Ui.mix(palette.bg, palette.accent, .36f)};
        sky = new LinearGradient(0, 0, w, h, colors, null, Shader.TileMode.CLAMP);
        sweep = new LinearGradient(w, 0, w * .18f, h,
                palette.light ? new int[]{0xffb7bcfa, 0xff93c9ff, 0xffd5efff}
                        : new int[]{Ui.mix(palette.bg, palette.accent, .38f),
                                Ui.mix(palette.bg, palette.accent, .13f), palette.bg},
                null, Shader.TileMode.CLAMP);
        ribbon.reset();
        ribbon.moveTo(0, h * .62f);
        ribbon.cubicTo(.48f*w, h*1.14f, .52f*w, h*.02f, .83f*w, 0);
        ribbon.lineTo(w, 0);
        ribbon.lineTo(w, h*.18f);
        ribbon.cubicTo(w*.61f, h*.23f, w*.78f, h*1.32f, 0, h*.96f);
        ribbon.close();
    }

    @Override public void draw(Canvas canvas) {
        paint.setShader(sky);
        canvas.drawRect(getBounds(), paint);
        paint.setShader(sweep);
        canvas.drawPath(ribbon, paint);
    }

    @Override public void setAlpha(int alpha) { paint.setAlpha(alpha); invalidateSelf(); }
    @Override public void setColorFilter(ColorFilter filter) { paint.setColorFilter(filter); invalidateSelf(); }
    @Override public int getOpacity() { return PixelFormat.TRANSLUCENT; }
}
