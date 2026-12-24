package com.haval.launcher;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONObject;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Home-screen layout chosen in the editor, kept separately for landscape (the
 * head unit) and portrait (a phone): each card's grid cell and visibility, and
 * the island's position and size.
 */
public final class LayoutStore {

    public static final String CAR = "car";
    public static final String RADIO = "radio";
    public static final String WEATHER = "weather";
    public static final String TRIP = "trip";
    public static final String DRIVE = "drive";
    public static final String SPLIT = "split";
    // LIGHTS ("lights") is retired: the lamps are drawn inside the CAR card.
    // FUEL ("fuel") is retired too: instant consumption and the brake pedal
    // were removed by user decision. Saved layouts that still contain either
    // key are silently ignored by {@link #load()} because the loop only walks
    // this array.
    public static final String[] CARDS = {CAR, RADIO, WEATHER, TRIP, DRIVE, SPLIT};

    /**
     * Upper bound for the scrollable grid height. The board only grows to
     * "deepest card + reserve rows", so this is a corruption guard, not a UX
     * limit (60 rows × ~74 dp ≈ 4400 dp of content).
     */
    public static final int MAX_ROWS = 60;

    public static String title(String id) {
        switch (id) {
            case CAR: return "Автомобиль";
            case RADIO: return "Радио и музыка";
            case WEATHER: return "Погода";
            case TRIP: return "Поездка";
            case DRIVE: return "Режим движения";
            case SPLIT: return "Сплит";
            default: return id;
        }
    }

    public static final class Cell {
        public int col, row, w, h;
        public boolean visible = true;

        public Cell(int col, int row, int w, int h) {
            this.col = col;
            this.row = row;
            this.w = w;
            this.h = h;
        }

        public Cell copy() {
            Cell c = new Cell(col, row, w, h);
            c.visible = visible;
            return c;
        }

        boolean intersects(Cell o) {
            return col < o.col + o.w && o.col < col + w && row < o.row + o.h && o.row < row + h;
        }
    }

    public static final class Layout {
        public final int cols;
        /**
         * Rows actually used by the board. Grows past {@link #baseRows} when a
         * card is dragged/resized/shown lower than the viewport; the board is
         * then scrolled. Never persisted directly — the saved cells define it.
         */
        public int rows;
        /** Rows that fill the un-scrolled viewport (= the original grid size). */
        public final int baseRows;
        public final Map<String, Cell> cells = new LinkedHashMap<String, Cell>();
        /** Island centre as a fraction of the width, top edge as a fraction of the height. */
        public float islandX = 0.5f;
        public float islandY = 0.012f;
        public float islandSize = 1f;

        Layout(int cols, int rows) {
            this.cols = cols;
            this.rows = rows;
            this.baseRows = rows;
        }

        public Layout copy() {
            Layout l = new Layout(cols, baseRows);
            l.rows = rows;
            for (Map.Entry<String, Cell> e : cells.entrySet()) {
                l.cells.put(e.getKey(), e.getValue().copy());
            }
            l.islandX = islandX;
            l.islandY = islandY;
            l.islandSize = islandSize;
            return l;
        }
    }

    private final SharedPreferences prefs;
    private final boolean portrait;

    public LayoutStore(Context context, boolean portrait) {
        this.prefs = context.getSharedPreferences("layout", Context.MODE_PRIVATE);
        this.portrait = portrait;
    }

    private String key() {
        return portrait ? "port" : "land";
    }

    public Layout defaults() {
        if (portrait) {
            Layout l = new Layout(6, 12);
            l.cells.put(CAR, new Cell(0, 0, 6, 4));
            l.cells.put(RADIO, new Cell(0, 4, 6, 3));
            l.cells.put(WEATHER, new Cell(0, 7, 6, 2));
            l.cells.put(TRIP, new Cell(0, 9, 6, 3));
            // New cards start hidden so they never land on a saved arrangement;
            // the editor lists them as "+ Название". Sizes are their comfortable
            // minimum when shown.
            l.cells.put(DRIVE, hiddenCell(0, 0, 6, 3));
            appendSplit(l);
            return l;
        }
        Layout l = new Layout(12, 6);
        l.cells.put(CAR, new Cell(0, 0, 4, 6));
        l.cells.put(RADIO, new Cell(4, 0, 4, 6));
        l.cells.put(WEATHER, new Cell(8, 0, 4, 2));
        l.cells.put(TRIP, new Cell(8, 2, 4, 4));
        l.cells.put(DRIVE, hiddenCell(0, 0, 4, 2));
        appendSplit(l);
        return l;
    }

