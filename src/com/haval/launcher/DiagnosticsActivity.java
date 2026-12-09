package com.haval.launcher;

import android.app.Activity;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;

/**
 * Raw topic viewer. The adapter's topic names and array shapes can differ
 * between firmware builds, so this screen reads every topic the home screen
 * wants once a second and prints {@code id = value}. It is the first thing to
 * check on a new head unit before trusting the decoded widgets.
 */
public final class DiagnosticsActivity extends Activity {

    /** Runtime write request: only Android 9 and older need it (MediaStore covers 10+). */
    private static final int REQUEST_WRITE_STORAGE = 0x1d1a6;

    private final Handler handler = new Handler(Looper.getMainLooper());
    private GwmAdapter adapter;
    private TextView output;
    private TextView saveStatus;
    private boolean reportSaving;

    private final Runnable refresh = new Runnable() {
        @Override
        public void run() {
            update();
            handler.postDelayed(this, 1000L);
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        float density = getResources().getDisplayMetrics().density;
        adapter = new GwmAdapter(this);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(Color.parseColor("#07090c"));
        int pad = Math.round(18 * density);
        root.setPadding(pad, pad, pad, pad);

        TextView title = new TextView(this);
        title.setText("Диагностика топиков gwm_adapter");
        title.setTextColor(Color.parseColor("#eef2f6"));
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 22);
        title.setTypeface(title.getTypeface(), android.graphics.Typeface.BOLD);
        root.addView(title);

        // The report button sits between the title and the topic list: always
        // visible, never over it. The list keeps its weight-1 scroll area.
        TextView saveButton = new TextView(this);
        saveButton.setText("Сохранить логи");
        saveButton.setTextColor(Color.WHITE);
        saveButton.setTextSize(TypedValue.COMPLEX_UNIT_SP, 17);
        saveButton.setTypeface(saveButton.getTypeface(), android.graphics.Typeface.BOLD);
        saveButton.setGravity(Gravity.CENTER);
        saveButton.setPadding(0, Math.round(12 * density), 0, Math.round(12 * density));
        GradientDrawable buttonBackground = new GradientDrawable();
        buttonBackground.setColor(Color.parseColor("#1f7a4d"));
        buttonBackground.setCornerRadius(Math.round(12 * density));
        saveButton.setBackground(buttonBackground);
        saveButton.setOnClickListener(v -> saveReport(false));
        LinearLayout.LayoutParams saveParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        saveParams.topMargin = Math.round(12 * density);
        LinearLayout actions = new LinearLayout(this);
        saveParams.width = 0;
        saveParams.weight = 1f;
        actions.addView(saveButton, saveParams);
        android.widget.Button markButton = new android.widget.Button(this);
        markButton.setText("Начать замер");
        markButton.setOnClickListener(v -> {
            VehicleDiagnostics.markStart(Car.get(this));
            android.widget.Toast.makeText(this, "Начало замера отмечено", android.widget.Toast.LENGTH_SHORT).show();
        });
        LinearLayout.LayoutParams markParams = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        markParams.topMargin = saveParams.topMargin;
        actions.addView(markButton, markParams);
        root.addView(actions);

        saveStatus = new TextView(this);
        saveStatus.setTextColor(Color.parseColor("#b8f5d0"));
        saveStatus.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        saveStatus.setPadding(0, Math.round(6 * density), 0, 0);
        saveStatus.setVisibility(View.GONE);
        root.addView(saveStatus, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        ScrollView scroll = new ScrollView(this);
        output = new TextView(this);
        output.setTextColor(Color.parseColor("#9fd3ff"));
        output.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        output.setTypeface(android.graphics.Typeface.MONOSPACE);
        output.setPadding(0, Math.round(12 * density), 0, 0);
        scroll.addView(output);
        root.addView(scroll, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        setContentView(root);
    }

    @Override
    protected void onStart() {
        super.onStart();
        handler.post(refresh);
    }

    @Override
    protected void onStop() {
        super.onStop();
        handler.removeCallbacks(refresh);
    }

    private static final List<String> ALL_IDS = buildIds();

    private static List<String> buildIds() {
        List<String> ids = new ArrayList<String>(CarRepository.TOPICS);
        ids.addAll(RadioController.TOPICS);
        ids.addAll(SeatHeatController.TOPICS);
        ids.add(WheelKeys.TOPIC);
        ids.addAll(VehicleDiagnostics.EXTRA_TOPICS);
        return ids;
    }

    private void update() {
        List<String> ids = ALL_IDS;
        Map<String, String> values = adapter.read(ids);
        StringBuilder builder = new StringBuilder();
        builder.append(adapter.isBinderAlive() ? "binder: alive\n" : "binder: NOT found\n");
        builder.append("Стопы приборки: ").append(Car.get(this).clusterLamps.status()).append("\n\n");
        for (String id : ids) {
            String value = values.get(id);
            builder.append(id).append("\n  = ")
                    .append(value == null ? "—" : value).append("\n\n");
        }
        output.setText(builder.toString());
    }

    /**
     * Builds and writes the report off the UI thread (binder read + logcat).
     * Storage permission is only requested on Android 9 and older; Android 10+
     * writes through MediaStore with no permission at all.
     */
    private void saveReport(boolean permissionAlreadyHandled) {
        if (reportSaving) {
            return;
        }
        if (!permissionAlreadyHandled
                && Build.VERSION.SDK_INT <= Build.VERSION_CODES.P
                && checkSelfPermission(android.Manifest.permission.WRITE_EXTERNAL_STORAGE)
                != android.content.pm.PackageManager.PERMISSION_GRANTED) {
            requestPermissions(
                    new String[]{android.Manifest.permission.WRITE_EXTERNAL_STORAGE},
                    REQUEST_WRITE_STORAGE);
            return;
        }
        reportSaving = true;
        showStatus("Сохраняю отчёт…", false);
        new Thread(new Runnable() {
            @Override
            public void run() {
                String path = null;
                Throwable failure = null;
                try {
                    String report = DiagReport.build(DiagnosticsActivity.this, adapter, ALL_IDS);
                    path = DiagReport.write(DiagnosticsActivity.this, report);
                } catch (Throwable reportFailed) {
                    failure = reportFailed;
                }
                final String savedPath = path;
                final Throwable saveFailure = failure;
                runOnUiThread(new Runnable() {
                    @Override
                    public void run() {
                        reportSaving = false;
                        if (savedPath != null) {
                            EventJournal.record("диагностика", "отчёт сохранён: " + savedPath);
                            showStatus("Отчёт сохранён:\n" + savedPath, false);
                            Toast.makeText(DiagnosticsActivity.this,
                                    "Отчёт сохранён:\n" + savedPath, Toast.LENGTH_LONG).show();
                        } else {
                            String reason = saveFailure == null
                                    ? "неизвестная ошибка"
                                    : (saveFailure.getMessage() == null
                                    ? saveFailure.getClass().getSimpleName()
                                    : saveFailure.getMessage());
                            EventJournal.record("диагностика",
                                    "ошибка сохранения отчёта: " + reason);
                            showStatus("Не удалось сохранить отчёт: " + reason, true);
                            Toast.makeText(DiagnosticsActivity.this,
                                    "Не удалось сохранить отчёт: " + reason,
                                    Toast.LENGTH_LONG).show();
                        }
                    }
                });
            }
        }, "diag-report").start();
    }

    private void showStatus(String text, boolean warning) {
        if (saveStatus == null) {
            return;
        }
        saveStatus.setText(text);
        saveStatus.setTextColor(Color.parseColor(warning ? "#ffb4a2" : "#b8f5d0"));
        saveStatus.setVisibility(View.VISIBLE);
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions,
                                           int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode != REQUEST_WRITE_STORAGE) {
            return;
        }
        boolean granted = grantResults.length > 0
                && grantResults[0] == android.content.pm.PackageManager.PERMISSION_GRANTED;
        if (granted) {
            saveReport(true);
        } else {
            // Denied: DiagReport still writes to the app's external dir, so the
            // user gets a file instead of a dead button.
            showStatus("Нет доступа к Download — сохраню в папку приложения", true);
            saveReport(true);
        }
    }
}
