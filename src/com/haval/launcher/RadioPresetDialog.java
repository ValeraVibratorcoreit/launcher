package com.haval.launcher;

import android.app.Dialog;
import android.content.Context;
import android.graphics.Color;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.util.List;

/**
 * "Назначить частоту" for one of the five radio preset buttons.
 *
 * <p>The card's buttons were previously writable only by long-pressing with the
 * wanted station already playing, which is neither discoverable nor precise.
 * This dialog offers the three ways the driver actually needs:</p>
 * <ul>
 *   <li>the station that is on air right now;</li>
 *   <li>any favourite the car already knows ({@code
 *       sys.radio.rds_fm_favorite_station_list}, falling back to the legacy
 *       {@code fm_favorites_station_list} — {@link RadioController.RadioInfo#presets()}
 *       merges both), shown as frequency + RDS PS;</li>
 *   <li>manual tuning in 0.1 MHz (FM) / 9 kHz (AM) steps for a station the
 *       tuner has never stored.</li>
 * </ul>
 *
 * <p>The dialog only reports the choice; {@code HomeActivity} owns persistence
 * and the car write, so the local and machine states always change together.</p>
 */
final class RadioPresetDialog extends Dialog {

    interface Callback {
        void onAssign(int slot, int freqKhz, String ps);

        void onClear(int slot);
    }

    private final ThemeStore.Palette palette;
    private final int slot;
    private final int band;
    private final int stepKhz;
    private final Callback callback;
    private final List<RadioController.Preset> favourites;
    private final TextView draftView;
    private int draftKhz;

