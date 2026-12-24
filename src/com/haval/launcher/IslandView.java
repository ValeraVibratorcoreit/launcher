package com.haval.launcher;

import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.animation.ObjectAnimator;
import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.animation.DecelerateInterpolator;
import android.view.animation.OvershootInterpolator;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.ArrayDeque;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * "Dynamic island" notification capsule. Invisible while there is nothing to
 * say. {@link #show} queues a message; each pops in as a small black pill,
 * stretches out to reveal the text, stays {@link #HOLD_MS}, then shrinks away.
 * Tapping dismisses early.
 *
 * <p>Sticky (critical) messages leave a compact red marker with a count after
 * they hide; it stays until {@link #resolve} clears every sticky key, and a tap
 * on it replays them. {@link #setPlaceholder} shows a fixed sample for the
 * layout editor. Size is a factor of the base 66 dp height.
 */
public final class IslandView extends FrameLayout {

    public static final long HOLD_MS = 5000L;

    private static final long POP_MS = 220L;
    private static final long EXPAND_MS = 420L;
    private static final long FADE_MS = 160L;
    private static final long SHRINK_MS = 260L;

    private static final class Message {
        final String title;
        final String subtitle;
        final int color;
        final String stickyKey;

        Message(String title, String subtitle, int color, String stickyKey) {
            this.title = title;
            this.subtitle = subtitle;
            this.color = color;
            this.stickyKey = stickyKey;
        }
    }

    private final ArrayDeque<Message> queue = new ArrayDeque<Message>();
    private final Map<String, Message> sticky = new LinkedHashMap<String, Message>();
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final LinearLayout content;
    private final TextView badge;
    private final TextView title;
    private final TextView subtitle;
    private final TextView count;
    private final int pillHeight;
    private final int markerWidth;

    private boolean busy;
    private boolean hiding;
    private boolean markerShown;
    private boolean placeholder;
    private ValueAnimator widthAnim;
    private ObjectAnimator pulse;

    private final Runnable autoHide = this::hideCurrent;
    private Runnable onIdle;

    public IslandView(Context context, float size) {
        super(context);
        pillHeight = Math.round(Ui.dp(context, 66) * size);
        markerWidth = Math.round(pillHeight * 4.5f);
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(Color.BLACK);
        bg.setCornerRadius(pillHeight / 2f);
        bg.setStroke(Ui.dp(context, 1), Color.parseColor("#2a2a2a"));
        setBackground(bg);
        setElevation(Ui.dp(context, 12));
        setClickable(true);
        setOnClickListener(v -> onTap());

        content = Ui.row(context);
        content.setGravity(Gravity.CENTER_VERTICAL);
        int pad = Math.round(pillHeight * 0.17f);
        content.setPadding(pad, 0, Math.round(pillHeight * 0.4f), 0);

        badge = sized(context, 24 * size, Color.WHITE, true);
        badge.setText("!");
        badge.setGravity(Gravity.CENTER);
        int b = Math.round(pillHeight * 0.67f);
        content.addView(badge, new LinearLayout.LayoutParams(b, b));

        count = sized(context, 22 * size, Color.WHITE, true);
        LinearLayout.LayoutParams cp = Ui.wrap();
        cp.leftMargin = Math.round(pillHeight * 0.15f);
        content.addView(count, cp);

        LinearLayout texts = Ui.column(context);
        title = sized(context, 22 * size, Color.WHITE, true);
        title.setSingleLine(true);
        title.setEllipsize(TextUtils.TruncateAt.END);
        subtitle = sized(context, 16 * size, Color.parseColor("#a9b2bd"), false);
        subtitle.setSingleLine(true);
        subtitle.setEllipsize(TextUtils.TruncateAt.END);
        texts.addView(title, Ui.wrap());
        texts.addView(subtitle, Ui.wrap());
        LinearLayout.LayoutParams tp = new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        tp.leftMargin = Math.round(pillHeight * 0.21f);
        content.addView(texts, tp);

        addView(content, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.MATCH_PARENT,
                Gravity.CENTER_VERTICAL | Gravity.START));
        setVisibility(GONE);
    }

    private static TextView sized(Context context, float sp, int color, boolean bold) {
        TextView view = Ui.text(context, 12, color, bold);
        view.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp * Ui.scale(context));
        return view;
    }

    /** Called when the last message has gone and no marker is left on screen. */
    public void setOnIdle(Runnable callback) {
        onIdle = callback;
    }

    public int pillHeight() {
        return pillHeight;
    }

    /** Queues a message; {@code stickyKey} != null keeps a marker until resolved. */
    public void show(String titleText, String subtitleText, int color, String stickyKey) {
        Message m = new Message(titleText, subtitleText, color, stickyKey);
        if (stickyKey != null && sticky.put(stickyKey, m) != null) {
            // Replaying the same active alert must not add another announcement.
            if (markerShown) updateMarkerText();
            return;
        }
        queue.add(m);
        if (!busy && !placeholder) {
            hideMarkerThen(this::next);
        }
    }

    /** A sticky condition cleared: drop its marker. */
    public void resolve(String key) {
        if (sticky.remove(key) == null) {
            return;
        }
        java.util.Iterator<Message> it = queue.iterator();
        while (it.hasNext()) {
            if (key.equals(it.next().stickyKey)) {
                it.remove();
            }
        }
        if (markerShown) {
            if (sticky.isEmpty()) {
                hideMarkerThen(null);
            } else {
                updateMarkerText();
            }
        }
    }

    boolean hasSticky() {
        return !sticky.isEmpty();
    }

    private void stopAnimations() {
        handler.removeCallbacksAndMessages(null);
        animate().setListener(null).cancel();
        content.animate().setListener(null).cancel();
        if (widthAnim != null) widthAnim.cancel();
        stopPulse();
        busy = false;
        hiding = false;
        markerShown = false;
    }

    public void clear() {
        queue.clear();
        stopAnimations();
        if (!placeholder) setVisibility(GONE);
    }

    void reset() {
        sticky.clear();
        placeholder = false;
        clear();
    }

    /** Editor mode: a fixed, fully expanded sample that stays on screen. */
    public void setPlaceholder(boolean on) {
        if (placeholder == on) {
            return;
        }
        placeholder = on;
        stopAnimations();
        if (on) {
            setContent("Островок уведомлений", "Перетащите · размер — в панели",
                    Color.parseColor("#5ab0ff"), false);
            setWidth(measureTarget());
            content.setAlpha(1f);
            setAlpha(1f);
            setScaleX(1f);
            setScaleY(1f);
            setVisibility(VISIBLE);
        } else {
            setVisibility(GONE);
            if (!queue.isEmpty()) {
                next();
            } else if (!sticky.isEmpty()) {
                showMarker();
            }
        }
    }

    @Override
    protected void onDetachedFromWindow() {
        reset();
        super.onDetachedFromWindow();
    }

    private void onTap() {
        if (placeholder) {
            return;
        }
        if (markerShown) {
            // Replay every active critical alert.
            for (Message m : sticky.values()) {
                queue.add(m);
            }
            hideMarkerThen(this::next);
            return;
        }
        hideCurrent();
    }

    private void setContent(String t, String sub, int color, boolean marker) {
        setContentDescription(null);
        title.setText(t);
        subtitle.setText(sub == null ? "" : sub);
        subtitle.setVisibility(TextUtils.isEmpty(sub) || marker ? GONE : VISIBLE);
        count.setVisibility(marker ? VISIBLE : GONE);
        GradientDrawable dot = new GradientDrawable();
        dot.setShape(GradientDrawable.OVAL);
        dot.setColor(color);
        badge.setBackground(dot);
        badge.setAlpha(1f);
    }

    private int measureTarget() {
        content.measure(MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED),
                MeasureSpec.makeMeasureSpec(pillHeight, MeasureSpec.EXACTLY));
        int max = Math.round(getResources().getDisplayMetrics().widthPixels * 0.7f);
        return Math.max(pillHeight * 3, Math.min(max, content.getMeasuredWidth()));
    }

    private void next() {
        if (placeholder) {
            return;
        }
        Message queued = queue.poll();
        final Message m = queued != null && queued.stickyKey != null
                ? sticky.get(queued.stickyKey) : queued;
        if (m == null) {
            busy = false;
            if (!sticky.isEmpty()) {
                showMarker();
            } else if (onIdle != null) {
                onIdle.run();
            }
            return;
        }
        busy = true;
        hiding = false;
        setContent(m.title, m.subtitle, m.color, false);
        final int target = measureTarget();
        popIn(() -> {
            animateWidth(pillHeight, target, EXPAND_MS, new OvershootInterpolator(0.9f), null);
            content.animate().alpha(1f).setStartDelay(EXPAND_MS / 3)
                    .setDuration(EXPAND_MS / 2).setListener(null);
            handler.postDelayed(autoHide, HOLD_MS);
        });
    }

    private void popIn(final Runnable then) {
        setWidth(pillHeight);
        content.setAlpha(0f);
        setVisibility(VISIBLE);
        setAlpha(0f);
        setScaleX(0.4f);
        setScaleY(0.4f);
        animate().alpha(1f).scaleX(1f).scaleY(1f).setDuration(POP_MS)
                .setInterpolator(new DecelerateInterpolator())
                .setListener(new AnimatorListenerAdapter() {
                    @Override
                    public void onAnimationEnd(Animator animation) {
                        animate().setListener(null);
                        then.run();
                    }
                });
    }

    private void popOut(final Runnable then) {
        animate().alpha(0f).scaleX(0.4f).scaleY(0.4f).setDuration(POP_MS)
                .setListener(new AnimatorListenerAdapter() {
                    @Override
                    public void onAnimationEnd(Animator animation) {
                        animate().setListener(null);
                        setVisibility(GONE);
                        if (then != null) {
                            then.run();
                        }
                    }
                });
    }

    private void hideCurrent() {
        if (!busy || hiding) {
            return;
        }
        hiding = true;
        handler.removeCallbacks(autoHide);
        content.animate().alpha(0f).setStartDelay(0).setDuration(FADE_MS).setListener(null);
        animateWidth(getLayoutParams().width, pillHeight, SHRINK_MS,
                new DecelerateInterpolator(), () -> popOut(() ->
                        handler.postDelayed(this::next, 250)));
    }

    /** Shows the first active alert and how many more are pending. */
    private void showMarker() {
        if (markerShown || placeholder) {
            return;
        }
        markerShown = true;
        updateMarkerText();
        popIn(() -> {
            animateWidth(pillHeight, markerWidth, EXPAND_MS / 2,
                    new DecelerateInterpolator(), null);
            content.animate().alpha(1f).setStartDelay(0).setDuration(FADE_MS).setListener(null);
            pulse = ObjectAnimator.ofFloat(badge, View.ALPHA, 1f, 0.35f);
            pulse.setDuration(800);
            pulse.setRepeatMode(ValueAnimator.REVERSE);
            pulse.setRepeatCount(ValueAnimator.INFINITE);
            pulse.start();
        });
    }

    private void updateMarkerText() {
        Message first = sticky.values().iterator().next();
        setContent(first.title, "", first.color, true);
        count.setText(sticky.size() == 1 ? "" : "+" + (sticky.size() - 1));
        count.setVisibility(sticky.size() == 1 ? GONE : VISIBLE);
        setContentDescription(first.title + ". Нажмите, чтобы открыть предупреждения");
    }

    private void hideMarkerThen(final Runnable then) {
        if (!markerShown) {
            if (then != null) {
                then.run();
            }
            return;
        }
        markerShown = false;
        stopPulse();
        content.animate().alpha(0f).setDuration(FADE_MS).setListener(null);
        popOut(then);
    }

    private void stopPulse() {
        if (pulse != null) {
            pulse.cancel();
            pulse = null;
        }
        badge.setAlpha(1f);
    }

    private void animateWidth(int from, int to, long duration,
                              android.animation.TimeInterpolator interpolator,
                              final Runnable done) {
        if (widthAnim != null) {
            widthAnim.cancel();
        }
        widthAnim = ValueAnimator.ofInt(from, to);
        widthAnim.setDuration(duration);
        widthAnim.setInterpolator(interpolator);
        widthAnim.addUpdateListener(a -> setWidth((Integer) a.getAnimatedValue()));
        if (done != null) {
            widthAnim.addListener(new AnimatorListenerAdapter() {
                private boolean cancelled;

                @Override
                public void onAnimationCancel(Animator animation) {
                    cancelled = true;
                }

                @Override
                public void onAnimationEnd(Animator animation) {
                    if (!cancelled) {
                        done.run();
                    }
                }
            });
        }
        widthAnim.start();
    }

    private void setWidth(int width) {
        ViewGroup.LayoutParams lp = getLayoutParams();
        if (lp != null) {
            lp.width = width;
            lp.height = pillHeight;
            setLayoutParams(lp);
        }
    }
}