    // Put the pair below the existing home screen without shifting any saved card.
    private static void appendSplit(Layout l) {
        Cell split = defaultCell(SPLIT, l.cols);
        if (l.rows <= MAX_ROWS - split.h) {
            split.row = l.rows;
            l.rows += split.h;
        } else {
            split.visible = false;
        }
        l.cells.put(SPLIT, split);
    }

    /**
     * Default (design) cell for a card on a board with {@code cols} columns.
     * Used both as the fallback placement and as the reference size that
     * {@link CardScaler} scales the card content against. Landscape is the
     * 12-column layout, portrait the 6-column one.
     */
    public static Cell defaultCell(String id, int cols) {
        boolean portrait = cols <= 6;
        switch (id) {
            case CAR:
                return portrait ? new Cell(0, 0, 6, 4) : new Cell(0, 0, 4, 6);
            case RADIO:
                return portrait ? new Cell(0, 4, 6, 3) : new Cell(4, 0, 4, 6);
            case WEATHER:
                return portrait ? new Cell(0, 7, 6, 2) : new Cell(8, 0, 4, 2);
            case TRIP:
                return portrait ? new Cell(0, 9, 6, 3) : new Cell(8, 2, 4, 4);
            case SPLIT:
                return portrait ? new Cell(0, 12, 6, 3) : new Cell(0, 6, 6, 4);
            case DRIVE:
                return portrait ? new Cell(0, 0, 6, 3) : new Cell(0, 0, 4, 2);
            default:
                return new Cell(0, 0, 4, 2);
        }
    }

    /** Nominal cell for a card that starts hidden; the editor re-places it when shown. */
    private static Cell hiddenCell(int col, int row, int w, int h) {
        Cell cell = new Cell(col, row, w, h);
        cell.visible = false;
        return cell;
    }

    public Layout load() {
        Layout l = defaults();
        try {
            String json = prefs.getString(key(), null);
            if (json == null) return l;
            JSONObject o = new JSONObject(json);
            JSONObject cells = o.getJSONObject("cells");
            int deepestRow = l.baseRows;
            for (String id : CARDS) {
                JSONObject c = cells.optJSONObject(id);
                if (c == null) {
                    // A card added in a later version: hidden until placed in the editor,
                    // so it never lands on top of the saved arrangement.
                    l.cells.get(id).visible = false;
                    continue;
                }
                Cell cell = new Cell(c.getInt("c"), c.getInt("r"), c.getInt("w"), c.getInt("h"));
                cell.visible = c.optBoolean("v", true);
                // Older builds clamped cells to the viewport; newer ones let the
                // board grow downward, so accept anything within MAX_ROWS.
                if (cell.col < 0 || cell.row < 0 || cell.w <= 0 || cell.h <= 0
                        || cell.col > l.cols - cell.w || cell.row > MAX_ROWS - cell.h) {
                    return defaults();
                }
                l.cells.put(id, cell);
                if (cell.visible) deepestRow = Math.max(deepestRow, cell.row + cell.h);
            }
            for (Cell a : l.cells.values()) {
                for (Cell b : l.cells.values()) {
                    if (a != b && a.visible && b.visible && a.intersects(b)) return defaults();
                }
            }
            // Rows are not persisted: derive them from the saved cells so the
            // scroll extent is restored exactly.
            l.rows = Math.min(MAX_ROWS, deepestRow);
            if (!cells.has(SPLIT)) appendSplit(l);
            l.islandX = (float) o.optDouble("ix", l.islandX);
            l.islandY = (float) o.optDouble("iy", l.islandY);
            l.islandSize = (float) o.optDouble("is", l.islandSize);
            if (!(l.islandX >= 0f && l.islandX <= 1f)) l.islandX = 0.5f;
            if (!(l.islandY >= 0f && l.islandY <= 1f)) l.islandY = 0.012f;
            if (!(l.islandSize >= 0.7f && l.islandSize <= 1.6f)) l.islandSize = 1f;
        } catch (Exception corrupt) {
            return defaults();
        }
        return l;
    }

    public void save(Layout l) {
        try {
            JSONObject cells = new JSONObject();
            for (Map.Entry<String, Cell> e : l.cells.entrySet()) {
                Cell c = e.getValue();
                cells.put(e.getKey(), new JSONObject().put("c", c.col).put("r", c.row)
                        .put("w", c.w).put("h", c.h).put("v", c.visible));
            }
            JSONObject o = new JSONObject().put("cells", cells)
                    .put("ix", l.islandX).put("iy", l.islandY).put("is", l.islandSize);
            prefs.edit().putString(key(), o.toString()).apply();
        } catch (Exception ignored) {
            // JSONObject.put only throws on NaN keys; nothing to do.
        }
    }
}
