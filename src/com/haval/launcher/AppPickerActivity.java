package com.haval.launcher;

import android.app.Activity;
import android.content.ComponentName;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.os.Bundle;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.BaseAdapter;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.TextView;

import java.util.List;

/**
 * Picks an installed app to add to the dock. Lists every launchable activity
 * (label-sorted, this launcher excluded) with its real icon, and returns the
 * chosen {@code package}/{@code class} to {@link HomeActivity}.
 */
public final class AppPickerActivity extends Activity {

    public static final String EXTRA_PKG = "pkg";
    static final String EXTRA_SIDE = "split_side";
    static final String EXTRA_EXCLUDE = "exclude_pkg";
    public static final String EXTRA_CLS = "cls";

    private float density;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        density = getResources().getDisplayMetrics().density;

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(Color.parseColor("#07090c"));
        int pad = dp(18);
        root.setPadding(pad, pad, pad, pad);

        TextView title = new TextView(this);
        String side = getIntent().getStringExtra(EXTRA_SIDE);
        title.setText(side == null ? "Добавить приложение" : side);
        title.setTextColor(Color.parseColor("#eef2f6"));
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 24);
        title.setTypeface(title.getTypeface(), android.graphics.Typeface.BOLD);
        title.setPadding(0, 0, 0, dp(12));
        root.addView(title);

        ListView list = new ListView(this);
        list.setDivider(null);
        final List<DockStore.Entry> apps = new DockStore(this).installedLaunchable();
        String exclude = getIntent().getStringExtra(EXTRA_EXCLUDE);
        if (exclude != null) apps.removeIf(entry -> entry.pkg.equals(exclude));
        TextView empty = Ui.label(this, 17, Color.WHITE, false, "Других доступных приложений нет");
        empty.setGravity(Gravity.CENTER);
        root.addView(empty, Ui.matchW(ViewGroup.LayoutParams.WRAP_CONTENT));
        list.setEmptyView(empty);
        list.setAdapter(new AppAdapter(apps));
        list.setOnItemClickListener((parent, view, position, id) -> {
            DockStore.Entry entry = apps.get(position);
            Intent result = new Intent();
            result.putExtra(EXTRA_PKG, entry.pkg);
            result.putExtra(EXTRA_CLS, entry.cls);
            setResult(RESULT_OK, result);
            finish();
        });
        root.addView(list, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        setContentView(root);
    }

    private final class AppAdapter extends BaseAdapter {
        private final List<DockStore.Entry> apps;
        private final PackageManager pm = getPackageManager();

        AppAdapter(List<DockStore.Entry> apps) {
            this.apps = apps;
        }

        @Override
        public int getCount() {
            return apps.size();
        }

        @Override
        public Object getItem(int position) {
            return apps.get(position);
        }

        @Override
        public long getItemId(int position) {
            return position;
        }

        @Override
        public View getView(int position, View convertView, ViewGroup parent) {
            DockStore.Entry entry = apps.get(position);
            LinearLayout row = new LinearLayout(AppPickerActivity.this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(dp(10), dp(12), dp(10), dp(12));

            ImageView icon = new ImageView(AppPickerActivity.this);
            try {
                icon.setImageDrawable(pm.getActivityIcon(new ComponentName(entry.pkg, entry.cls)));
            } catch (Exception ignored) {
                // Leave empty if the icon cannot be loaded.
            }
            LinearLayout.LayoutParams iconParams = new LinearLayout.LayoutParams(dp(48), dp(48));
            iconParams.rightMargin = dp(16);
            row.addView(icon, iconParams);

            TextView label = new TextView(AppPickerActivity.this);
            label.setTextColor(Color.parseColor("#eef2f6"));
            label.setTextSize(TypedValue.COMPLEX_UNIT_SP, 18);
            try {
                label.setText(pm.getActivityInfo(new ComponentName(entry.pkg, entry.cls), 0)
                        .loadLabel(pm));
            } catch (Exception missing) {
                label.setText(entry.pkg);
            }
            row.addView(label);
            return row;
        }
    }

    private int dp(float value) {
        return Math.round(value * density);
    }
}
