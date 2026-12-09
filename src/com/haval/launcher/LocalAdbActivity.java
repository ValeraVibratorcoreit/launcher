package com.haval.launcher;

import android.app.Activity;
import android.content.SharedPreferences;
import android.graphics.Typeface;
import android.os.Bundle;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.io.IOException;
import java.net.Socket;

public final class LocalAdbActivity extends Activity {
    static final String HISTORY_PREFS = "local_adb_history";
    private static final String TRANSCRIPT = "transcript";
    private static final int MAX_HISTORY_CHARS = 256 * 1024;

    private Socket activeSocket;
    private SharedPreferences history;
    private TextView output;
    private ScrollView scroll;
    private final SharedPreferences.OnSharedPreferenceChangeListener historyChanged =
            (preferences, key) -> showHistory();

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        int padding = Ui.dp(this, 16);
        root.setPadding(padding, padding, padding, padding);

        TextView title = new TextView(this);
        title.setText("Локальная ADB-консоль · 127.0.0.1:5555");
        title.setTextSize(20);
        root.addView(title);

        EditText command = new EditText(this);
        command.setHint("Команда оболочки, например id");
        command.setSingleLine(true);
        root.addView(command);

        LinearLayout actions = new LinearLayout(this);
        Button run = new Button(this);
        run.setText("Выполнить");
        actions.addView(run);
        Button cancel = new Button(this);
        cancel.setText("Отключить");
        cancel.setEnabled(false);
        actions.addView(cancel);
        root.addView(actions);

        TextView status = new TextView(this);
        root.addView(status);
        output = new TextView(this);
        output.setTypeface(Typeface.MONOSPACE);
        output.setTextIsSelectable(true);
        scroll = new ScrollView(this);
        scroll.addView(output);
        root.addView(scroll, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1));
        setContentView(root);
        history = getSharedPreferences(HISTORY_PREFS, MODE_PRIVATE);

        cancel.setOnClickListener(v -> closeSocket());
        run.setOnClickListener(v -> {
            String text = command.getText().toString().trim();
            if (text.isEmpty() || activeSocket != null) {
                return;
            }
            Socket socket = new Socket();
            activeSocket = socket;
            run.setEnabled(false);
            cancel.setEnabled(true);
            status.setText("ADB выполняет команду. При первом подключении подтверди ключ на ГУ.");
            output.append("$ " + text + "\n");
            scroll.post(() -> scroll.fullScroll(View.FOCUS_DOWN));
            command.selectAll();
            new Thread(() -> {
                String result;
                try (Socket connection = socket) {
                    result = LocalAdb.run(connection, text);
                    if (result.isEmpty()) {
                        result = "Вывода нет";
                    }
                } catch (Exception failed) {
                    result = "ADB: " + failed.getClass().getSimpleName() + " · " + failed.getMessage();
                }
                String displayed = result;
                runOnUiThread(() -> {
                    appendResult(text, displayed);
                    if (isDestroyed() || activeSocket != socket) {
                        return;
                    }
                    activeSocket = null;
                    status.setText("");
                    run.setEnabled(true);
                    cancel.setEnabled(false);
                });
            }, "local-adb").start();
        });
    }

    @Override
    protected void onStart() {
        super.onStart();
        history.registerOnSharedPreferenceChangeListener(historyChanged);
        showHistory();
    }

    @Override
    protected void onStop() {
        history.unregisterOnSharedPreferenceChangeListener(historyChanged);
        super.onStop();
    }

    private void appendResult(String command, String result) {
        String transcript = history.getString(TRANSCRIPT, "");
        String entry = "$ " + command + "\n" + result + "\n\n";
        if (entry.length() > MAX_HISTORY_CHARS) {
            entry = entry.substring(0, MAX_HISTORY_CHARS - 3) + "…\n\n";
        }
        int overflow = transcript.length() + entry.length() - MAX_HISTORY_CHARS;
        if (overflow > 0) {
            int boundary = transcript.indexOf('\n', overflow - 1);
            transcript = boundary < 0 ? "" : transcript.substring(boundary + 1);
        }
        history.edit().putString(TRANSCRIPT, transcript + entry).apply();
    }

    private void showHistory() {
        output.setText(history.getString(TRANSCRIPT, ""));
        scroll.post(() -> scroll.fullScroll(View.FOCUS_DOWN));
    }

    private void closeSocket() {
        if (activeSocket != null) {
            try {
                activeSocket.close();
            } catch (IOException ignored) {
            }
        }
    }

    @Override
    protected void onDestroy() {
        closeSocket();
        super.onDestroy();
    }
}
