package com.haval.launcher;

import android.content.Context;
import android.view.View;
import android.widget.FrameLayout;

/**
 * Wraps a home card and scales its whole content when the card is resized on
 * {@link BoardLayout}. Fonts, icons, the vehicle drawing, gauges and buttons
 * must keep their proportions: a single scale factor is derived from the area
 * ratio to the card's design cell,
 *
 * <pre>scale = sqrt((w * h) / (refW * refH))</pre>
 *
 * <p>The inner card is measured at {@code w / scale × h / scale} and then drawn
 * with that uniform scale, so it fills the resized cell exactly and is never
 * clipped. Because the virtual size is the actual size divided by the scale,
 * a card that only grows in height still gets larger text (the virtual height
 * grows), while layout containers reflow. If a card is resized to the same
 * aspect ratio as its design cell this is a pure zoom; at the readability
 * floor (75% of both design dimensions) the scale is 0.75 and the virtual size
 * equals the design size exactly.</p>
 *
 * <p>Touch events stay correct: the child is a real View with a scale matrix,
 * so the framework maps pointer coordinates into its unscaled space. The
 * reference size is assigned by {@link BoardLayout} from
 * {@link LayoutStore#defaultCell(String, int)}; without it the first measured
 * size is used as a fallback.</p>
 */
final class CardScaler extends FrameLayout {

    private int referenceWidth;
    private int referenceHeight;
    private int virtualWidth;
    private int virtualHeight;

    private final int minWidth, minHeight;

    CardScaler(Context context, int minWidth, int minHeight) {
        super(context);
        this.minWidth = minWidth;
        this.minHeight = minHeight;
        setClipChildren(false);
    }

    /**
     * Reference (design) size in px. Called by the board before measuring, so
     * every card scales against the same defaults regardless of its saved
     * size. Does not requestLayout: the caller is already measuring.
     */
    void setReferenceSize(int widthPx, int heightPx) {
        if (widthPx <= 0 || heightPx <= 0) {
            return;
        }
        referenceWidth = widthPx;
        referenceHeight = heightPx;
    }

    @Override
    protected void onMeasure(int widthSpec, int heightSpec) {
        int width = Math.max(1, MeasureSpec.getSize(widthSpec));
        int height = Math.max(1, MeasureSpec.getSize(heightSpec));
        if (referenceWidth <= 0 || referenceHeight <= 0) {
            referenceWidth = width;
            referenceHeight = height;
        }
        float scale = (float) Math.sqrt(
                (width * (double) height) / (referenceWidth * (double) referenceHeight));
        if (!(scale > 0f) || Float.isNaN(scale)) {
            scale = 1f;
        }
        // A very short or narrow cell still needs room for the controls.
        // Cap the zoom without changing its aspect ratio or touch mapping.
        scale = Math.min(scale, Math.min(width / (float) minWidth, height / (float) minHeight));
        virtualWidth = Math.max(1, Math.round(width / scale));
        virtualHeight = Math.max(1, Math.round(height / scale));
        if (getChildCount() > 0) {
            View content = getChildAt(0);
            content.measure(
                    MeasureSpec.makeMeasureSpec(virtualWidth, MeasureSpec.EXACTLY),
                    MeasureSpec.makeMeasureSpec(virtualHeight, MeasureSpec.EXACTLY));
        }
        setMeasuredDimension(width, height);
    }

    @Override
    protected void onLayout(boolean changed, int left, int top, int right, int bottom) {
        if (getChildCount() == 0) {
            return;
        }
        View content = getChildAt(0);
        int designWidth = content.getMeasuredWidth();
        int designHeight = content.getMeasuredHeight();
        int availableWidth = right - left;
        int availableHeight = bottom - top;
        if (designWidth <= 0 || designHeight <= 0) {
            return;
        }
        float scale = Math.min(availableWidth / (float) designWidth,
                availableHeight / (float) designHeight);
        if (!(scale > 0f) || Float.isNaN(scale)) {
            scale = 1f;
        }
        content.layout(0, 0, designWidth, designHeight);
        content.setPivotX(0f);
        content.setPivotY(0f);
        content.setScaleX(scale);
        content.setScaleY(scale);
        // Rounding can leave a pixel or two; centre it instead of clipping.
        content.setTranslationX((availableWidth - designWidth * scale) / 2f);
        content.setTranslationY((availableHeight - designHeight * scale) / 2f);
    }
}
