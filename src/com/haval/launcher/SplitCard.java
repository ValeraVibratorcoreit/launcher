package com.haval.launcher;

import android.app.Activity;
import android.content.ComponentName;
import android.content.Intent;
import android.graphics.Color;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.ViewGroup;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

/** Both Home and Settings use the same picker, validation and preference state. */
final class SplitCard extends LinearLayout {
    private static final int PICK_FIRST = 311, PICK_SECOND = 312;
    private final Activity owner;
    private final ThemeStore.Palette palette;
    private final ImageView[] icons = new ImageView[2];
    private final TextView[] names = new TextView[2];
    private final Switch auto;
    private final TextView launch, exit;
    private final ImageView swap;

    SplitCard(Activity owner, ThemeStore.Palette palette) {
        super(owner);
        this.owner = owner;
        this.palette = palette;
        setOrientation(VERTICAL);
        setBackground(Ui.surface(owner, palette, 25));
        setPadding(dp(16), dp(12), dp(16), dp(12));
        LinearLayout top = Ui.row(owner);
        top.addView(Ui.badge(owner, R.drawable.ic_split, 0xff5856d6));
        top.addView(Ui.gap(owner, dp(8)));
        top.addView(Ui.label(owner, 19, palette.ink, true, "Сплит"), Ui.weightW(1));
        auto = new Switch(owner);
        auto.setText("При старте");
        auto.setSwitchPadding(dp(7));
        auto.setTextSize(13 * Ui.scale(owner));
        auto.setTextColor(palette.muted);
        auto.setOnClickListener(v -> {
            SplitPair pair = new SplitPair(owner);
            if (SplitPair.parked(owner)) {
                if (auto.isChecked() && android.os.Build.VERSION.SDK_INT < 32 && !SplitService.available()) {
                    SplitLaunchActivity.requestService(owner);
                } else {
                    pair.setAutomatic(auto.isChecked());
                }
            }
            refresh();
        });
        top.addView(auto, Ui.wrap());
        exit = Ui.label(owner, 14, palette.accent, true, "Выйти из сплита");
        exit.setGravity(Gravity.CENTER);
        exit.setOnClickListener(v -> SplitLaunchActivity.exit(owner));
        top.addView(exit, new LayoutParams(dp(145), dp(36)));
        addView(top, Ui.matchW(dp(36)));

        LinearLayout pair = Ui.row(owner);
        pair.setPadding(0, dp(8), 0, dp(10));
        for (int side = 0; side < 2; side++) {
            final int index = side;
            LinearLayout slot = Ui.column(owner);
            slot.setGravity(Gravity.CENTER);
            slot.setBackground(Ui.round(palette.soft, dp(17)));
            slot.setOnClickListener(v -> pick(index));
            ImageView image = new ImageView(owner);
            icons[side] = image;
            slot.addView(image, new LayoutParams(dp(42), dp(42)));
            slot.addView(Ui.gap(owner, dp(4)));
            TextView name = Ui.text(owner, 15, palette.ink, true);
            name.setGravity(Gravity.CENTER);
            name.setSingleLine(true);
            name.setPadding(dp(6), 0, dp(6), 0);
            name.setEllipsize(TextUtils.TruncateAt.END);
            names[side] = name;
            slot.addView(name, Ui.matchW(ViewGroup.LayoutParams.WRAP_CONTENT));
            pair.addView(slot, Ui.weight(1));
        }
        swap = Ui.icon(owner, R.drawable.ic_swap, palette.accent, 48);
        swap.setPadding(dp(10), dp(10), dp(10), dp(10));
        swap.setContentDescription("Поменять приложения местами");
        swap.setOnClickListener(v -> {
            if (!SplitPair.parked(owner)) return;
            new SplitPair(owner).swap();
            refresh();
        });
        pair.addView(swap, 1);
        addView(pair, Ui.weightV(1));

        launch = Ui.text(owner, 17, palette.light ? Color.WHITE : palette.bg, true);
        launch.setGravity(Gravity.CENTER);
        launch.setBackground(Ui.round(palette.accent, dp(16)));
        launch.setOnClickListener(v -> {
            SplitPair current = new SplitPair(owner);
            if (!current.ready()) pick(current.apps[0] == null ? 0 : 1);
            else SplitLaunchActivity.open(owner, false);
        });
        addView(launch, Ui.matchW(dp(45)));
    }

    private int dp(int size) { return Ui.dp(owner, size); }

    private String sideName(int i) {
        if (Ui.isPortrait(owner)) return i == 0 ? "Сверху" : "Снизу";
        return i == 0 ? "Слева" : "Справа";
    }

    void refresh() {
        SplitPair pair = new SplitPair(owner);
        for (int i = 0; i < 2; i++) {
            if (pair.apps[i] != null) {
                icons[i].clearColorFilter();
                icons[i].setImageDrawable(pair.apps[i].loadIcon(owner.getPackageManager()));
                names[i].setText(pair.apps[i].loadLabel(owner.getPackageManager()));
            } else {
                icons[i].setImageResource(R.drawable.ic_split);
                icons[i].setColorFilter(palette.accent);
                names[i].setText(pair.components[i] == null ? sideName(i) : "Заменить");
            }
            ((LinearLayout) icons[i].getParent()).setContentDescription(
                    sideName(i) + " · выбрать приложение · " + names[i].getText());
        }
        boolean ready = pair.ready();
        boolean active = android.os.Build.VERSION.SDK_INT < 32 && owner.isInMultiWindowMode();
        exit.setVisibility(active ? VISIBLE : GONE);
        auto.setVisibility(active ? GONE : VISIBLE);
        auto.setChecked(pair.automatic());
        auto.setEnabled(ready || auto.isChecked());
        swap.setEnabled(ready);
        swap.setAlpha(ready ? 1f : .4f);
        swap.setRotation(Ui.isPortrait(owner) ? 90 : 0);
        launch.setText(ready ? "Запуск" : "Выбрать приложение");
    }

    private void pick(int index) {
        if (!SplitPair.parked(owner)) return;
        SplitPair pair = new SplitPair(owner);
        Intent picker = new Intent(owner, AppPickerActivity.class)
                .putExtra(AppPickerActivity.EXTRA_SIDE, "Сплит · " + sideName(index));
        if (pair.apps[1-index] != null) {
            picker.putExtra(AppPickerActivity.EXTRA_EXCLUDE, pair.apps[1-index].packageName);
        }
        HomeFocusGuard.suppressBriefly();
        owner.startActivityForResult(picker, index == 0 ? PICK_FIRST : PICK_SECOND);
    }

    boolean result(int request, int code, Intent data) {
        if (request != PICK_FIRST && request != PICK_SECOND) return false;
        if (code == Activity.RESULT_OK && data != null && SplitPair.parked(owner)) {
            String pkg = data.getStringExtra(AppPickerActivity.EXTRA_PKG);
            String cls = data.getStringExtra(AppPickerActivity.EXTRA_CLS);
            if (pkg == null || cls == null || !new SplitPair(owner).choose(
                    request == PICK_FIRST ? 0 : 1, new ComponentName(pkg, cls))) {
                Toast.makeText(owner, "Выбери другое доступное приложение", Toast.LENGTH_SHORT).show();
            }
        }
        refresh();
        return true;
    }
}
