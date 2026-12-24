package com.haval.launcher;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.DashPathEffect;
import android.graphics.Paint;
import android.graphics.RectF;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.VelocityTracker;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.ViewGroup;
import android.widget.OverScroller;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Grid board holding the home cards. Each card occupies a cell rectangle from
 * {@link LayoutStore.Layout}. In edit mode the board takes all touches:
 *
 * <ul>
 *   <li>hold a card, then drag to move it — it follows the finger, a ghost shows the
 *       snapped target (green = fits, amber = swaps with a same-size card,
 *       red = overlaps, will spring back);</li>
 *   <li>drag the round handle in its bottom-right corner to resize — the card
 *       re-lays out live, so its content is previewed at the new size;</li>
 *   <li>tap the × in its top-right corner to hide it;</li>
 *   <li>swipe over a card or the empty grid to scroll the board.</li>
 * </ul>
 *
 * <p>The board is vertically scrollable: {@link LayoutStore.Layout#rows} grows
 * past the viewport height when a card is moved/resized/shown lower than the
 * screen, and the whole grid is panned with {@link #scrollTo} (the board keeps
 * its viewport size; only its content scrolls). While a card is dragged or
 * resized near the top/bottom edge the board auto-scrolls, so it can be
 * dropped on rows that are currently off-screen. Rows stop at the deepest card
 * plus a couple of spare rows, so the empty grid is never drawn endlessly.</p>
 */
public final class BoardLayout extends ViewGroup {

    public interface Listener {
        void onLayoutEdited();
    }

    private static final int MIN_W = 2;
    private static final int MIN_H = 1;
    /** Empty editing rows kept below the deepest card so a dragged card has room. */
    private static final int RESERVE_ROWS = 2;

    private LayoutStore.Layout layout;
    private final Map<String, View> cards = new LinkedHashMap<String, View>();
    private final int gap;
    private boolean editing;
    private Listener listener;

    private final Paint gridPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint scrim = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint frame = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint ghost = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint ghostFill = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint label = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint handle = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint handleInk = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF r = new RectF();
    private int accent = Color.parseColor("#5ab0ff");

    // Height of one grid row in px. Derived from the viewport height and the
    // viewport row count (layout.baseRows), never from layout.rows: growing the
    // grid must add rows below, not shrink every existing card.
    private float cellHeightPx;

    // Current gesture.
    private static final int NONE = 0, MOVE = 1, RESIZE = 2, CLOSE = 3, SCROLL = 4, PENDING = 5;
    private int mode = NONE;
    private String dragId;
    private float downX, downY;
    private boolean dragStarted;
    private LayoutStore.Cell target;
    private int targetState; // 0 ok, 1 swap, 2 blocked
    // Size the resize gesture started from. The card is re-laid out live, so the
    // finger offset must be measured against this baseline, never against the
    // already-resized bounds (that compounds every MOVE and snaps to min/max).
    private int resizeStartW, resizeStartH;

    // Scrolling. The board itself owns the vertical offset (scrollTo), because
    // it also owns the edit gestures: a ScrollView parent would steal any drag
    // past its touch slop and break card move/resize.
    private final OverScroller flingScroller;
    private final int touchSlop;
    private final int minimumFlingVelocity;
    private VelocityTracker velocityTracker;
    private long lastVelocityEventTime = Long.MIN_VALUE;
    private float scrollDownX, scrollDownY;
    private int scrollStartScroll;
    private boolean scrollDragging;
    private float lastTouchX, lastTouchY;
    private boolean autoScrolling;

    private final Runnable pickUp = () -> {
        if (!editing || mode != PENDING || dragId == null) return;
        View card = cards.get(dragId);
        mode = MOVE;
        endVelocity();
        target = layout.cells.get(dragId).copy();
        targetState = 0;
        card.bringToFront();
        card.animate().scaleX(1.02f).scaleY(1.02f).setDuration(120);
        performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
        invalidate();
    };

    private final Runnable flingStep = new Runnable() {
        @Override
        public void run() {
            if (flingScroller.computeScrollOffset()) {
                scrollToClamped(flingScroller.getCurrY());
                postOnAnimation(this);
            }
        }
    };

    private final Runnable autoScrollStep = new Runnable() {
        @Override
        public void run() {
            if (!autoScrolling || !(mode == MOVE || mode == RESIZE) || layout == null) {
                autoScrolling = false;
                return;
            }
            int zone = autoScrollZone();
            int direction = lastTouchY < zone ? -1
                    : lastTouchY > getHeight() - zone ? 1 : 0;
            if (direction == 0) {
                autoScrolling = false;
                return;
            }
            int before = getScrollY();
            scrollToClamped(before + direction * Math.max(2, Ui.dp(getContext(), 6)));
            // At the content edge the drag still has to continue: extend the
            // board so the next tick has somewhere to scroll to.
            if (direction > 0 && getScrollY() == before) {
                growRowsForDrag();
            }
            // Same screen position, new scroll offset: trackGesture turns that
            // into the next content position (and grows rows when needed).
            if (dragId != null) {
                trackGesture(lastTouchX, lastTouchY);
            }
            postOnAnimation(this);
        }
    };

    public BoardLayout(Context context) {
        super(context);
        gap = Ui.dp(context, 12);
        setWillNotDraw(false);
        gridPaint.setStyle(Paint.Style.STROKE);
        gridPaint.setStrokeWidth(Ui.dp(context, 1));
        gridPaint.setPathEffect(new DashPathEffect(new float[]{Ui.dp(context, 4), Ui.dp(context, 6)}, 0));
        scrim.setColor(Color.argb(120, 0, 0, 0));
        frame.setStyle(Paint.Style.STROKE);
        frame.setStrokeWidth(Ui.dp(context, 2));
        ghost.setStyle(Paint.Style.STROKE);
        ghost.setStrokeWidth(Ui.dp(context, 3));
        label.setColor(Color.WHITE);
        label.setTextAlign(Paint.Align.CENTER);
        label.setFakeBoldText(true);
        label.setTextSize(Ui.dp(context, 24));
        label.setShadowLayer(Ui.dp(context, 4), 0, 0, Color.BLACK);
        handleInk.setColor(Color.WHITE);
        handleInk.setStrokeWidth(Ui.dp(context, 3));
        handleInk.setStrokeCap(Paint.Cap.ROUND);
        flingScroller = new OverScroller(context);
        ViewConfiguration vc = ViewConfiguration.get(context);
        touchSlop = vc.getScaledTouchSlop();
        minimumFlingVelocity = vc.getScaledMinimumFlingVelocity();
    }

    public void setColors(int accent, int line) {
        this.accent = accent;
        gridPaint.setColor(line);
        frame.setColor(accent);
        handle.setColor(accent);
    }

    public void setListener(Listener listener) {
        this.listener = listener;
    }

    public void addCard(String id, View view) {
        cards.put(id, view);
        addView(view);
    }

    public void setLayout(LayoutStore.Layout layout) {
        cancelInteraction();
        this.layout = layout;
        ensureRows();
        applyVisibility();
        // A (re)applied layout starts at the top: "Сброс" and "Отмена" must show
        // the restored arrangement, not wherever the old board was scrolled.
        scrollTo(0, 0);
        requestLayout();
        invalidate();
    }

    public LayoutStore.Layout layout() {
        return layout;
    }

    private void cancelInteraction() {
        removeCallbacks(pickUp);
        if (dragId != null) endGesture(0, 0, true);
        mode = NONE;
        endVelocity();
        scrollDragging = false;
        stopFling();
    }

    @Override protected void onDetachedFromWindow() {
        cancelInteraction();
        super.onDetachedFromWindow();
    }

    public void setEditing(boolean on) {
        cancelInteraction();
        editing = on;
        // Entering: reserve blank rows to drop cards into. Leaving: trim the
        // board back to the last used row so the home screen has no dead space.
        ensureRows();
        requestLayout();
        invalidate();
    }

    public boolean isEditing() {
        return editing;
    }

    private void applyVisibility() {
        for (Map.Entry<String, View> e : cards.entrySet()) {
            LayoutStore.Cell c = layout.cells.get(e.getKey());
            e.getValue().setVisibility(c != null && c.visible ? VISIBLE : GONE);
        }
    }

    /** Shows a hidden card at its old cell or the first free place; false if no room. */
    public boolean showCard(String id) {
        LayoutStore.Cell c = layout.cells.get(id);
        if (c == null) {
            return false;
        }
        LayoutStore.Cell spot = c.copy();
        spot.visible = true;
        if (!fits(id, spot)) {
            spot = findSpace(id, c.w, c.h);
            if (spot == null) {
                spot = findSpace(id, minimumWidthFor(id), minimumHeightFor(id));
            }
            if (spot == null) {
                // No hole left on the current board: extend it downward. This is
                // why the grid is allowed to grow — showing a big card must not
                // be refused just because the viewport is full.
                int height = Math.min(Math.max(c.h, minimumHeightFor(id)),
                        LayoutStore.MAX_ROWS - layout.rows);
                if (height > 0) {
                    spot = new LayoutStore.Cell(0, layout.rows,
                            Math.max(minimumWidthFor(id), Math.min(c.w, layout.cols)), height);
                    layout.rows += height;
                }
            }
            if (spot == null) {
                return false;
            }
        }
        layout.cells.put(id, spot);
        ensureRows();
        applyVisibility();
        requestLayout();
        edited();
        return true;
    }

    private LayoutStore.Cell findSpace(String id, int w, int h) {
        for (int row = 0; row + h <= layout.rows; row++) {
            for (int col = 0; col + w <= layout.cols; col++) {
                LayoutStore.Cell c = new LayoutStore.Cell(col, row, w, h);
                if (fits(id, c)) {
                    return c;
                }
            }
        }
        return null;
    }

    /**
     * Keeps the row count at "deepest visible card + editing reserve", never
     * below the viewport. Called on layout load, editor enter/exit and after
     * every move / resize / show, so the scroll extent tracks the content.
     */
    private void ensureRows() {
        if (layout == null) {
            return;
        }
        int deepest = layout.baseRows;
        for (Map.Entry<String, LayoutStore.Cell> e : layout.cells.entrySet()) {
            LayoutStore.Cell c = e.getValue();
            if (c.visible) {
                deepest = Math.max(deepest, c.row + c.h);
            }
        }
        int reserve = editing ? RESERVE_ROWS : 0;
        int rows = Math.min(LayoutStore.MAX_ROWS, Math.max(layout.baseRows, deepest + reserve));
        if (rows != layout.rows) {
            layout.rows = rows;
            requestLayout();
        }
    }

    /**
     * Nearest cell of size {@code w}×{@code h} to (col,row) where the card fits,
     * measured in grid cells and limited to {@code maxDist}. Used while dragging
     * over an occupied area so the ghost settles in a close hole instead of
     * springing back to the origin/board edge. {@code skip} (usually the card's
     * own cell) is never returned.
     */
    private LayoutStore.Cell nearestFree(String id, int col, int row, int w, int h,
                                         int maxDist, LayoutStore.Cell skip) {
        int maxCol = layout.cols - w;
        int maxRow = layout.rows - h;
        if (maxCol < 0 || maxRow < 0) {
            return null;
        }
        int maxDistSq = maxDist * maxDist;
        LayoutStore.Cell best = null;
        int bestDist = maxDistSq + 1;
        for (int r = 0; r <= maxRow; r++) {
            for (int c = 0; c <= maxCol; c++) {
                int dc = c - col;
                int dr = r - row;
                int dist = dc * dc + dr * dr;
                if (dist > maxDistSq || dist >= bestDist) {
                    continue;
                }
                if (skip != null && c == skip.col && r == skip.row) {
                    continue;
                }
                LayoutStore.Cell candidate = new LayoutStore.Cell(c, r, w, h);
                if (!fits(id, candidate)) {
                    continue;
                }
                best = candidate;
                bestDist = dist;
            }
        }
        return best;
    }

    private LayoutStore.Cell shifted(LayoutStore.Cell base, int steps,
                                     boolean horizontal, int step) {
        int col = base.col + (horizontal ? step * steps : 0);
        int row = base.row + (horizontal ? 0 : step * steps);
        if (col < 0 || row < 0 || col + base.w > layout.cols || row + base.h > layout.rows) {
            return null;
        }
        return new LayoutStore.Cell(col, row, base.w, base.h);
    }

    private int axisCentre(LayoutStore.Cell c, boolean horizontal) {
        return horizontal ? c.col * 2 + c.w : c.row * 2 + c.h;
    }

    /**
     * Makes room for the dragged card at {@code target} by pushing the cards it
     * overlaps one cell at a time along the drag axis (and their neighbours
     * transitively), like inserting an item into a packed list. Returns false if
     * something would leave the board, in which case the caller falls back to a
     * free hole or springs back. The plan is stored in {@link #pushPlan}.
     */
    private boolean planPush(String id, LayoutStore.Cell target, boolean horizontal, int step) {
        pushPlan = null;
        java.util.List<String> keys = new java.util.ArrayList<String>();
        for (Map.Entry<String, LayoutStore.Cell> e : layout.cells.entrySet()) {
            if (!e.getKey().equals(id) && e.getValue().visible) {
                keys.add(e.getKey());
            }
        }
        final int[] offset = new int[keys.size()];
        int limit = layout.cols * layout.rows * 2 + 8;
        for (int iter = 0; iter < limit; iter++) {
            LayoutStore.Cell[] cells = new LayoutStore.Cell[keys.size()];
            for (int i = 0; i < keys.size(); i++) {
                cells[i] = shifted(layout.cells.get(keys.get(i)), offset[i], horizontal, step);
                if (cells[i] == null) {
                    return false;
                }
            }
            boolean moved = false;
            // The drop target pushes whatever it covers.
            for (int i = 0; i < keys.size() && !moved; i++) {
                if (target.intersects(cells[i])) {
                    offset[i]++;
                    moved = true;
                }
            }
            // Displaced cards push their neighbours in turn.
            for (int i = 0; i < keys.size() && !moved; i++) {
                for (int j = i + 1; j < keys.size() && !moved; j++) {
                    if (!cells[i].intersects(cells[j])) {
                        continue;
                    }
                    int ci = axisCentre(cells[i], horizontal);
                    int cj = axisCentre(cells[j], horizontal);
                    boolean pushFirst = step > 0 ? ci >= cj : ci <= cj;
                    offset[pushFirst ? i : j]++;
                    moved = true;
                }
            }
            if (!moved) {
                pushPlan = new LinkedHashMap<String, LayoutStore.Cell>();
                for (int i = 0; i < keys.size(); i++) {
                    if (offset[i] != 0) {
                        pushPlan.put(keys.get(i), cells[i]);
                    }
                }
                return true;
            }
        }
        return false;
    }

    private boolean fits(String id, LayoutStore.Cell c) {
        return collider(id, c, null) == 0;
    }

    /** Number of visible cards (other than {@code id}) overlapping {@code c}; the first is stored. */
    private int collider(String id, LayoutStore.Cell c, String[] first) {
        int n = 0;
        for (Map.Entry<String, LayoutStore.Cell> e : layout.cells.entrySet()) {
            if (e.getKey().equals(id) || !e.getValue().visible) {
                continue;
            }
            if (c.intersects(e.getValue())) {
                if (n == 0 && first != null) {
                    first[0] = e.getKey();
                }
                n++;
            }
        }
        return n;
    }

    private void edited() {
        invalidate();
        if (listener != null) {
            listener.onLayoutEdited();
        }
    }

    // ---- scrolling ---------------------------------------------------------

    private int contentHeight() {
        if (layout == null) {
            return 0;
        }
        return Math.max(0, Math.round(layout.rows * cellH() - gap));
    }

    private int maxScroll() {
        return Math.max(0, contentHeight() - getHeight());
    }

    private void scrollToClamped(int y) {
        int clamped = Math.max(0, Math.min(maxScroll(), y));
        if (clamped != getScrollY()) {
            scrollTo(0, clamped);
        }
    }

    private int autoScrollZone() {
        return Math.min(Ui.dp(getContext(), 96),
                Math.max(Ui.dp(getContext(), 40), getHeight() / 5));
    }

    private void maybeAutoScroll() {
        if (autoScrolling || dragId == null) {
            return;
        }
        int zone = autoScrollZone();
        if (lastTouchY < zone || lastTouchY > getHeight() - zone) {
            autoScrolling = true;
            postOnAnimation(autoScrollStep);
        }
    }

    private void growRowsForDrag() {
        if (dragId == null || layout == null || layout.rows >= LayoutStore.MAX_ROWS) {
            return;
        }
        layout.rows = Math.min(LayoutStore.MAX_ROWS, layout.rows + 1);
        requestLayout();
    }

    private void stopFling() {
        removeCallbacks(flingStep);
        flingScroller.forceFinished(true);
    }

    private void trackVelocity(MotionEvent ev) {
        if (ev.getEventTime() == lastVelocityEventTime) {
            return;
        }
        if (velocityTracker == null) {
            velocityTracker = VelocityTracker.obtain();
        }
        velocityTracker.addMovement(ev);
        lastVelocityEventTime = ev.getEventTime();
    }

    private void beginVelocity(MotionEvent ev) {
        endVelocity();
        lastVelocityEventTime = Long.MIN_VALUE;
        trackVelocity(ev);
    }

    private void endVelocity() {
        if (velocityTracker != null) {
            velocityTracker.recycle();
            velocityTracker = null;
        }
    }

    private int flingVelocity() {
        if (velocityTracker == null) {
            return 0;
        }
        velocityTracker.computeCurrentVelocity(1000);
        return Math.round(velocityTracker.getYVelocity());
    }

    private void startFling() {
        int max = maxScroll();
        int velocity = flingVelocity();
        if (max <= 0 || Math.abs(velocity) < minimumFlingVelocity) {
            return;
        }
        flingScroller.fling(0, getScrollY(), 0, -velocity, 0, 0, 0, max);
        postOnAnimation(flingStep);
    }

    /** Vertical drag over the grid with a fling on release, shared by both modes. */
    private boolean scrollTouch(MotionEvent ev) {
        switch (ev.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                stopFling();
                beginVelocity(ev);
                scrollDownX = ev.getX();
                scrollDownY = ev.getY();
                scrollStartScroll = getScrollY();
                scrollDragging = false;
                return true;
            case MotionEvent.ACTION_MOVE: {
                trackVelocity(ev);
                if (!scrollDragging) {
                    float dy = ev.getY() - scrollDownY;
                    float dx = ev.getX() - scrollDownX;
                    if (Math.abs(dy) <= touchSlop || Math.abs(dy) <= Math.abs(dx)) {
                        return true;
                    }
                    scrollDragging = true;
                    // Keep the part of the first move beyond the touch slop.
                    scrollDownY += Math.copySign(touchSlop, dy);
                    scrollStartScroll = getScrollY();
                }
                scrollToClamped(scrollStartScroll - Math.round(ev.getY() - scrollDownY));
                return true;
            }
            case MotionEvent.ACTION_UP:
                trackVelocity(ev);
                if (scrollDragging) {
                    startFling();
                }
                endVelocity();
                scrollDragging = false;
                return true;
            case MotionEvent.ACTION_CANCEL:
                endVelocity();
                scrollDragging = false;
                return true;
            default:
                return false;
        }
    }

    // ---- geometry ----------------------------------------------------------

    private float cellW() {
        return (getWidth() + gap) / (float) layout.cols;
    }

    private float cellH() {
        if (cellHeightPx > 0f) {
            return cellHeightPx;
        }
        if (layout == null || layout.baseRows <= 0) {
            return 1f;
        }
        return (getHeight() + gap) / (float) layout.baseRows;
    }

    private void rectOf(LayoutStore.Cell c, RectF out) {
        float cw = cellW();
        float ch = cellH();
        out.set(c.col * cw, c.row * ch, (c.col + c.w) * cw - gap, (c.row + c.h) * ch - gap);
    }

    @Override
    protected void onMeasure(int widthSpec, int heightSpec) {
        int w = MeasureSpec.getSize(widthSpec);
        int h = MeasureSpec.getSize(heightSpec);
        setMeasuredDimension(w, h);
        if (layout == null) {
            return;
        }
        // The viewport is the board's own height (the dock/header keep theirs);
        // scrolling moves the content inside this fixed window.
        cellHeightPx = (h + gap) / (float) layout.baseRows;
        float cw = (w + gap) / (float) layout.cols;
        for (Map.Entry<String, View> e : cards.entrySet()) {
            LayoutStore.Cell c = layout.cells.get(e.getKey());
            View v = e.getValue();
            if (c == null || v.getVisibility() == GONE) {
                continue;
            }
            int cwPx = Math.max(0, Math.round(c.w * cw - gap));
            int chPx = Math.max(0, Math.round(c.h * cellHeightPx - gap));
            if (v instanceof CardScaler) {
                // Scale the card content against its default cell, not against
                // the saved (possibly resized) one: a 4x6 card that was grown
                // to 6x6 must render larger, not simply reflow at 1:1.
                LayoutStore.Cell base = LayoutStore.defaultCell(e.getKey(), layout.cols);
                ((CardScaler) v).setReferenceSize(
                        Math.max(1, Math.round(base.w * cw - gap)),
                        Math.max(1, Math.round(base.h * cellHeightPx - gap)));
            }
            v.measure(MeasureSpec.makeMeasureSpec(cwPx, MeasureSpec.EXACTLY),
                    MeasureSpec.makeMeasureSpec(chPx, MeasureSpec.EXACTLY));
        }
    }

    @Override
    protected void onLayout(boolean changed, int l, int t, int right, int b) {
        if (layout == null) {
            return;
        }
        for (Map.Entry<String, View> e : cards.entrySet()) {
            LayoutStore.Cell c = layout.cells.get(e.getKey());
            View v = e.getValue();
            if (c == null || v.getVisibility() == GONE) {
                continue;
            }
            rectOf(c, r);
            v.layout(Math.round(r.left), Math.round(r.top),
                    Math.round(r.left) + v.getMeasuredWidth(),
                    Math.round(r.top) + v.getMeasuredHeight());
        }
        // A trimmed board can leave the scroll offset past the new content.
        scrollToClamped(getScrollY());
    }

    // ---- edit drawing ------------------------------------------------------

    @Override
    protected void dispatchDraw(Canvas canvas) {
        if (editing && layout != null) {
            float cw = cellW();
            float ch = cellH();
            // Only the rows inside the viewport (plus one on each side) are
            // drawn: growing the grid must not cost a full-canvas dash pass.
            int firstRow = Math.max(0, (int) Math.floor(getScrollY() / ch));
            int lastRow = Math.min(layout.rows,
                    (int) Math.ceil((getScrollY() + getHeight()) / ch));
            for (int row = firstRow; row < lastRow; row++) {
                for (int col = 0; col < layout.cols; col++) {
                    r.set(col * cw, row * ch, (col + 1) * cw - gap, (row + 1) * ch - gap);
                    canvas.drawRoundRect(r, gap, gap, gridPaint);
                }
            }
        }
        super.dispatchDraw(canvas);
        if (!editing || layout == null) {
            return;
        }
        float radius = Ui.dp(getContext(), 22);
        float hr = Ui.dp(getContext(), 24);
        for (Map.Entry<String, View> e : cards.entrySet()) {
            View v = e.getValue();
            if (v.getVisibility() == GONE) {
                continue;
            }
            r.set(v.getLeft() + v.getTranslationX(), v.getTop() + v.getTranslationY(),
                    v.getRight() + v.getTranslationX(), v.getBottom() + v.getTranslationY());
            canvas.drawRoundRect(r, radius, radius, scrim);
            frame.setAlpha(e.getKey().equals(dragId) ? 255 : 150);
            canvas.drawRoundRect(r, radius, radius, frame);
            canvas.drawText(LayoutStore.title(e.getKey()), r.centerX(),
                    r.centerY() + label.getTextSize() / 3f, label);
            // Resize handle, bottom-right.
            float hx = r.right - hr * 1.1f;
            float hy = r.bottom - hr * 1.1f;
            canvas.drawCircle(hx, hy, hr, handle);
            float a = hr * 0.42f;
            canvas.drawLine(hx - a, hy + a, hx + a, hy - a, handleInk);
            canvas.drawLine(hx + a, hy - a, hx + a * 0.1f, hy - a, handleInk);
            canvas.drawLine(hx + a, hy - a, hx + a, hy - a * 0.1f, handleInk);
            canvas.drawLine(hx - a, hy + a, hx - a * 0.1f, hy + a, handleInk);
            canvas.drawLine(hx - a, hy + a, hx - a, hy + a * 0.1f, handleInk);
            // Hide button, top-right.
            float cx = r.right - hr * 1.1f;
            float cy = r.top + hr * 1.1f;
            handle.setColor(Color.parseColor("#e0564e"));
            canvas.drawCircle(cx, cy, hr * 0.85f, handle);
            handle.setColor(accent);
            float x = hr * 0.32f;
            canvas.drawLine(cx - x, cy - x, cx + x, cy + x, handleInk);
            canvas.drawLine(cx - x, cy + x, cx + x, cy - x, handleInk);
        }
        if (target != null && (mode == MOVE || mode == RESIZE)) {
            int color = targetState == 0 ? Color.parseColor("#5fd38a")
                    : targetState == 1 ? Color.parseColor("#ffb84d") : Color.parseColor("#ff5a5a");
            ghost.setColor(color);
            ghostFill.setColor(Color.argb(50, Color.red(color), Color.green(color), Color.blue(color)));
            rectOf(target, r);
            canvas.drawRoundRect(r, radius, radius, ghostFill);
            canvas.drawRoundRect(r, radius, radius, ghost);
        }
    }

    // ---- touch -------------------------------------------------------------

    @Override
    public boolean onInterceptTouchEvent(MotionEvent ev) {
        if (editing) {
            return true;
        }
        if (layout == null) {
            return false;
        }
        switch (ev.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                stopFling();
                beginVelocity(ev);
                scrollDownX = ev.getX();
                scrollDownY = ev.getY();
                scrollStartScroll = getScrollY();
                scrollDragging = false;
                return false;
            case MotionEvent.ACTION_MOVE:
                trackVelocity(ev);
                if (maxScroll() <= 0) {
                    return false;
                }
                float dy = ev.getY() - scrollDownY;
                float dx = ev.getX() - scrollDownX;
                if (Math.abs(dy) > touchSlop && Math.abs(dy) > Math.abs(dx)) {
                    scrollDragging = true;
                    scrollDownY = ev.getY();
                    scrollStartScroll = getScrollY();
                    return true;
                }
                return false;
            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_CANCEL:
                endVelocity();
                scrollDragging = false;
                return false;
            default:
                return false;
        }
    }

    @Override
    public boolean onTouchEvent(MotionEvent ev) {
        if (layout == null) {
            return false;
        }
        if (!editing) {
            return scrollTouch(ev);
        }
        float x = ev.getX();
        float y = ev.getY();
        switch (ev.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                scrollTouch(ev);
                lastTouchX = x;
                lastTouchY = y;
                dragStarted = false;
                startGesture(x, y + getScrollY());
                return true;
            case MotionEvent.ACTION_MOVE:
                lastTouchX = x;
                lastTouchY = y;
                // Small finger jitter near the edge must not start auto-scroll.
                if (mode != SCROLL && !dragStarted) {
                    float dx = x - scrollDownX, dy = y - scrollDownY;
                    if (dx * dx + dy * dy <= touchSlop * touchSlop) return true;
                    dragStarted = true;
                }
                if (mode == PENDING || mode == CLOSE) {
                    // Once the finger moves, even a pause mid-swipe cannot grab a card.
                    removeCallbacks(pickUp);
                    mode = SCROLL;
                    dragId = null;
                    invalidate();
                }
                if (mode == SCROLL) return scrollTouch(ev);
                if (mode == MOVE || mode == RESIZE) {
                    trackGesture(x, y);
                    maybeAutoScroll();
                }
                return true;
            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_CANCEL:
                removeCallbacks(pickUp);
                if (mode == SCROLL) {
                    mode = NONE;
                    return scrollTouch(ev);
                }
                endVelocity();
                endGesture(x, y, ev.getActionMasked() == MotionEvent.ACTION_CANCEL);
                return true;
            case MotionEvent.ACTION_POINTER_DOWN:
                cancelInteraction();
                return true;
            default:
                return true;
        }
    }

    private void startGesture(float x, float y) {
        float radius = Ui.dp(getContext(), 24);
        mode = SCROLL;
        for (Map.Entry<String, View> e : cards.entrySet()) {
            View v = e.getValue();
            if (v.getVisibility() != VISIBLE || x < v.getLeft() || x > v.getRight()
                    || y < v.getTop() || y > v.getBottom()) continue;
            dragId = e.getKey();
            downX = x;
            downY = y;
            float dx = x - (v.getRight() - radius * 1.1f);
            float top = y - (v.getTop() + radius * 1.1f);
            float bottom = y - (v.getBottom() - radius * 1.1f);
            if (dx * dx + top * top <= radius * radius) {
                mode = CLOSE;
            } else if (dx * dx + bottom * bottom <= radius * radius) {
                mode = RESIZE;
                endVelocity();
                LayoutStore.Cell origin = layout.cells.get(dragId);
                resizeStartW = origin.w;
                resizeStartH = origin.h;
            } else {
                mode = PENDING;
                postDelayed(pickUp, ViewConfiguration.getLongPressTimeout());
            }
            return;
        }
    }

    private void trackGesture(float x, float y) {
        if (dragId == null) {
            return;
        }
        View v = cards.get(dragId);
        LayoutStore.Cell cur = layout.cells.get(dragId);
        // Touch events arrive in viewport coordinates; drag math works in grid
        // content coordinates so auto-scroll shifts the card with the finger.
        float contentY = y + getScrollY();
        float dx = x - downX;
        float dy = contentY - downY;
        if (mode == MOVE) {
            v.setTranslationX(dx);
            v.setTranslationY(dy);
            int rawRow = Math.round((v.getTop() + dy) / cellH());
            // Dragging below the current board extends it instead of sticking
            // to the last row; the spare rows (or auto-scroll) provide room.
            if (rawRow + cur.h > layout.rows && layout.rows < LayoutStore.MAX_ROWS) {
                layout.rows = Math.min(LayoutStore.MAX_ROWS, rawRow + cur.h + RESERVE_ROWS);
                requestLayout();
            }
            int col = Math.round((v.getLeft() + dx) / cellW());
            int row = rawRow;
            col = Math.max(0, Math.min(layout.cols - cur.w, col));
            row = Math.max(0, Math.min(layout.rows - cur.h, row));
            LayoutStore.Cell desired = new LayoutStore.Cell(col, row, cur.w, cur.h);
            target = desired;
            pushPlan = null;
            targetState = classify(dragId, desired, cur);
            if (targetState == 1) {
                target = swapMoved; // exact swap with a same-size card
            } else if (targetState == 2) {
                // Occupied and not a clean swap: first try a close free hole of
                // the same size; otherwise push the covered cards along the drag
                // axis. Never spring to a board edge.
                LayoutStore.Cell nearest = nearestFree(dragId, col, row, cur.w, cur.h, 2, cur);
                if (nearest != null
                        && (nearest.col - cur.col) * (col - cur.col)
                        + (nearest.row - cur.row) * (row - cur.row) < 0) {
                    nearest = null; // never jump against the drag
                }
                if (nearest != null) {
                    target = nearest;
                    targetState = 0;
                } else {
                    boolean horizontal = Math.abs(dx) >= Math.abs(dy);
                    int step = horizontal ? (dx >= 0 ? 1 : -1) : (dy >= 0 ? 1 : -1);
                    if (planPush(dragId, desired, horizontal, step)) {
                        target = desired;
                        targetState = 0;
                    }
                }
            }
        } else if (mode == RESIZE) {
            // Measure from the size the gesture started with, never from the
            // live bounds: the card is re-laid out on every fitting step, so
            // (v.getRight() + dx) fed the previous step's growth back into the
            // next one and drove the size to the board edge (or the minimum)
            // within a few MOVE events.
            int wantW = resizeStartW + Math.round(dx / cellW());
            int rawWantH = resizeStartH + Math.round(dy / cellH());
            if (cur.row + rawWantH > layout.rows && layout.rows < LayoutStore.MAX_ROWS) {
                layout.rows = Math.min(LayoutStore.MAX_ROWS, cur.row + rawWantH + RESERVE_ROWS);
                requestLayout();
            }
            int wantH = rawWantH;
            // Never shrink a card below ~75% of its design cell: below that the
            // uniformly scaled content stops being readable from the driver's
            // seat. Larger saved layouts are still rendered as they are.
            wantW = Math.max(minimumWidthFor(dragId),
                    Math.min(layout.cols - cur.col, wantW));
            wantH = Math.max(minimumHeightFor(dragId),
                    Math.min(layout.rows - cur.row, wantH));
            LayoutStore.Cell next = resizedWithinBoard(dragId, cur, wantW, wantH);
            target = next;
            targetState = 0;
            if (next.w != cur.w || next.h != cur.h) {
                cur.w = next.w;
                cur.h = next.h;
                requestLayout(); // live preview of the content at the new size
            }
        }
        invalidate();
    }

    /**
     * Cell rectangle anchored at {@code anchor}'s top-left, closest to the
     * requested {@code wantW}×{@code wantH} and still free. Expansion blocked
     * by a neighbour is reduced one cell at a time (largest area on a tie), so
     * the live preview settles on the nearest allowed intermediate size
     * instead of snapping to the minimum or the board edge.
     */
    private LayoutStore.Cell resizedWithinBoard(String id, LayoutStore.Cell anchor,
                                                int wantW, int wantH) {
        LayoutStore.Cell desired = new LayoutStore.Cell(anchor.col, anchor.row, wantW, wantH);
        if (fits(id, desired)) {
            return desired;
        }
        LayoutStore.Cell best = null;
        int bestDeviation = Integer.MAX_VALUE;
        int bestArea = -1;
        int minWidth = minimumWidthFor(id);
        int minHeight = minimumHeightFor(id);
        for (int w = wantW; w >= minWidth; w--) {
            for (int h = wantH; h >= minHeight; h--) {
                int deviation = (wantW - w) + (wantH - h);
                if (deviation > bestDeviation) {
                    continue;
                }
                LayoutStore.Cell candidate = new LayoutStore.Cell(anchor.col, anchor.row, w, h);
                if (!fits(id, candidate)) {
                    continue;
                }
                int area = w * h;
                if (deviation < bestDeviation || area > bestArea) {
                    best = candidate;
                    bestDeviation = deviation;
                    bestArea = area;
                }
            }
        }
        // Shrinking always fits and the current size fits, so this is defensive.
        return best != null ? best
                : new LayoutStore.Cell(anchor.col, anchor.row,
                        Math.max(minimumWidthFor(id), anchor.w),
                        Math.max(minimumHeightFor(id), anchor.h));
    }

    /** Readability floor for the resize gesture: 75% of the card's design cell. */
    private int minimumWidthFor(String id) {
        if (layout == null) {
            return MIN_W;
        }
        LayoutStore.Cell base = LayoutStore.defaultCell(id, layout.cols);
        return Math.max(MIN_W, (int) Math.ceil(base.w * 0.75f));
    }

    private int minimumHeightFor(String id) {
        if (layout == null) {
            return MIN_H;
        }
        LayoutStore.Cell base = LayoutStore.defaultCell(id, layout.cols);
        return Math.max(MIN_H, (int) Math.ceil(base.h * 0.75f));
    }

    // Planned swap for the current drag target: the other card and both new cells.
    private String swapOther;
    private LayoutStore.Cell swapMoved, swapOtherCell;
    // Cards displaced from the drop target when a move pushes them aside.
    private Map<String, LayoutStore.Cell> pushPlan;

    /**
     * 0 = free, 1 = swap, 2 = blocked. A drop on exactly one other card swaps
     * them when the result still tiles cleanly: same-size cards trade places;
     * neighbours sharing a column (or row) trade order inside the space they
     * cover together, keeping their own sizes.
     */
    private int classify(String id, LayoutStore.Cell t, LayoutStore.Cell from) {
        swapOther = null;
        String[] first = new String[1];
        int n = collider(id, t, first);
        if (n == 0) {
            return 0;
        }
        if (n != 1) {
            return 2;
        }
        LayoutStore.Cell o = layout.cells.get(first[0]);
        LayoutStore.Cell moved;
        LayoutStore.Cell other;
        // A swap is only planned when the finger reaches the other card's cell.
        // A partial overlap used to trigger it too and teleported the ghost to
        // the far card (the "snaps to the edge" bug).
        if (t.col != o.col || t.row != o.row) {
            return 2;
        }
        if (o.w == from.w && o.h == from.h) {
            moved = new LayoutStore.Cell(o.col, o.row, from.w, from.h);
            other = new LayoutStore.Cell(from.col, from.row, o.w, o.h);
        } else if (o.col == from.col && o.w == from.w
                && (o.row + o.h == from.row || from.row + from.h == o.row)) {
            int top = Math.min(o.row, from.row);
            boolean movedWasAbove = from.row < o.row;
            other = new LayoutStore.Cell(o.col, movedWasAbove ? top : top + from.h, o.w, o.h);
            moved = new LayoutStore.Cell(from.col, movedWasAbove ? top + o.h : top, from.w, from.h);
        } else if (o.row == from.row && o.h == from.h
                && (o.col + o.w == from.col || from.col + from.w == o.col)) {
            int left = Math.min(o.col, from.col);
            boolean movedWasLeft = from.col < o.col;
            other = new LayoutStore.Cell(movedWasLeft ? left : left + from.w, o.row, o.w, o.h);
            moved = new LayoutStore.Cell(movedWasLeft ? left + o.w : left, from.row, from.w, from.h);
        } else {
            return 2;
        }
        // The rest of the board must stay untouched by the new arrangement.
        for (java.util.Map.Entry<String, LayoutStore.Cell> e : layout.cells.entrySet()) {
            String k = e.getKey();
            if (k.equals(id) || k.equals(first[0]) || !e.getValue().visible) {
                continue;
            }
            if (moved.intersects(e.getValue()) || other.intersects(e.getValue())) {
                return 2;
            }
        }
        swapOther = first[0];
        swapMoved = moved;
        swapOtherCell = other;
        return 1;
    }

    private void endGesture(float x, float y, boolean cancelled) {
        if (dragId == null) {
            return;
        }
        autoScrolling = false;
        removeCallbacks(autoScrollStep);
        final View v = cards.get(dragId);
        LayoutStore.Cell cur = layout.cells.get(dragId);
        float contentY = y + getScrollY();
        if (mode == CLOSE) {
            if (!cancelled && Math.abs(x - downX) < gap * 2
                    && Math.abs(contentY - downY) < gap * 2) {
                cur.visible = false;
                applyVisibility();
                requestLayout();
                edited();
            }
        } else if (mode == MOVE) {
            v.animate().scaleX(1f).scaleY(1f).setDuration(120);
            float oldLeft = v.getLeft() + v.getTranslationX();
            float oldTop = v.getTop() + v.getTranslationY();
            if (!cancelled && target != null && targetState != 2
                    && (target.col != cur.col || target.row != cur.row)) {
                if (targetState == 1 && swapOther != null) {
                    LayoutStore.Cell o = layout.cells.get(swapOther);
                    final View ov = cards.get(swapOther);
                    float ox = ov.getLeft();
                    float oy = ov.getTop();
                    o.col = swapOtherCell.col;
                    o.row = swapOtherCell.row;
                    rectOf(o, r);
                    ov.setTranslationX(ox - r.left);
                    ov.setTranslationY(oy - r.top);
                    ov.animate().translationX(0f).translationY(0f).setDuration(260)
                            .setInterpolator(new android.view.animation.DecelerateInterpolator())
                            .setUpdateListener(a -> invalidate());
                } else if (pushPlan != null) {
                    for (Map.Entry<String, LayoutStore.Cell> e : pushPlan.entrySet()) {
                        LayoutStore.Cell displaced = layout.cells.get(e.getKey());
                        final View dv = cards.get(e.getKey());
                        if (displaced == null || dv == null) {
                            continue;
                        }
                        float ox = dv.getLeft();
                        float oy = dv.getTop();
                        displaced.col = e.getValue().col;
                        displaced.row = e.getValue().row;
                        rectOf(displaced, r);
                        dv.setTranslationX(ox - r.left);
                        dv.setTranslationY(oy - r.top);
                        dv.animate().translationX(0f).translationY(0f).setDuration(260)
                                .setInterpolator(new android.view.animation.DecelerateInterpolator())
                                .setUpdateListener(a -> invalidate());
                    }
                }
                cur.col = target.col;
                cur.row = target.row;
                // Land smoothly: start from where the finger left it.
                rectOf(cur, r);
                v.setTranslationX(oldLeft - r.left);
                v.setTranslationY(oldTop - r.top);
                requestLayout();
                edited();
            }
            // The edit overlay is drawn by the board, so redraw it every frame.
            v.animate().translationX(0f).translationY(0f).setDuration(220)
                    .setInterpolator(new android.view.animation.DecelerateInterpolator())
                    .setUpdateListener(a -> invalidate());
        } else if (mode == RESIZE) {
            if (cancelled) {
                cur.w = resizeStartW;
                cur.h = resizeStartH;
                requestLayout();
            } else if (cur.w != resizeStartW || cur.h != resizeStartH) {
                edited();
            }
        }
        mode = NONE;
        dragId = null;
        target = null;
        pushPlan = null;
        // Moving/resizing may have left the deepest card lower than before.
        ensureRows();
        invalidate();
    }
}
