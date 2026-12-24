package com.haval.launcher;

import android.Manifest;
import android.app.Activity;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

/**
 * Launcher settings: theme and accent, seat-heating autopilot, music access,
 * weather place, the adapter write override (the V35 packageName bypass) and
 * the steering-wheel shortcut and updates.
 */
public final class SettingsActivity extends Activity {

    private static final int REQUEST_LOCATION = 204;
    private static final int REQUEST_EXPORT = 206;
    private static final int REQUEST_IMPORT = 207;
    private static final int REQUEST_STORAGE = 208;

    private SplitCard splitCard;
    private ThemeStore themeStore;
    private ThemeStore.Palette palette;
    private GwmAdapter adapter;
    private LinearLayout container;
    private TextView updateStatus;
    private TextView updateCheck;
    private TextView updateInstall;
    private boolean waitingForInstallPermission;
    private final Handler wheelLearningHandler = new Handler(Looper.getMainLooper());
    private Runnable wheelLearningTimeout;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        themeStore = new ThemeStore(this);
        adapter = new GwmAdapter(this);
        palette = themeStore.resolve(null);
        rebuild();
    }

    private void rebuild() {
        cancelWheelLearning();
        ScrollView scroll = new ScrollView(this);
        scroll.setBackground(new Wallpaper(palette));
        container = Ui.column(this);
        int pad = Ui.dp(this, 20);
        container.setPadding(pad, pad, pad, pad);
        scroll.addView(container);

        LinearLayout header = Ui.row(this);
        TextView back = pill("‹ Назад");
        back.setOnClickListener(v -> finish());
        header.addView(back);
        header.addView(Ui.gap(this, Ui.dp(this, 14)));
        header.addView(Ui.label(this, 28, palette.ink, true, "Настройки лаунчера"));
        container.addView(header);
        container.addView(Ui.gap(this, Ui.dp(this, 16)));

        container.addView(updatesCard());
        container.addView(Ui.gap(this, Ui.dp(this, 14)));
        container.addView(themesCard());
        container.addView(Ui.gap(this, Ui.dp(this, 14)));
        splitCard = new SplitCard(this, palette);
        splitCard.refresh();
        container.addView(splitCard, Ui.matchW(Ui.dp(this, 220)));
        container.addView(Ui.gap(this, Ui.dp(this, 14)));
        if (android.os.Build.VERSION.SDK_INT == 28) {
            android.widget.Switch local = new android.widget.Switch(this);
            local.setText("Сплит для ГУ V35 · локальный ADB");
            local.setTextSize(16 * Ui.scale(this));
            local.setTextColor(palette.ink);
            local.setChecked(new SplitPair(this).localMode());
            local.setOnClickListener(v -> {
                boolean enable = local.isChecked();
                local.setChecked(!enable);
                if (!SplitPair.parked(this)) return;
                Runnable change = () -> {
                    SplitService.cancelPending();
                    new SplitPair(this).setLocalMode(enable);
                    local.setChecked(enable);
                    splitCard.refresh();
                };
                if (!enable) {
                    change.run();
                    return;
                }
                new android.app.AlertDialog.Builder(this).setTitle("Сплит для V35")
                        .setMessage("Для ГУ без штатного разделителя. Нужен уже разрешённый локальный "
                                + "ADB на 127.0.0.1:5555. Он используется для запуска выбранных окон "
                                + "и изменения их размера. Служба «Сплит» показывает ручку, пока открыта пара. "
                                + "Потяни её для изменения размера или нажми для обмена. При смене режима "
                                + "автозапуск выключится.")
                        .setNegativeButton("Отмена", null)
                        .setPositiveButton("Включить", (d, w) -> change.run()).show();
            });
            container.addView(local, Ui.matchW(Ui.dp(this, 48)));
            container.addView(Ui.gap(this, Ui.dp(this, 14)));
        }
        container.addView(autoHeatCard());
        container.addView(Ui.gap(this, Ui.dp(this, 14)));
        container.addView(notifyCard());
        container.addView(Ui.gap(this, Ui.dp(this, 14)));
        container.addView(screensaverCard());
        container.addView(Ui.gap(this, Ui.dp(this, 14)));
        container.addView(mediaCard());
        container.addView(Ui.gap(this, Ui.dp(this, 14)));
        container.addView(wheelCard());
        container.addView(Ui.gap(this, Ui.dp(this, 14)));
        container.addView(serviceCard());
        container.addView(Ui.gap(this, Ui.dp(this, 14)));
        container.addView(weatherCard());
        container.addView(Ui.gap(this, Ui.dp(this, 14)));
        container.addView(controlCard());
        container.addView(Ui.gap(this, Ui.dp(this, 14)));
        container.addView(systemCard());
        container.addView(Ui.gap(this, Ui.dp(this, 14)));
        container.addView(backupCard());
        setContentView(scroll);
    }

    private View updatesCard() {
        Updates updates = Car.get(this).updates;
        LinearLayout card = card();
        card.addView(Ui.label(this, 22, palette.ink, true, "Обновления"));
        card.addView(Ui.label(this, 15, palette.muted, false, "Версия " + updates.version()));
        card.addView(Ui.label(this, 15, palette.muted, false, "GitHub · " + Updates.REPOSITORY));
        updateStatus = Ui.label(this, 15, palette.ink, false, "");
        card.addView(updateStatus);
        updateCheck = rowButton("Проверить обновления", palette.ink);
        updateCheck.setOnClickListener(v -> updates.check(true));
        card.addView(updateCheck);
        updateInstall = rowButton("Скачать и установить", palette.accent);
        updateInstall.setOnClickListener(v -> installUpdate());
        card.addView(updateInstall);
        renderUpdate();
        return card;
    }

    private void renderUpdate() {
        Updates updates = Car.get(this).updates;
        updateStatus.setText(updates.status());
        updateCheck.setEnabled(!updates.busy());
        updateInstall.setVisibility(updates.canInstall() ? View.VISIBLE : View.GONE);
    }

    private void installUpdate() {
        Updates updates = Car.get(this).updates;
        Intent confirmation = updates.takeConfirmation();
        if (confirmation != null) {
            try {
                startActivity(confirmation);
            } catch (Exception failed) {
                updates.finish("Экран установки недоступен");
            }
            return;
        }
        if (!getPackageManager().canRequestPackageInstalls()) {
            try {
                waitingForInstallPermission = true;
                startActivity(new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                        Uri.parse("package:" + getPackageName())));
            } catch (Exception failed) {
                waitingForInstallPermission = false;
                Toast.makeText(this, "Android запретил установку из лаунчера", Toast.LENGTH_LONG).show();
            }
            return;
        }
        updates.install();
    }

    private void onUpdateChanged() {
        renderUpdate();
        if (Car.get(this).updates.busy() && Car.get(this).updates.canInstall()) {
            installUpdate();
        }
    }

    /** Seat-heating autopilot: on/off, threshold, levels and timing. */
    private View autoHeatCard() {
        final AutoHeat auto = Car.get(this).autoHeat;
        LinearLayout card = card();
        card.addView(Ui.label(this, 22, palette.ink, true, "Автоподогрев сидений"));
        card.addView(Ui.gap(this, Ui.dp(this, 6)));
        card.addView(Ui.label(this, 14, palette.muted, false,
                "При запуске машины, если снаружи холодно, сам включает подогрев. "
                        + "Если вы меняете уровень сами — кнопкой на экране или в машине — "
                        + "автоподогрев отключается до следующей поездки."));
        card.addView(Ui.gap(this, Ui.dp(this, 12)));

        TextView toggle = rowButton(auto.enabled() ? "Автоподогрев: ВКЛ" : "Автоподогрев: выкл",
                auto.enabled() ? palette.accent : palette.muted);
        toggle.setOnClickListener(v -> {
            auto.setEnabled(!auto.enabled());
            rebuild();
        });
        card.addView(toggle);
        if (!auto.enabled()) {
            return card;
        }
        card.addView(Ui.gap(this, Ui.dp(this, 10)));
        card.addView(stepper("Включать, если снаружи не выше", auto.threshold(), -20, 15, 1,
                v -> v + "°", v -> auto.setInt("threshold", v)));
        card.addView(stepper("Уровень при включении", auto.startLevel(), 1, 3, 1,
                String::valueOf, v -> auto.setInt("level", v)));
        card.addView(stepper("Снизить через", auto.stepMinutes(), 0, 60, 5,
                v -> v == 0 ? "не снижать" : v + " мин", v -> auto.setInt("step_min", v)));
        card.addView(stepper("…до уровня", auto.stepLevel(), 0, 2, 1,
                v -> v == 0 ? "выкл" : String.valueOf(v), v -> auto.setInt("step_level", v)));
        card.addView(stepper("Выключить через", auto.offMinutes(), 0, 120, 5,
                v -> v == 0 ? "не выключать" : v + " мин", v -> auto.setInt("off_min", v)));
        card.addView(Ui.gap(this, Ui.dp(this, 6)));
        TextView passenger = rowButton(auto.passengerToo()
                        ? "Пассажир тоже: ДА" : "Пассажир тоже: нет",
                auto.passengerToo() ? palette.accent : palette.muted);
        passenger.setOnClickListener(v -> {
            auto.setPassengerToo(!auto.passengerToo());
            rebuild();
        });
        card.addView(passenger);
        card.addView(Ui.gap(this, Ui.dp(this, 8)));
        String[] st = {"ждёт данных о температуре", "работает сейчас",
                "в этой поездке уже отработал / не нужен", "отключён вручную в этой поездке"};
        card.addView(Ui.label(this, 14, palette.muted, false, "Сейчас: " + st[auto.status()]));
        return card;
    }

    private interface IntFormat {
        String format(int value);
    }

    private interface IntSink {
        void accept(int value);
    }

    /** "Label        [−]  value  [+]" — big touch targets for use in the car. */
    private View stepper(String label, int value, final int min, final int max, final int step,
                         final IntFormat format, final IntSink sink) {
        LinearLayout row = Ui.row(this);
        row.addView(Ui.label(this, 17, palette.ink, false, label),
                new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        final int[] current = {value};
        final TextView valueView = Ui.label(this, 18, palette.ink, true, format.format(value));
        valueView.setGravity(Gravity.CENTER);
        valueView.setMinWidth(Ui.dp(this, 150));
        TextView minus = rowButtonSmall("−");
        TextView plus = rowButtonSmall("+");
        minus.setOnClickListener(v -> {
            current[0] = Math.max(min, current[0] - step);
            sink.accept(current[0]);
            valueView.setText(format.format(current[0]));
        });
        plus.setOnClickListener(v -> {
            current[0] = Math.min(max, current[0] + step);
            sink.accept(current[0]);
            valueView.setText(format.format(current[0]));
        });
        row.addView(minus);
        row.addView(valueView);
        row.addView(plus);
        LinearLayout.LayoutParams lp = Ui.matchW(ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = Ui.dp(this, 8);
        row.setLayoutParams(lp);
        return row;
    }

    private TextView rowButtonSmall(String label) {
        TextView view = Ui.label(this, 22, palette.ink, true, label);
        view.setGravity(Gravity.CENTER);
        view.setMinWidth(Ui.dp(this, 64));
        view.setPadding(0, Ui.dp(this, 10), 0, Ui.dp(this, 10));
        view.setBackground(Ui.round(palette.soft, Ui.dp(this, 14)));
        return view;
    }

    // ---- notifications -----------------------------------------------------

    /** Island over other apps and the start-of-trip summary. */
    private View notifyCard() {
        LinearLayout card = card();
        card.addView(Ui.label(this, 22, palette.ink, true, "Уведомления"));
        card.addView(Ui.gap(this, Ui.dp(this, 6)));
        card.addView(Ui.label(this, 14, palette.muted, false,
                "Островок показывается и поверх навигатора и других приложений, на 5 секунд, "
                        + "не перехватывая нажатия. Нужно разрешение «Поверх других приложений»."));
        card.addView(Ui.gap(this, Ui.dp(this, 10)));
        boolean on = IslandOverlay.enabled(this);
        boolean permitted = IslandOverlay.permitted(this);
        String label = !on ? "Поверх приложений: выкл"
                : permitted ? "Поверх приложений: ВКЛ" : "Поверх приложений: нужно разрешение";
        TextView toggle = rowButton(label, on && permitted ? palette.accent : palette.muted);
        toggle.setOnClickListener(v -> {
            if (on && !permitted) {
                requestOverlayPermission();
                return;
            }
            IslandOverlay.setEnabled(this, !on);
            if (!on && !IslandOverlay.permitted(this)) {
                requestOverlayPermission();
            }
            rebuild();
        });
        card.addView(toggle);
        card.addView(Ui.gap(this, Ui.dp(this, 8)));
        TextView test = rowButton("Проверить: пример через 5 с (переключитесь в навигатор)",
                palette.ink);
        test.setOnClickListener(v -> {
            final Car car = Car.get(this);
            car.mainHandler().postDelayed(() -> car.post(new Car.Event("test",
                    "Проверка островка", "Так уведомления выглядят поверх приложений",
                    Car.Event.INFO, false)), 5000);
            Toast.makeText(this, "Через 5 секунд", Toast.LENGTH_SHORT).show();
        });
        card.addView(test);
        card.addView(Ui.gap(this, Ui.dp(this, 8)));
        final CarHealth health = Car.get(this).health;
        TextView summary = rowButton(health.summaryEnabled()
                        ? "Сводка при запуске: ВКЛ" : "Сводка при запуске: выкл",
                health.summaryEnabled() ? palette.accent : palette.muted);
        summary.setOnClickListener(v -> {
            health.setSummaryEnabled(!health.summaryEnabled());
            rebuild();
        });
        card.addView(summary);
        card.addView(Ui.label(this, 13, palette.muted, false,
                "Через несколько секунд после запуска: «Шины в норме · запас 420 км · −8°»."));
        return card;
    }

    /** Parking screen: enable, idle timeout, and the debug/phone-test path. */
    private View screensaverCard() {
        LinearLayout card = card();
        card.addView(Ui.label(this, 22, palette.ink, true, "Экран стоянки"));
        card.addView(Ui.gap(this, Ui.dp(this, 6)));
        card.addView(Ui.label(this, 14, palette.muted, false,
                "Когда машина стоит, через заданное время экран сменяется крупными часами, "
                        + "погодой и температурой за бортом. Любое касание возвращает лаунчер, "
                        + "а начало движения закрывает заставку само. Ночью затемняется по "
                        + "датчику освещённости ГУ, если он присылает daynight.state, иначе по времени."));
        card.addView(Ui.gap(this, Ui.dp(this, 10)));

        final boolean enabled = ScreensaverConfig.enabled(this);
        TextView toggle = rowButton(enabled ? "Экран стоянки: ВКЛ" : "Экран стоянки: выкл",
                enabled ? palette.accent : palette.muted);
        toggle.setOnClickListener(v -> {
            ScreensaverConfig.setEnabled(this, !enabled);
            rebuild();
        });
        card.addView(toggle);
        if (!enabled) {
            return card;
        }

        card.addView(Ui.gap(this, Ui.dp(this, 10)));
        card.addView(stepper("Показывать через", ScreensaverConfig.timeoutMinutes(this),
                ScreensaverConfig.MIN_TIMEOUT_MIN, ScreensaverConfig.MAX_TIMEOUT_MIN, 1,
                v -> v + " мин", v -> ScreensaverConfig.setTimeoutMinutes(this, v)));
        card.addView(Ui.gap(this, Ui.dp(this, 8)));

        TextView preview = rowButton("Показать сейчас", palette.ink);
        preview.setOnClickListener(v -> startActivity(new Intent(this, HomeActivity.class)
                .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP)
                .putExtra(HomeActivity.EXTRA_SHOW_SCREENSAVER, true)));
        card.addView(preview);
        card.addView(Ui.gap(this, Ui.dp(this, 8)));

        final boolean debugParked = ScreensaverConfig.debugParked(this);
        TextView debug = rowButton(debugParked
                        ? "Проверка без машины: ВКЛ" : "Проверка без машины: выкл",
                debugParked ? palette.accent : palette.muted);
        debug.setOnClickListener(v -> {
            ScreensaverConfig.setDebugParked(this, !debugParked);
            rebuild();
        });
        card.addView(debug);
        card.addView(Ui.gap(this, Ui.dp(this, 6)));
        card.addView(Ui.label(this, 13, palette.muted, false,
                "Для проверки на телефоне или стенде без CAN: считать машину стоящей, "
                        + "даже если скорость ещё не пришла. Как только ГУ присылает скорость, "
                        + "она всегда важнее этой галочки."));
        return card;
    }

    private void requestOverlayPermission() {
        try {
            startActivity(new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                    Uri.parse("package:" + getPackageName())));
            Toast.makeText(this, "Разрешите «Поверх других приложений», затем вернитесь",
                    Toast.LENGTH_LONG).show();
        } catch (Exception failed) {
            Toast.makeText(this, "Без экрана разрешений: adb shell appops set "
                    + getPackageName() + " SYSTEM_ALERT_WINDOW allow", Toast.LENGTH_LONG).show();
        }
    }

    // ---- steering wheel ----------------------------------------------------

    private View wheelCard() {
        final WheelKeys wheel = Car.get(this).wheel;
        LinearLayout card = card();
        card.addView(Ui.label(this, 22, palette.ink, true, "Кнопки руля"));
        card.addView(Ui.gap(this, Ui.dp(this, 6)));
        card.addView(Ui.label(this, 14, palette.muted, false,
                "Когда играет Яндекс Музыка или другой плеер, кнопки «вперёд/назад» на руле "
                        + "листают его треки. Номера кнопок у прошивок разные — покажите их "
                        + "лаунчеру один раз: нажмите «Обучить» и сразу кнопку на руле."));
        card.addView(Ui.gap(this, Ui.dp(this, 10)));
        TextView toggle = rowButton(wheel.enabled() ? "Управление плеером: ВКЛ"
                : "Управление плеером: выкл", wheel.enabled() ? palette.accent : palette.muted);
        toggle.setOnClickListener(v -> {
            wheel.setEnabled(!wheel.enabled());
            rebuild();
        });
        card.addView(toggle);
        card.addView(Ui.gap(this, Ui.dp(this, 8)));
        card.addView(learnButton(wheel, "«Вперёд»", wheel.button(true), id -> wheel.setButton(true, id)));
        card.addView(Ui.gap(this, Ui.dp(this, 8)));
        card.addView(learnButton(wheel, "«Назад»", wheel.button(false), id -> wheel.setButton(false, id)));
        card.addView(Ui.gap(this, Ui.dp(this, 8)));
        card.addView(learnButton(wheel, "Открыть или свернуть лаунчер (одно нажатие)",
                wheel.homeButton(), wheel::setHomeButton));
        if (wheel.homeButton() >= 0) {
            TextView clear = rowButton("Сбросить кнопку открытия", palette.muted);
            clear.setOnClickListener(v -> {
                wheel.setHomeButton(-1);
                rebuild();
            });
            card.addView(clear);
        }
        card.addView(Ui.gap(this, Ui.dp(this, 6)));
        int last = wheel.lastButton();
        card.addView(Ui.label(this, 13, palette.muted, false, last < 0
                ? "Нажатий кнопок руля пока не было"
                : "Последняя нажатая кнопка руля: " + last));
        return card;
    }

    private View learnButton(WheelKeys wheel, String label, int id,
                             java.util.function.IntConsumer save) {
        TextView button = rowButton(label + " · " + (id < 0 ? "обучить" : "кнопка " + id),
                id < 0 ? palette.ink : palette.accent);
        button.setOnClickListener(v -> {
            if (wheelLearningTimeout != null) {
                cancelWheelLearning();
                rebuild();
                return;
            }
            button.setText("Нажмите кнопку на руле…");
            wheelLearningTimeout = () -> {
                cancelWheelLearning();
                Toast.makeText(this, "Головное устройство не передало нажатие",
                        Toast.LENGTH_LONG).show();
                rebuild();
            };
            wheelLearningHandler.postDelayed(wheelLearningTimeout, 15_000L);
            wheel.learn(pressed -> {
                cancelWheelLearning();
                save.accept(pressed);
                rebuild();
            });
        });
        return button;
    }

    private void cancelWheelLearning() {
        if (wheelLearningTimeout != null) {
            wheelLearningHandler.removeCallbacks(wheelLearningTimeout);
            wheelLearningTimeout = null;
            Car.get(this).wheel.learn(null);
        }
    }

    // ---- service -----------------------------------------------------------

    private View serviceCard() {
        final CarHealth health = Car.get(this).health;
        LinearLayout card = card();
        card.addView(Ui.label(this, 22, palette.ink, true, "Обслуживание"));
        card.addView(Ui.gap(this, Ui.dp(this, 6)));
        float odo = Car.get(this).car.state().odometerKm;
        card.addView(Ui.label(this, 14, palette.muted, false,
                "Напомнит о ТО за 1000 км и о сезонной смене шин по температуре, которую "
                        + "видела машина. Медленную потерю давления в шине и слабеющий АКБ "
                        + "лаунчер отслеживает сам — подробности в журнале поездок."));
        card.addView(Ui.gap(this, Ui.dp(this, 10)));
        int at = health.serviceAtKm();
        String left = at <= 0 || Float.isNaN(odo) ? ""
                : " (" + (at - Math.round(odo) >= 0 ? "через " + (at - Math.round(odo))
                : "просрочено на " + (Math.round(odo) - at)) + " км)";
        card.addView(Ui.label(this, 17, palette.ink, true,
                "Следующее ТО: " + (at <= 0 ? "не задано" : at + " км" + left)));
        card.addView(Ui.gap(this, Ui.dp(this, 6)));
        if (at > 0) {
            // Set once by "ТО пройдено"; the stepper then fine-tunes it (0 = off).
            card.addView(stepper("ТО на пробеге", at, 0, 999_000, 500,
                    v -> v == 0 ? "выкл" : v + " км", health::setServiceAtKm));
        }
        card.addView(stepper("Интервал ТО", health.serviceIntervalKm(), 5000, 30000, 1000,
                v -> v + " км", health::setServiceIntervalKm));
        TextView done = rowButton("ТО пройдено сейчас", palette.ink);
        done.setOnClickListener(v -> {
            if (health.markServiceDone()) {
                Toast.makeText(this, "Следующее ТО — через " + health.serviceIntervalKm() + " км",
                        Toast.LENGTH_SHORT).show();
            } else {
                Toast.makeText(this, "Пробег ещё неизвестен", Toast.LENGTH_SHORT).show();
            }
            rebuild();
        });
        card.addView(done);
        card.addView(Ui.gap(this, Ui.dp(this, 12)));
        card.addView(Ui.label(this, 17, palette.ink, true, "Сейчас стоит резина"));
        card.addView(Ui.gap(this, Ui.dp(this, 6)));
        LinearLayout tyres = Ui.row(this);
        String cur = health.tyres();
        tyres.addView(tyreChip(health, CarHealth.TYRES_WINTER, "Зимняя", cur), Ui.weightW(1f));
        tyres.addView(Ui.gap(this, Ui.dp(this, 8)));
        tyres.addView(tyreChip(health, CarHealth.TYRES_SUMMER, "Летняя", cur), Ui.weightW(1f));
        tyres.addView(Ui.gap(this, Ui.dp(this, 8)));
        tyres.addView(tyreChip(health, "", "Не напоминать", cur), Ui.weightW(1f));
        card.addView(tyres, Ui.matchW(ViewGroup.LayoutParams.WRAP_CONTENT));
        return card;
    }

    private View tyreChip(final CarHealth health, final String kind, String label, String current) {
        boolean on = kind.equals(current);
        TextView chip = Ui.label(this, 16, on ? palette.accent : palette.ink, true, label);
        chip.setGravity(Gravity.CENTER);
        chip.setPadding(0, Ui.dp(this, 12), 0, Ui.dp(this, 12));
        chip.setBackground(Ui.round(palette.soft, Ui.dp(this, 14), Ui.dp(this, on ? 2 : 1),
                on ? palette.accent : palette.line));
        chip.setOnClickListener(v -> {
            health.setTyres(kind);
            rebuild();
        });
        return chip;
    }

    // ---- backup ------------------------------------------------------------

    private View backupCard() {
        LinearLayout card = card();
        card.addView(Ui.label(this, 22, palette.ink, true, "Резервная копия"));
        card.addView(Ui.gap(this, Ui.dp(this, 6)));
        card.addView(Ui.label(this, 14, palette.muted, false,
                "Все настройки (темы, раскладка, док, автоподогрев, маршруты) и журналы — "
                        + "в один файл, например на флешку. После прошивки или сброса ГУ "
                        + "восстанавливается за минуту. Без выбора файлов на ГУ — папка "
                        + "Download/" + Backup.DIR + "."));
        card.addView(Ui.gap(this, Ui.dp(this, 10)));
        TextView save = rowButton("Сохранить в файл", palette.ink);
        save.setOnClickListener(v -> exportBackup());
        card.addView(save);
        card.addView(Ui.gap(this, Ui.dp(this, 8)));
        TextView load = rowButton("Восстановить из файла", palette.ink);
        load.setOnClickListener(v -> importBackup());
        card.addView(load);
        return card;
    }

    private boolean hasPicker(Intent intent) {
        return intent.resolveActivity(getPackageManager()) != null;
    }

    private boolean needStoragePermission() {
        if (android.os.Build.VERSION.SDK_INT >= 29
                || checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE)
                == PackageManager.PERMISSION_GRANTED) {
            return false;
        }
        requestPermissions(new String[] {Manifest.permission.WRITE_EXTERNAL_STORAGE,
                Manifest.permission.READ_EXTERNAL_STORAGE}, REQUEST_STORAGE);
        return true;
    }

    private void exportBackup() {
        Intent pick = new Intent(Intent.ACTION_CREATE_DOCUMENT)
                .addCategory(Intent.CATEGORY_OPENABLE)
                .setType("application/json")
                .putExtra(Intent.EXTRA_TITLE, Backup.fileName());
        if (hasPicker(pick)) {
            try {
                startActivityForResult(pick, REQUEST_EXPORT);
                return;
            } catch (Exception noPicker) {
                // fall through to Download/
            }
        }
        if (needStoragePermission()) {
            return;
        }
        try {
            String where = Backup.writeToDownloads(this, Backup.fileName(), Backup.export(this));
            Toast.makeText(this, "Сохранено: " + where, Toast.LENGTH_LONG).show();
        } catch (Exception failed) {
            Toast.makeText(this, "Не удалось сохранить: " + failed.getMessage(),
                    Toast.LENGTH_LONG).show();
        }
    }

    private void importBackup() {
        Intent pick = new Intent(Intent.ACTION_OPEN_DOCUMENT)
                .addCategory(Intent.CATEGORY_OPENABLE)
                .setType("*/*");
        if (hasPicker(pick)) {
            try {
                startActivityForResult(pick, REQUEST_IMPORT);
                return;
            } catch (Exception noPicker) {
                // fall through to Download/
            }
        }
        if (needStoragePermission()) {
            return;
        }
        try {
            String text = Backup.readNewestFromDownloads(this);
            if (text == null) {
                Toast.makeText(this, "В Download/" + Backup.DIR + " нет копий",
                        Toast.LENGTH_LONG).show();
                return;
            }
            confirmRestore(text);
        } catch (Exception failed) {
            Toast.makeText(this, "Не удалось прочитать: " + failed.getMessage(),
                    Toast.LENGTH_LONG).show();
        }
    }

    private void confirmRestore(final String text) {
        new android.app.AlertDialog.Builder(this)
                .setTitle("Восстановить настройки?")
                .setMessage("Текущие настройки и журналы будут заменены данными из копии. "
                        + "Лаунчер перезапустится.")
                .setPositiveButton("Восстановить", (d, w) -> {
                    try {
                        Backup.restore(this, text);
                    } catch (Exception failed) {
                        Toast.makeText(this, "Ошибка: " + failed.getMessage(),
                                Toast.LENGTH_LONG).show();
                        return;
                    }
                    restartApp();
                })
                .setNegativeButton("Отмена", null)
                .show();
    }

    /** The singleton holds the old settings in memory: start over in a fresh process. */
    private void restartApp() {
        Intent home = new Intent(this, HomeActivity.class)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK);
        startActivity(home);
        new Handler(Looper.getMainLooper()).postDelayed(
                () -> android.os.Process.killProcess(android.os.Process.myPid()), 400);
    }

    /** Access to other players' sessions (notification listener). */
    private View mediaCard() {
        LinearLayout card = card();
        card.addView(Ui.label(this, 22, palette.ink, true, "Музыка из других приложений"));
        card.addView(Ui.gap(this, Ui.dp(this, 6)));
        boolean access = Car.get(this).media.hasAccess();
        card.addView(Ui.label(this, 14, palette.muted, false,
                "Чтобы карточка «Радио и музыка» показывала трек и управляла плеером "
                        + "(Яндекс Музыка, VK и др.), Android требует доступ к уведомлениям. "
                        + "Сами уведомления не читаются. Без экрана настроек на ГУ: "
                        + "adb shell cmd notification allow_listener "
                        + "com.haval.launcher/.MediaListener"));
        card.addView(Ui.gap(this, Ui.dp(this, 10)));
        TextView btn = rowButton(access ? "Доступ к плеерам: разрешён" : "Разрешить доступ к плеерам",
                access ? palette.accent : palette.ink);
        btn.setOnClickListener(v -> {
            try {
                startActivity(new Intent("android.settings.ACTION_NOTIFICATION_LISTENER_SETTINGS"));
            } catch (Exception failed) {
                Toast.makeText(this, "На этом ГУ нет экрана доступа — используйте adb-команду",
                        Toast.LENGTH_LONG).show();
            }
        });
        card.addView(btn);
        return card;
    }

    private View weatherCard() {
        LinearLayout card = card();
        card.addView(Ui.label(this, 22, palette.ink, true, "Погода"));
        card.addView(Ui.gap(this, Ui.dp(this, 8)));

        String manual = WeatherService.manualCityLabel(this);
        card.addView(Ui.label(this, 13, palette.muted, false, manual != null
                ? "Город задан вручную: " + manual
                : "Город определяется автоматически (GPS ГУ, иначе по IP)"));
        card.addView(Ui.gap(this, Ui.dp(this, 10)));

        LinearLayout row = Ui.row(this);
        final EditText input = new EditText(this);
        input.setHint("Название города");
        input.setHintTextColor(palette.muted);
        input.setTextColor(palette.ink);
        input.setSingleLine(true);
        input.setBackground(Ui.round(palette.soft, Ui.dp(this, 14)));
        int ph = Ui.dp(this, 14);
        input.setPadding(ph, Ui.dp(this, 10), ph, Ui.dp(this, 10));
        if (manual != null) {
            input.setText(manual);
        }
        row.addView(input, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        row.addView(Ui.gap(this, Ui.dp(this, 8)));
        TextView find = rowButton("Найти", palette.ink);
        find.setOnClickListener(v -> geocodeAndSet(input.getText().toString().trim()));
        row.addView(find, Ui.wrap());
        card.addView(row, Ui.matchW(ViewGroup.LayoutParams.WRAP_CONTENT));
        card.addView(Ui.gap(this, Ui.dp(this, 8)));

        TextView auto = rowButton("Определять автоматически", palette.ink);
        auto.setOnClickListener(v -> {
            WeatherService.setManualCity(this, null);
            Toast.makeText(this, "Снова авто: GPS ГУ, иначе IP", Toast.LENGTH_SHORT).show();
            rebuild();
        });
        card.addView(auto);
        card.addView(Ui.gap(this, Ui.dp(this, 8)));

        boolean hasLocationPermission =
                checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION)
                        == PackageManager.PERMISSION_GRANTED
                || checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION)
                        == PackageManager.PERMISSION_GRANTED;
        TextView perm = rowButton(hasLocationPermission
                ? "Доступ к геопозиции ГУ: разрешён" : "Разрешить геопозицию ГУ",
                hasLocationPermission ? palette.accent : palette.ink);
        perm.setOnClickListener(v -> requestPermissions(new String[]{
                Manifest.permission.ACCESS_FINE_LOCATION,
                Manifest.permission.ACCESS_COARSE_LOCATION}, REQUEST_LOCATION));
        card.addView(perm);
        card.addView(Ui.gap(this, Ui.dp(this, 6)));
        card.addView(Ui.label(this, 13, palette.muted, false,
                "Без доступа к геопозиции и без города вручную погода определяется по IP "
                        + "(может быть неточной на мобильном интернете)."));
        return card;
    }

    private void geocodeAndSet(final String query) {
        if (query.isEmpty()) {
            Toast.makeText(this, "Введите название города", Toast.LENGTH_SHORT).show();
            return;
        }
        Toast.makeText(this, "Ищу «" + query + "»…", Toast.LENGTH_SHORT).show();
        final Handler main = new Handler(Looper.getMainLooper());
        new Thread(() -> {
            final WeatherService.GeocodeResult result = WeatherService.geocodeCity(query);
            main.post(() -> {
                if (isFinishing()) {
                    return;
                }
                if (result == null) {
                    Toast.makeText(this, "Город не найден", Toast.LENGTH_SHORT).show();
                    return;
                }
                WeatherService.setManualCity(this, result);
                Toast.makeText(this, "Готово: " + result.place, Toast.LENGTH_SHORT).show();
                rebuild();
            });
        }).start();
    }

    private View themesCard() {
        LinearLayout card = card();
        card.addView(Ui.label(this, 22, palette.ink, true, "Темы"));
        card.addView(Ui.gap(this, Ui.dp(this, 10)));

        LinearLayout rowA = Ui.row(this);
        addThemeChip(rowA, ThemeStore.AUTO, "Авто");
        for (String id : ThemeStore.THEMES.keySet()) {
            if (rowA.getChildCount() >= 4) {
                break;
            }
            addThemeChip(rowA, id, ThemeStore.THEMES.get(id).name);
        }
        card.addView(rowA);
        card.addView(Ui.gap(this, Ui.dp(this, 8)));

        LinearLayout rowB = Ui.row(this);
        int shown = 0;
        for (String id : ThemeStore.THEMES.keySet()) {
            shown++;
            if (shown <= 3) {
                continue;
            }
            addThemeChip(rowB, id, ThemeStore.THEMES.get(id).name);
        }
        card.addView(rowB);

        card.addView(Ui.gap(this, Ui.dp(this, 14)));
        card.addView(Ui.label(this, 15, palette.muted, false, "Акцент"));
        card.addView(Ui.gap(this, Ui.dp(this, 8)));
        LinearLayout accents = Ui.row(this);
        int[] swatches = {0, 0x5ab0ff, 0x46d6b4, 0xff9a4d, 0xffffff};
        String[] names = {"Тема", "Синий", "Бирюза", "Оранж", "Белый"};
        for (int i = 0; i < swatches.length; i++) {
            addAccentChip(accents, swatches[i], names[i]);
        }
        card.addView(accents);
        return card;
    }

    private void addThemeChip(LinearLayout parent, final String id, String name) {
        boolean selected = id.equals(themeStore.selectedId());
        TextView chip = Ui.label(this, 16, selected ? palette.ink : palette.muted, true, name);
        chip.setGravity(Gravity.CENTER);
        int ph = Ui.dp(this, 10);
        chip.setPadding(ph, Ui.dp(this, 14), ph, Ui.dp(this, 14));
        int bg = selected ? palette.soft : palette.card;
        int ring = selected ? palette.accent : palette.line;
        chip.setBackground(Ui.round(bg, Ui.dp(this, 14), Ui.dp(this, 2), ring));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        lp.rightMargin = Ui.dp(this, 8);
        chip.setLayoutParams(lp);
        chip.setOnClickListener(v -> {
            themeStore.setSelected(id);
            palette = themeStore.resolve(null);
            rebuild();
        });
        parent.addView(chip);
    }

    private void addAccentChip(LinearLayout parent, final int rgb, String name) {
        TextView chip = new TextView(this);
        int size = Ui.dp(this, 48);
        chip.setWidth(size);
        chip.setHeight(size);
        boolean isTheme = rgb == 0;
        int color = isTheme ? palette.soft : (0xFF000000 | rgb);
        boolean selected = isTheme
                ? themeStore.accentOverride() == 0
                : themeStore.accentOverride() == (0xFF000000 | rgb);
        chip.setBackground(Ui.round(color, Ui.dp(this, 14),
                Ui.dp(this, 3), selected ? palette.ink : palette.line));
        LinearLayout.LayoutParams lp = Ui.wrap();
        lp.rightMargin = Ui.dp(this, 8);
        chip.setLayoutParams(lp);
        chip.setOnClickListener(v -> {
            if (isTheme) {
                themeStore.clearAccentOverride();
            } else {
                themeStore.setAccentOverride(0xFF000000 | rgb);
            }
            palette = themeStore.resolve(null);
            rebuild();
        });
        parent.addView(chip);
    }

    private View controlCard() {
        LinearLayout card = card();
        card.addView(Ui.label(this, 22, palette.ink, true, "Управление машиной"));
        card.addView(Ui.gap(this, Ui.dp(this, 8)));

        final boolean override = adapter.isWriteOverrideEnabled();
        final TextView toggle = rowButton(override
                ? "Обход записи setData: ВКЛ" : "Обход записи setData: выкл",
                override ? palette.accent : palette.muted);
        toggle.setOnClickListener(v -> {
            adapter.setWriteOverrideEnabled(!adapter.isWriteOverrideEnabled());
            rebuild();
        });
        card.addView(toggle);
        card.addView(Ui.gap(this, Ui.dp(this, 8)));
        card.addView(Ui.label(this, 13, palette.muted, false,
                "Запись подогревов и радио через packageName (как в RadioBridge). "
                        + "Выкл — только чтение."));
        card.addView(Ui.gap(this, Ui.dp(this, 12)));


        return card;
    }

    private View systemCard() {
        LinearLayout card = card();
        card.addView(Ui.label(this, 22, palette.ink, true, "Система"));
        card.addView(Ui.gap(this, Ui.dp(this, 8)));

        TextView system = rowButton("Настройки Android", palette.ink);
        system.setOnClickListener(v -> safeSystemSettings());
        card.addView(system);
        card.addView(Ui.gap(this, Ui.dp(this, 8)));
        TextView adb = rowButton("Локальная ADB-консоль", palette.ink);
        adb.setOnClickListener(v -> startActivity(new Intent(this, LocalAdbActivity.class)));
        card.addView(adb);
        return card;
    }

    private void safeSystemSettings() {
        try {
            startActivity(new Intent(Settings.ACTION_SETTINGS));
        } catch (Exception failed) {
            Toast.makeText(this, "Нет доступа к настройкам", Toast.LENGTH_SHORT).show();
        }
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions,
                                           int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode == REQUEST_LOCATION) {
            boolean granted = false;
            for (int result : grantResults) {
                if (result == PackageManager.PERMISSION_GRANTED) {
                    granted = true;
                    break;
                }
            }
            Toast.makeText(this, granted ? "Доступ разрешён" : "Доступ не дан",
                    Toast.LENGTH_SHORT).show();
            rebuild();
        } else if (requestCode == REQUEST_STORAGE) {
            Toast.makeText(this, "Нажмите кнопку ещё раз", Toast.LENGTH_SHORT).show();
        }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (splitCard != null && splitCard.result(requestCode, resultCode, data)) return;
        if (resultCode != RESULT_OK || data == null || data.getData() == null) {
            return;
        }
        Uri uri = data.getData();
        try {
            if (requestCode == REQUEST_EXPORT) {
                Backup.writeUri(this, uri, Backup.export(this));
                Toast.makeText(this, "Резервная копия сохранена", Toast.LENGTH_SHORT).show();
            } else if (requestCode == REQUEST_IMPORT) {
                confirmRestore(Backup.readUri(this, uri));
            }
        } catch (Exception failed) {
            Toast.makeText(this, "Ошибка: " + failed.getMessage(), Toast.LENGTH_LONG).show();
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        splitCard.refresh();
        Car.get(this).updates.listen(this::onUpdateChanged);
        if (waitingForInstallPermission) {
            waitingForInstallPermission = false;
            if (getPackageManager().canRequestPackageInstalls()) {
                installUpdate();
            }
        }
        Car.get(this).media.refresh();
    }

    @Override
    protected void onPause() {
        if (wheelLearningTimeout != null) {
            rebuild();
        }
        Car.get(this).updates.listen(null);
        super.onPause();
    }

    private LinearLayout card() {
        LinearLayout card = Ui.column(this);
        card.setBackground(Ui.surface(this, palette, 22));
        int pad = Ui.dp(this, 20);
        card.setPadding(pad, Ui.dp(this, 18), pad, Ui.dp(this, 18));
        card.setLayoutParams(Ui.matchW(ViewGroup.LayoutParams.WRAP_CONTENT));
        return card;
    }

    private TextView rowButton(String label, int color) {
        TextView view = Ui.label(this, 17, color, true, label);
        int ph = Ui.dp(this, 16);
        view.setPadding(ph, Ui.dp(this, 14), ph, Ui.dp(this, 14));
        view.setBackground(Ui.round(palette.soft, Ui.dp(this, 14)));
        view.setLayoutParams(Ui.matchW(ViewGroup.LayoutParams.WRAP_CONTENT));
        return view;
    }

    private TextView pill(String label) {
        TextView view = Ui.label(this, 15, palette.ink, true, label);
        int ph = Ui.dp(this, 16);
        view.setPadding(ph, Ui.dp(this, 8), ph, Ui.dp(this, 8));
        view.setBackground(Ui.round(palette.soft, Ui.dp(this, 999)));
        return view;
    }
}