    RadioPresetDialog(Context context, ThemeStore.Palette palette,
            RadioController.RadioInfo info, RadioPresets local,
            int slot, Callback callback) {
        super(context);
        this.palette = palette;
        this.slot = slot;
        this.callback = callback;
        this.band = info.band;
        this.stepKhz = band == RadioController.BAND_AM ? 9 : 100;
        this.favourites = info.presets();

        int stored = local.frequency(band, slot);
        if (stored <= 0 && info.band == band) {
            stored = info.freqKhz;
        }
        this.draftKhz = normalise(stored > 0 ? stored : minKhz());

        requestWindowFeature(Window.FEATURE_NO_TITLE);
        LinearLayout root = Ui.column(context);
        root.setBackground(Ui.round(palette.card, Ui.dp(context, 22),
                Ui.dp(context, 1), palette.line));
        int pad = Ui.dp(context, 22);
        root.setPadding(pad, pad, pad, pad);

        root.addView(header(context, stored));
        root.addView(Ui.label(context, 16, palette.muted, false, "Частота"));
        LinearLayout manual = Ui.row(context);
        manual.setGravity(Gravity.CENTER_VERTICAL);
        manual.addView(stepButton(context, "−", -stepKhz));
        draftView = Ui.label(context, 34, palette.accent, true, "");
        draftView.setGravity(Gravity.CENTER);
        refreshDraft();
        manual.addView(draftView, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        manual.addView(stepButton(context, "+", stepKhz));
        root.addView(manual, Ui.matchW(ViewGroup.LayoutParams.WRAP_CONTENT));

        LinearLayout actions = Ui.row(context);
        TextView assign = action(context, "Назначить", palette.accent, palette.bg, true);
        assign.setOnClickListener(v -> assign(draftKhz, nameOf(draftKhz)));
        actions.addView(assign, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        if (stored > 0) {
            actions.addView(Ui.gap(context, Ui.dp(context, 10)));
            TextView clear = action(context, "Убрать", palette.soft, palette.ink, false);
            clear.setOnClickListener(v -> {
                callback.onClear(slot);
                dismiss();
            });
            actions.addView(clear);
        }
        root.addView(actions, Ui.matchW(ViewGroup.LayoutParams.WRAP_CONTENT));

        root.addView(Ui.label(context, 16, palette.muted, false,
                "Текущая станция"));
        if (info.freqKhz > 0 && info.band == band) {
            root.addView(presetRow(context, info.freqKhz, info.nameOf(info.freqKhz),
                    "сейчас в эфире"), Ui.matchW(ViewGroup.LayoutParams.WRAP_CONTENT));
        } else {
            // No tuner (or a band change underneath): an assignable row with a
            // "-1" frequency would then quietly save 87.5 MHz.
            root.addView(Ui.label(context, 17, palette.muted, false,
                    "нет данных от тюнера"), Ui.matchW(ViewGroup.LayoutParams.WRAP_CONTENT));
        }

        root.addView(Ui.label(context, 16, palette.muted, false,
                "Избранные станции машины"));
        LinearLayout favouritesColumn = Ui.column(context);
        if (favourites.isEmpty()) {
            favouritesColumn.addView(Ui.label(context, 17, palette.muted, false,
                    "Список пуст: сохраните станции в штатном радио."));
        } else {
            for (RadioController.Preset preset : favourites) {
                favouritesColumn.addView(presetRow(context, preset.freqKhz, preset.ps,
                        preset.index > 0 ? "слот " + preset.index : null),
                        Ui.matchW(ViewGroup.LayoutParams.WRAP_CONTENT));
            }
        }
        LinearLayout.LayoutParams favouritesParams =
                Ui.matchW(ViewGroup.LayoutParams.WRAP_CONTENT);
        favouritesParams.topMargin = Ui.dp(context, 4);
        root.addView(favouritesColumn, favouritesParams);

        TextView cancel = action(context, "Отмена", palette.soft, palette.ink, false);
        cancel.setOnClickListener(v -> dismiss());
        LinearLayout.LayoutParams cancelParams = Ui.matchW(ViewGroup.LayoutParams.WRAP_CONTENT);
        cancelParams.topMargin = Ui.dp(context, 12);
        root.addView(cancel, cancelParams);

        /*
         * The whole dialog is the scrollable part, not only the favourites
         * list: in landscape a phone is ~360 dp high, and the fixed 240 dp
         * list plus the header/tuner/actions used to make the dialog taller
         * than the window, so the bottom buttons overlapped or were clipped.
         * The post() below caps the window to 90% of the screen and the outer
         * ScrollView then scrolls everything together.
         */
        ScrollView outer = new ScrollView(context);
        outer.setFillViewport(false);
        outer.addView(root, new ScrollView.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        setContentView(outer);
        Window window = getWindow();
        if (window != null) {
            window.setBackgroundDrawable(Ui.round(Color.TRANSPARENT, 0));
            int width = Math.min(context.getResources().getDisplayMetrics().widthPixels
                            - Ui.dp(context, 80),
                    Ui.dp(context, 760));
            final int dialogWidth = Math.max(width, Ui.dp(context, 360));
            float heightDp = context.getResources().getDisplayMetrics().heightPixels
                    / context.getResources().getDisplayMetrics().density;
            int maxHeight = Math.round(
                    context.getResources().getDisplayMetrics().heightPixels * 0.90f);
            // Landscape phone/HU: the content is taller than the screen, so the
            // window gets a fixed height and the outer ScrollView scrolls.
            int dialogHeight = heightDp < 620f
                    ? maxHeight : WindowManager.LayoutParams.WRAP_CONTENT;
            window.setLayout(dialogWidth, dialogHeight);
        }
    }

    private View header(Context context, int stored) {
        LinearLayout row = Ui.row(context);
        row.setGravity(Gravity.CENTER_VERTICAL);
        TextView title = Ui.label(context, 26, palette.ink, true,
                "Кнопка " + slot + " · "
                        + (band == RadioController.BAND_AM ? "AM" : "FM"));
        title.setSingleLine(true);
        title.setEllipsize(TextUtils.TruncateAt.END);
        row.addView(title, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        TextView close = Ui.label(context, 26, palette.muted, true, "×");
        close.setGravity(Gravity.CENTER);
        close.setOnClickListener(v -> dismiss());
        row.addView(close, new LinearLayout.LayoutParams(Ui.dp(context, 48),
                Ui.dp(context, 48)));
        return row;
    }

    private TextView stepButton(Context context, String text, int delta) {
        TextView view = Ui.label(context, 28, palette.ink, true, text);
        view.setGravity(Gravity.CENTER);
        view.setBackground(Ui.round(palette.soft, Ui.dp(context, 14),
                Ui.dp(context, 1), palette.line));
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
                Ui.dp(context, 64), Ui.dp(context, 56));
        params.rightMargin = Ui.dp(context, 6);
        params.leftMargin = Ui.dp(context, 6);
        view.setLayoutParams(params);
        view.setOnClickListener(v -> {
            draftKhz = normalise(draftKhz + delta);
            refreshDraft();
        });
        // ±0.1 MHz is the contract, but crossing a 16 MHz band one step at a
        // time is unusable from the driver's seat; a long press jumps a whole
        // MHz (10 steps) without adding a keyboard to the car UI.
        view.setOnLongClickListener(v -> {
            draftKhz = normalise(draftKhz + delta * 10);
            refreshDraft();
            return true;
        });
        return view;
    }

    private TextView action(Context context, String text, int background,
            int foreground, boolean bold) {
        TextView view = Ui.label(context, 20, foreground, bold, text);
        view.setGravity(Gravity.CENTER);
        // The dialog is also used on the narrow portrait card; never let a
        // button wrap into the neighbouring "Убрать" control.
        view.setSingleLine(true);
        view.setEllipsize(TextUtils.TruncateAt.END);
        int ph = Ui.dp(context, 18);
        view.setPadding(ph, Ui.dp(context, 12), ph, Ui.dp(context, 12));
        view.setBackground(Ui.round(background, Ui.dp(context, 14),
                Ui.dp(context, 1), palette.line));
        return view;
    }

    /** One tappable "frequency · PS" line for the current and favourite stations. */
    private View presetRow(Context context, int freqKhz, String ps, String hint) {
        LinearLayout row = Ui.row(context);
        row.setGravity(Gravity.CENTER_VERTICAL);
        int ph = Ui.dp(context, 14);
        row.setPadding(ph, Ui.dp(context, 10), ph, Ui.dp(context, 10));
        row.setBackground(Ui.round(palette.soft, Ui.dp(context, 14),
                Ui.dp(context, 1), palette.line));
        TextView freq = Ui.label(context, 24, palette.ink, true,
                RadioController.formatFreq(band, freqKhz));
        freq.setMinWidth(Ui.dp(context, 96));
        row.addView(freq);
        TextView name = Ui.label(context, 19, ps == null || ps.isEmpty()
                ? palette.muted : palette.ink, false,
                ps == null || ps.isEmpty() ? (band == RadioController.BAND_AM
                        ? "кГц" : "МГц") : ps);
        name.setSingleLine(true);
        name.setEllipsize(TextUtils.TruncateAt.END);
        row.addView(name, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        if (hint != null) {
            TextView caption = Ui.label(context, 14, palette.muted, false, hint);
            caption.setSingleLine(true);
            row.addView(caption);
        }
        LinearLayout.LayoutParams params = Ui.matchW(ViewGroup.LayoutParams.WRAP_CONTENT);
        params.topMargin = Ui.dp(context, 6);
        row.setLayoutParams(params);
        row.setOnClickListener(v -> assign(freqKhz, ps));
        return row;
    }

    private void assign(int freqKhz, String ps) {
        if (freqKhz <= 0) {
            return;
        }
        int target = normalise(freqKhz);
        callback.onAssign(slot, target, ps);
        dismiss();
    }

    private void refreshDraft() {
        String unit = band == RadioController.BAND_AM ? " кГц" : " МГц";
        draftView.setText(RadioController.formatFreq(band, draftKhz) + unit);
    }

    private String nameOf(int freqKhz) {
        for (RadioController.Preset preset : favourites) {
            if (preset.freqKhz == freqKhz && !preset.ps.isEmpty()) {
                return preset.ps;
            }
        }
        return "";
    }

    private int minKhz() {
        return band == RadioController.BAND_AM ? 531 : 87500;
    }

    private int maxKhz() {
        return band == RadioController.BAND_AM ? 1710 : 108000;
    }

    /** Clamps to the band and snaps to its grid so ± never lands off-channel. */
    private int normalise(int freqKhz) {
        int clamped = Math.max(minKhz(), Math.min(maxKhz(), freqKhz));
        return Math.round(clamped / (float) stepKhz) * stepKhz;
    }
}
