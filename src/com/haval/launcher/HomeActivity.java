package com.haval.launcher;

import android.app.Activity;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.os.SystemClock;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/**
 * Home screen, sized to be read from the driver's seat without leaning in.
 *
 * <ul>
 *   <li>Header: driver's seat heat at the left edge, clock, temperatures,
 *       editor / settings / diagnostics, passenger's seat heat at the right edge.</li>
 *   <li>Cards on an editable grid ({@link BoardLayout}): vehicle, radio &amp;
 *       music, weather, trip. "✎ Экран" opens the layout editor.</li>
 *   <li>The notification island ({@link IslandView}) for alerts and events
 *       from {@link Car}; its place and size are part of the layout.</li>
 *   <li>The editable app dock.</li>
 * </ul>
 * Car data comes from the process-wide {@link Car}; colours from the active
 * {@link ThemeStore.Palette}; the screen rebuilds when the theme changes.
 */
public final class HomeActivity extends Activity
        implements CarRepository.Listener, RadioController.Listener,
        SeatHeatController.Listener, WeatherService.Listener, MediaHub.Listener,
        Car.EventListener, BoardLayout.Listener {

    private static final int REQUEST_ADD_APP = 101;

    /** Testing path: {@code adb shell am start -n com.haval.launcher/.HomeActivity --ez show_screensaver true}. */
    static final String EXTRA_SHOW_SCREENSAVER = "show_screensaver";
    static final String EXTRA_SCREENSAVER_TIMEOUT_MIN = "screensaver_timeout_min";
    static final String EXTRA_SCREENSAVER_DEBUG_PARKED = "screensaver_debug_parked";
    static final String EXTRA_SCREENSAVER_ENABLED = "screensaver_enabled";

    // Phone-only visual overrides (no gwm_adapter there). Persisted by
    // CarVisualDebug; real car values always take precedence.
    static final String EXTRA_DEBUG_LOW_BEAM = "debug_low_beam";
    static final String EXTRA_DEBUG_HIGH_BEAM = "debug_high_beam";
    static final String EXTRA_DEBUG_LEFT_TURN = "debug_left_turn";
    static final String EXTRA_DEBUG_RIGHT_TURN = "debug_right_turn";
    static final String EXTRA_DEBUG_HAZARD = "debug_hazard";
    static final String EXTRA_DEBUG_DRIVE_MODE = "debug_drive_mode";
    /** Open the four doors / force the unlocked padlock for screenshots. */
    static final String EXTRA_DEBUG_DOORS_OPEN = "debug_doors_open";
    static final String EXTRA_DEBUG_DOOR_UNLOCKED = "debug_door_unlocked";
    static final String EXTRA_DEBUG_CLEAR = "debug_clear";
    /** adb: open the stats screen (optionally with demo rows) without exporting it. */
    static final String EXTRA_OPEN_STATS = "open_stats";
    static final String EXTRA_OPEN_STATS_DEMO = "open_stats_demo";
    static final String EXTRA_STATS_TAB = "stats_tab";

    private static final String STATE_SCREENSAVER_VISIBLE = "screensaver_visible";
    private static final String STATE_PARKED_SINCE = "parked_since";

    private static final int HEAT = Color.parseColor("#ff9a4d");
    private static final int WARN = Color.parseColor("#ff5a5a");

    private ThemeStore themeStore;
    private ThemeStore.Palette palette;
    private String appliedThemeSig = "";

    private Car car;
    private WeatherService weather;
    private DockStore dockStore;
    private LayoutStore layoutStore;
    private boolean editMode;

    private int bg, cardColor, soft, line, ink, muted, accent;

    private final Handler clock = new Handler(Looper.getMainLooper());
    private FrameLayout frame;
    private BoardLayout board;
    private IslandView island;
    private final Runnable clusterLightChange = () -> applyLightState(car.car.state());
    private View dockView;
    private LinearLayout editorBar;
    private LinearLayout hiddenChips;
    private TextView islandSizeView;
    private LayoutStore.Layout snapshot;
    private boolean layoutEditing;

    private TextView clockView, dateView, tempOutsideView, tempInsideView;
    private CarPanelView carPanel;
    private final TextView[] tyrePressure = new TextView[4];
    private final TextView[] tyreSub = new TextView[4];
    private TextView driveModeView;
    private TextView batteryView, coolantView, odoView;
    private FuelTankView fuelTank;
    private TextView fuelTankPctView;
    private TextView tripDistView, tripTimeView, tripSpeedView, tripFuelView, fuelLabelView;

    // Drive-mode card (the CAR card keeps its read-only badge).
    private TextView driveCurrentView;
    private final List<TextView> driveModeChips = new ArrayList<TextView>();
    private final List<Integer> driveModeIds = new ArrayList<Integer>();
    // Cheap invalidation guard: car topics arrive every second.
    private int lastShownDriveMode = Integer.MIN_VALUE;

    // Radio / music card.
    private LinearLayout radioPane, mediaPane, sourceRow;
    private TextView srcRadioChip, srcMediaChip;
    private boolean showMedia;
    private boolean lastTrackPlaying;
    private TextView radioNameView, radioWaveView, radioRtView, radioBandView;
    private RadioScaleView radioScale;
    private MediaButton radioPlayBtn;
    private ImageView wheelHeatButton;
    private int requestedWheelHeat = -1;
    private final Runnable wheelHeatTimeout = () -> {
        if (requestedWheelHeat < 0) {
            return;
        }
        EventJournal.record("климат", "обогрев руля: ГУ не подтвердило состояние");
        requestedWheelHeat = -1;
        island.show("Обогрев руля", "ГУ не подтвердило переключение. Удержи значок для климата",
                WARN, null);
    };
    private ImageView doorLockBadge;
    private MediaButton mediaPlayBtn;
    private RadioPresets radioPresets;
    private final LinearLayout[] presetRows = new LinearLayout[2];
    private String presetSig = "";
    private ImageView mediaArt;
    private TextView mediaTitle, mediaArtist, mediaApp;

    private TextView weatherTempView, weatherDescView, weatherPlaceView, weatherGlyphView;
    private LinearLayout dockRow;
    private final List<Runnable> seatBinders = new ArrayList<Runnable>();

    // Parking screen ("заставка на стоянке").
    private ScreensaverView screensaverView;
    private boolean screensaverVisible;
    private long parkedSinceMs = -1L;
    private WeatherService.WeatherData lastWeather;

    // Survives an orientation recreation even though the manifest marks the
    // HOME activity stateNotNeeded and the saved bundle may not be delivered.
    private static boolean restoreScreensaverOnCreate;
    private static long restoreParkedSinceMs = -1L;
    /** One "start" line per process even if the activity is recreated. */
    private static boolean journalStartRecorded;

    private final Runnable clockTick = new Runnable() {
        @Override
        public void run() {
            updateClock();
            evaluateParking();
            clock.postDelayed(this, 10_000L);
        }
    };

    private boolean uiBroken;
    /** Previous window focus, so a loss caused by the vendor bar can be detected. */
    private boolean hadWindowFocus;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        CrashLog.install(this);
        if (!journalStartRecorded) {
            journalStartRecorded = true;
            EventJournal.record("лаунчер", "старт HomeActivity");
        }
        themeStore = new ThemeStore(this);
        car = Car.get(this);
        weather = new WeatherService(this);
        dockStore = new DockStore(this);
        layoutStore = new LayoutStore(this, Ui.isPortrait(this));
        radioPresets = new RadioPresets(this);
        applyPalette();
        try {
            setContentView(buildRoot());
            updateClock();
            bindSeats();
        } catch (Throwable buildFailed) {
            uiBroken = true;
            CrashLog.record(this, "HomeActivity.buildRoot", buildFailed);
            setContentView(buildCrashScreen(buildFailed));
        }
        restoreScreensaver(savedInstanceState);
        handleScreensaverIntent(getIntent());
        handleVisualDebugIntent(getIntent());
        handleStatsIntent(getIntent());
        maybeRequestLocationPermission();
        hideStatusBarShade();
    }

    @Override
    public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        if (hasFocus) {
            hideStatusBarShade();
        } else if (hadWindowFocus) {
            // The vendor Split bar / a system window took focus. During the
            // post-ignition window only, try once to take it back.
            scheduleFocusRestore("смена фокуса");
        }
        hadWindowFocus = hasFocus;
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (!uiBroken) {
            HomeLauncher.setResumed(this, true);
        }
    }

    @Override
    protected void onPause() {
        clock.removeCallbacks(wheelHeatTimeout);
        requestedWheelHeat = -1;
        HomeLauncher.setResumed(this, false);
        super.onPause();
        if (isChangingConfigurations() || !hadWindowFocus || uiBroken) {
            return;
        }
        PowerManager power = (PowerManager) getSystemService(POWER_SERVICE);
        if (power != null && !power.isInteractive()) {
            // Ignition off / screen off: never wake the unit back up.
            HomeFocusGuard.disarm();
            return;
        }
        scheduleFocusRestore("пауза");
    }

    /**
     * One bounded retry, 1.2 s later: Split starts its system bar late, and the
     * bar may disappear before the retry. Two attempts maximum
     * ({@link HomeFocusGuard}); if the activity already has focus the runnable
     * does nothing. User touches and our own screen changes suppress it.
     */
    private void scheduleFocusRestore(final String why) {
        if (!HomeFocusGuard.inWindow() || HomeFocusGuard.suppressed()) {
            return;
        }
        clock.postDelayed(() -> {
            if (isFinishing() || uiBroken || hasWindowFocus()) {
                return;
            }
            PowerManager power = (PowerManager) getSystemService(POWER_SERVICE);
            if (power != null && !power.isInteractive()) {
                HomeFocusGuard.disarm();
                return;
            }
            if (!HomeFocusGuard.beginAttempt()) {
                return;
            }
            EventJournal.record("лаунчер", "возврат на передний план: " + why);
            // Re-assert immersive mode and ask the window for focus; then the
            // same startActivity path as the steering-wheel shortcut.
            hideStatusBarShade();
            getWindow().getDecorView().requestFocus();
            HomeLauncher.launchNow(this, "фокус: " + why);
        }, 1_200L);
    }

    @Override
    public boolean dispatchTouchEvent(MotionEvent event) {
        if (event.getActionMasked() == MotionEvent.ACTION_DOWN) {
            // A tap means the person is using the screen: do not pull it back.
            HomeFocusGuard.suppressBriefly();
        }
        return super.dispatchTouchEvent(event);
    }

    @Override
    protected void onUserLeaveHint() {
        // Home/Recents/app-switch: a deliberate user departure. Never fight it.
        HomeFocusGuard.suppress(10_000L);
        super.onUserLeaveHint();
    }

    /** Immersive-sticky: the shade can be peeked but never stays over the launcher. */
    private void hideStatusBarShade() {
        getWindow().getDecorView().setSystemUiVisibility(
                View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                        | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                        | View.SYSTEM_UI_FLAG_FULLSCREEN
                        | View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY);
    }

    /** Asks for location once, so weather can use the head unit's GPS. Never nags. */
    private void maybeRequestLocationPermission() {
        SharedPreferences prefs = getSharedPreferences("weather_perm", MODE_PRIVATE);
        if (prefs.getBoolean("asked", false)) {
            return;
        }
        prefs.edit().putBoolean("asked", true).apply();
        boolean granted = checkSelfPermission(android.Manifest.permission.ACCESS_COARSE_LOCATION)
                == PackageManager.PERMISSION_GRANTED;
        if (!granted) {
            requestPermissions(new String[]{
                    android.Manifest.permission.ACCESS_FINE_LOCATION,
                    android.Manifest.permission.ACCESS_COARSE_LOCATION}, 501);
        }
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions,
                                           int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
    }

    /** Last-resort screen: never leave the home app looking blank — show what broke. */
    private View buildCrashScreen(Throwable error) {
        LinearLayout root = Ui.column(this);
        root.setBackgroundColor(Color.parseColor("#1a0e0e"));
        int pad = dp(20);
        root.setPadding(pad, pad, pad, pad);
        root.addView(Ui.label(this, 22, Color.parseColor("#ff8a7a"), true,
                "Лаунчер не смог построить главный экран"));
        root.addView(Ui.gap(this, dp(12)));
        java.io.StringWriter sw = new java.io.StringWriter();
        error.printStackTrace(new java.io.PrintWriter(sw));
        android.widget.ScrollView scroll = new android.widget.ScrollView(this);
        TextView trace = Ui.label(this, 13, Color.parseColor("#f0d9d4"), false, sw.toString());
        trace.setTypeface(android.graphics.Typeface.MONOSPACE);
        scroll.addView(trace);
        root.addView(scroll, Ui.weightV(1f));
        root.addView(Ui.gap(this, dp(12)));
        TextView retry = Ui.label(this, 18, Color.WHITE, true, "Перезапустить");
        int ph = dp(18);
        retry.setPadding(ph, dp(12), ph, dp(12));
        retry.setBackground(Ui.round(Color.parseColor("#3a1f1f"), dp(14)));
        retry.setGravity(Gravity.CENTER);
        retry.setOnClickListener(v -> recreate());
        root.addView(retry);
        return root;
    }

    private void applyPalette() {
        palette = themeStore.resolve(car.car.state());
        bg = palette.bg;
        cardColor = palette.card;
        soft = palette.soft;
        line = palette.line;
        ink = palette.ink;
        muted = palette.muted;
        accent = palette.accent;
        appliedThemeSig = themeStore.selectedId() + "/" + themeStore.accentOverride();
    }

    @Override
    protected void onStart() {
        super.onStart();
        if (uiBroken) {
            return;
        }
        String sig = themeStore.selectedId() + "/" + themeStore.accentOverride();
        if (!sig.equals(appliedThemeSig)) {
            recreate();
            return;
        }
        clock.post(clockTick);
        WheelKeyService.sync(this, car.wheel.homeButton());
        // Each subsystem attaches independently: a bug in one must never take
        // the whole home screen down with it.
        startSafely("car", () -> car.car.addListener(this));
        startSafely("cluster lamps", () -> car.clusterLamps.addListener(clusterLightChange));
        startSafely("radio", () -> car.radio.addListener(this));
        startSafely("seats", () -> car.seats.addListener(this));
        startSafely("media", () -> car.media.addListener(this));
        startSafely("events", () -> car.addEventListener(this));
        startSafely("weather", () -> weather.start(this));
        startSafely("dock", this::renderDock);
        startSafely("screensaver", this::evaluateParking);
    }

    private void startSafely(String what, Runnable action) {
        try {
            action.run();
        } catch (Throwable failed) {
            CrashLog.record(this, "HomeActivity.onStart/" + what, failed);
        }
    }

    @Override
    protected void onStop() {
        super.onStop();
        if (uiBroken) {
            return;
        }
        if (layoutEditing) {
            exitEditor(true);
        }
        // The parking screen belongs to the visible home screen. On a rotation
        // it is recreated from the saved state instead (isChangingConfigurations).
        if (isChangingConfigurations()) {
            restoreScreensaverOnCreate = screensaverVisible;
            restoreParkedSinceMs = parkedSinceMs;
        } else {
            restoreScreensaverOnCreate = false;
            restoreParkedSinceMs = -1L;
            hideScreensaverNow();
            parkedSinceMs = -1L;
        }
        clock.removeCallbacks(clockTick);
        startSafely("car.stop", () -> car.car.removeListener(this));
        car.clusterLamps.removeListener(clusterLightChange);
        startSafely("radio.stop", () -> car.radio.removeListener(this));
        startSafely("seats.stop", () -> car.seats.removeListener(this));
        startSafely("media.stop", () -> car.media.removeListener(this));
        startSafely("events.stop", () -> car.removeEventListener(this));
        startSafely("weather.stop", weather::stop);
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        handleScreensaverIntent(intent);
        handleVisualDebugIntent(intent);
        handleStatsIntent(intent);
        renderDock();
    }

    @Override
    protected void onSaveInstanceState(Bundle outState) {
        super.onSaveInstanceState(outState);
        outState.putBoolean(STATE_SCREENSAVER_VISIBLE, screensaverVisible);
        outState.putLong(STATE_PARKED_SINCE, parkedSinceMs);
    }

    @Override
    protected void onDestroy() {
        if (isFinishing()) {
            EventJournal.record("лаунчер", "остановка HomeActivity");
        }
        hideScreensaverNow();
        super.onDestroy();
    }

    @Override
    public void onBackPressed() {
        if (layoutEditing) {
            exitEditor(false);
        }
        // A launcher does not exit on Back.
    }

    // ---- parking screen (заставка на стоянке) ------------------------------

    private void restoreScreensaver(Bundle savedInstanceState) {
        boolean restore = restoreScreensaverOnCreate;
        long since = restoreParkedSinceMs;
        restoreScreensaverOnCreate = false;
        restoreParkedSinceMs = -1L;
        if (savedInstanceState != null) {
            if (savedInstanceState.getLong(STATE_PARKED_SINCE, -1L) >= 0L) {
                since = savedInstanceState.getLong(STATE_PARKED_SINCE, -1L);
            }
            restore = restore || savedInstanceState.getBoolean(STATE_SCREENSAVER_VISIBLE, false);
        }
        parkedSinceMs = since;
        if (restore) {
            showScreensaver();
        }
    }

    /**
     * Debug/testing entry points, also used by Settings → «Показать сейчас».
     * Extras are consumed so a re-delivered intent or a rotation cannot force
     * the screen up again.
     */
    private void handleScreensaverIntent(Intent intent) {
        if (intent == null) {
            return;
        }
        int timeout = intent.getIntExtra(EXTRA_SCREENSAVER_TIMEOUT_MIN, -1);
        if (timeout > 0) {
            ScreensaverConfig.setTimeoutMinutes(this, timeout);
        }
        if (intent.hasExtra(EXTRA_SCREENSAVER_DEBUG_PARKED)) {
            ScreensaverConfig.setDebugParked(this,
                    intent.getBooleanExtra(EXTRA_SCREENSAVER_DEBUG_PARKED, false));
        }
        if (intent.hasExtra(EXTRA_SCREENSAVER_ENABLED)) {
            ScreensaverConfig.setEnabled(this,
                    intent.getBooleanExtra(EXTRA_SCREENSAVER_ENABLED, true));
        }
        boolean force = intent.getBooleanExtra(EXTRA_SHOW_SCREENSAVER, false);
        intent.removeExtra(EXTRA_SHOW_SCREENSAVER);
        intent.removeExtra(EXTRA_SCREENSAVER_TIMEOUT_MIN);
        intent.removeExtra(EXTRA_SCREENSAVER_DEBUG_PARKED);
        intent.removeExtra(EXTRA_SCREENSAVER_ENABLED);
        if (force) {
            parkedSinceMs = SystemClock.elapsedRealtime();
            showScreensaver();
        }
    }

    /**
     * Persists the phone-testing overrides, then re-renders the affected cards
     * from the same shared state. Extras are consumed so a re-delivered intent
     * cannot silently re-apply a value that was cleared later.
     */
    private void handleVisualDebugIntent(Intent intent) {
        if (intent == null) {
            return;
        }
        if (intent.getBooleanExtra(EXTRA_DEBUG_CLEAR, false)) {
            CarVisualDebug.clear(this);
        }
        if (intent.hasExtra(EXTRA_DEBUG_LOW_BEAM)) {
            CarVisualDebug.setLowBeam(this, intent.getBooleanExtra(EXTRA_DEBUG_LOW_BEAM, false));
        }
        if (intent.hasExtra(EXTRA_DEBUG_HIGH_BEAM)) {
            CarVisualDebug.setHighBeam(this, intent.getBooleanExtra(EXTRA_DEBUG_HIGH_BEAM, false));
        }
        if (intent.hasExtra(EXTRA_DEBUG_LEFT_TURN)) {
            CarVisualDebug.setLeftTurn(this, intent.getBooleanExtra(EXTRA_DEBUG_LEFT_TURN, false));
        }
        if (intent.hasExtra(EXTRA_DEBUG_RIGHT_TURN)) {
            CarVisualDebug.setRightTurn(this, intent.getBooleanExtra(EXTRA_DEBUG_RIGHT_TURN, false));
        }
        if (intent.hasExtra(EXTRA_DEBUG_HAZARD)) {
            CarVisualDebug.setHazard(this, intent.getBooleanExtra(EXTRA_DEBUG_HAZARD, false));
        }
        if (intent.hasExtra(EXTRA_DEBUG_DRIVE_MODE)) {
            CarVisualDebug.setDriveMode(this, intent.getIntExtra(EXTRA_DEBUG_DRIVE_MODE, -1));
        }
        if (intent.hasExtra(EXTRA_DEBUG_DOORS_OPEN)) {
            CarVisualDebug.setDoorsOpen(this,
                    intent.getBooleanExtra(EXTRA_DEBUG_DOORS_OPEN, false));
        }
        if (intent.hasExtra(EXTRA_DEBUG_DOOR_UNLOCKED)) {
            CarVisualDebug.setDoorUnlocked(this,
                    intent.getBooleanExtra(EXTRA_DEBUG_DOOR_UNLOCKED, false));
        }
        intent.removeExtra(EXTRA_DEBUG_LOW_BEAM);
        intent.removeExtra(EXTRA_DEBUG_HIGH_BEAM);
        intent.removeExtra(EXTRA_DEBUG_LEFT_TURN);
        intent.removeExtra(EXTRA_DEBUG_RIGHT_TURN);
        intent.removeExtra(EXTRA_DEBUG_HAZARD);
        intent.removeExtra(EXTRA_DEBUG_DRIVE_MODE);
        intent.removeExtra(EXTRA_DEBUG_DOORS_OPEN);
        intent.removeExtra(EXTRA_DEBUG_DOOR_UNLOCKED);
        intent.removeExtra(EXTRA_DEBUG_CLEAR);
        if (car != null && !uiBroken) {
            runOnUiThread(() -> guarded("applyCarDebug", () -> applyCar(car.car.state())));
        }
    }

    /**
     * Phone/adb route to the stats screen without exporting it: the HOME
     * activity is exported, StatsActivity deliberately is not. Extras are
     * consumed so a re-delivered HOME intent does not reopen it.
     */
    private void handleStatsIntent(Intent intent) {
        if (intent == null || !intent.getBooleanExtra(EXTRA_OPEN_STATS, false)) {
            return;
        }
        android.util.Log.i("HavalLauncher", "open stats: tab="
                + intent.getIntExtra(EXTRA_STATS_TAB, 0)
                + " demo=" + intent.getBooleanExtra(EXTRA_OPEN_STATS_DEMO, false));
        boolean demo = intent.getBooleanExtra(EXTRA_OPEN_STATS_DEMO, false);
        int tab = intent.getIntExtra(EXTRA_STATS_TAB, 0);
        intent.removeExtra(EXTRA_OPEN_STATS);
        intent.removeExtra(EXTRA_OPEN_STATS_DEMO);
        intent.removeExtra(EXTRA_STATS_TAB);
        Intent stats = new Intent(this, StatsActivity.class);
        stats.putExtra(StatsActivity.EXTRA_TAB, tab);
        if (demo) {
            stats.putExtra(StatsActivity.EXTRA_DEMO, true);
        }
        safeStart(stats);
    }

    /**
     * Drives the parked timer from the shared car state. A missing speed topic
     * never counts as parked unless {@link ScreensaverConfig#debugParked} is on
     * (phone testing); a reported speed always wins over the debug flag.
     */
    private void evaluateParking() {
        if (uiBroken || car == null) {
            return;
        }
        if (!ScreensaverConfig.enabled(this)) {
            parkedSinceMs = -1L;
            hideScreensaverNow();
            return;
        }
        CarState state = car.car.state();
        if (state.moving()) {
            parkedSinceMs = -1L;
            hideScreensaverNow();
            return;
        }
        boolean speedKnown = !Float.isNaN(state.speedKmh);
        boolean parked = speedKnown || ScreensaverConfig.debugParked(this);
        if (!parked) {
            parkedSinceMs = -1L;
            if (!screensaverVisible) {
                hideScreensaverNow();
            }
            return;
        }
        long now = SystemClock.elapsedRealtime();
        if (parkedSinceMs < 0L) {
            parkedSinceMs = now;
        }
        long timeoutMs = ScreensaverConfig.timeoutMinutes(this) * 60_000L;
        if (!screensaverVisible && now - parkedSinceMs >= timeoutMs) {
            showScreensaver();
        }
    }

    private void showScreensaver() {
        if (uiBroken || frame == null || screensaverVisible
                || !ScreensaverConfig.enabled(this)) {
            return;
        }
        CarState state = car.car.state();
        screensaverView = new ScreensaverView(this, themeStore.resolve(state),
                ThemeStore.isNightState(state), this::onScreensaverTouched);
        screensaverView.setCarState(state);
        screensaverView.setWeather(lastWeather);
        screensaverView.refreshClock();
        screensaverView.setAlpha(0f);
        frame.addView(screensaverView, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        screensaverView.animate().alpha(1f).setDuration(320L).start();
        screensaverVisible = true;
        EventJournal.record("заставка", "показана на стоянке");
        if (parkedSinceMs < 0L) {
            parkedSinceMs = SystemClock.elapsedRealtime();
        }
    }

    private void onScreensaverTouched() {
        hideScreensaverNow();
        // Any touch restarts the countdown: the screen comes back only after a
        // full idle period, not immediately.
        parkedSinceMs = SystemClock.elapsedRealtime();
    }

    private void hideScreensaverNow() {
        screensaverVisible = false;
        ScreensaverView view = screensaverView;
        screensaverView = null;
        if (view == null) {
            return;
        }
        EventJournal.record("заставка", "скрыта");
        view.animate().cancel();
        if (view.getParent() == frame) {
            frame.removeView(view);
        }
    }

    // ---- layout ------------------------------------------------------------

    private View buildRoot() {
        LinearLayout root = Ui.column(this);
        int pad = dp(14);
        root.setPadding(pad, dp(10), pad, pad);
        View banner = buildCrashBanner();
        if (banner != null) {
            root.addView(banner, rowParams(ViewGroup.LayoutParams.WRAP_CONTENT, 0f));
            root.addView(spacer(dp(10)));
        }
        root.addView(buildHeader(), rowParams(ViewGroup.LayoutParams.WRAP_CONTENT, 0f));
        root.addView(spacer(dp(10)));

        board = new BoardLayout(this);
        board.setColors(accent, line);
        board.addCard(LayoutStore.CAR, scaledCard(buildCarCard()));
        board.addCard(LayoutStore.RADIO, scaledCard(buildRadioCard()));
        board.addCard(LayoutStore.WEATHER, scaledCard(buildWeatherCard()));
        board.addCard(LayoutStore.TRIP, scaledCard(buildTripCard()));
        board.addCard(LayoutStore.DRIVE, scaledCard(buildDriveCard()));
        board.setLayout(layoutStore.load());
        board.setListener(this);
        root.addView(board, rowParams(0, 1f));
        root.addView(spacer(dp(10)));
        dockView = buildDock();
        root.addView(dockView, rowParams(dp(124), 0f));

        frame = new FrameLayout(this);
        frame.setBackgroundColor(bg);
        frame.addView(root, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        editorBar = buildEditorBar();
        FrameLayout.LayoutParams barP = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                Ui.isPortrait(this) ? ViewGroup.LayoutParams.WRAP_CONTENT : dp(124),
                Gravity.BOTTOM);
        barP.leftMargin = pad;
        barP.rightMargin = pad;
        barP.bottomMargin = pad;
        frame.addView(editorBar, barP);
        editorBar.setVisibility(View.GONE);

        createIsland(board.layout().islandSize);
        frame.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> positionIsland());
        return frame;
    }

    private void createIsland(float size) {
        if (island != null) {
            frame.removeView(island);
        }
        island = new IslandView(this, size);
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(island.pillHeight(),
                island.pillHeight(), Gravity.TOP | Gravity.CENTER_HORIZONTAL);
        frame.addView(island, lp);
        island.setOnTouchListener(new IslandDrag());
        positionIsland();
    }

    /** Applies the layout's island position (centre-x and top as screen fractions). */
    private void positionIsland() {
        if (island == null || frame.getWidth() == 0) {
            return;
        }
        LayoutStore.Layout l = board.layout();
        FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) island.getLayoutParams();
        int top = Math.round(l.islandY * frame.getHeight());
        if (lp.topMargin != top) {
            lp.topMargin = top;
            island.setLayoutParams(lp);
        }
        island.setTranslationX((l.islandX - 0.5f) * frame.getWidth());
    }

    /** Drags the island while the editor is open; snaps to the centre line. */
    private final class IslandDrag implements View.OnTouchListener {
        private float startRawX, startRawY, startX, startY;

        @Override
        public boolean onTouch(View v, MotionEvent ev) {
            if (!layoutEditing) {
                return false;
            }
            LayoutStore.Layout l = board.layout();
            int w = frame.getWidth();
            int h = frame.getHeight();
            switch (ev.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    startRawX = ev.getRawX();
                    startRawY = ev.getRawY();
                    startX = l.islandX;
                    startY = l.islandY;
                    v.animate().scaleX(1.05f).scaleY(1.05f).setDuration(120);
                    return true;
                case MotionEvent.ACTION_MOVE:
                    float x = startX + (ev.getRawX() - startRawX) / w;
                    float y = startY + (ev.getRawY() - startRawY) / h;
                    if (Math.abs(x - 0.5f) < 0.025f) {
                        x = 0.5f;
                    }
                    float halfW = v.getWidth() / 2f / w;
                    l.islandX = Math.max(halfW, Math.min(1f - halfW, x));
                    l.islandY = Math.max(0f, Math.min(1f - (float) v.getHeight() / h, y));
                    positionIsland();
                    return true;
                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_CANCEL:
                    v.animate().scaleX(1f).scaleY(1f).setDuration(120);
                    return true;
                default:
                    return true;
            }
        }
    }

    /** If something crashed on the previous run, show it here (readable without adb). */
    private View buildCrashBanner() {
        String last = CrashLog.readLast(this);
        if (last == null) {
            return null;
        }
        LinearLayout banner = Ui.column(this);
        banner.setBackground(Ui.round(Color.parseColor("#3a1f1f"), dp(16),
                dp(1), Color.parseColor("#ff8a7a")));
        int bp = dp(14);
        banner.setPadding(bp, bp, bp, bp);
        LinearLayout row = Ui.row(this);
        row.addView(Ui.label(this, 16, Color.parseColor("#ff8a7a"), true, "Было падение"),
                new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        TextView clear = Ui.label(this, 15, Color.WHITE, true, "Очистить");
        int ph = dp(12);
        clear.setPadding(ph, dp(6), ph, dp(6));
        clear.setBackground(Ui.round(Color.parseColor("#5a2a2a"), dp(999)));
        clear.setOnClickListener(v -> {
            CrashLog.clear(this);
            recreate();
        });
        row.addView(clear);
        banner.addView(row);
        String firstLines = last.length() > 400 ? last.substring(0, 400) + "…" : last;
        TextView text = Ui.label(this, 12, Color.parseColor("#f0d9d4"), false, firstLines);
        text.setTypeface(android.graphics.Typeface.MONOSPACE);
        LinearLayout.LayoutParams tp = Ui.matchW(ViewGroup.LayoutParams.WRAP_CONTENT);
        tp.topMargin = dp(8);
        banner.addView(text, tp);
        return banner;
    }

    private View buildHeader() {
        boolean portrait = Ui.isPortrait(this);
        boolean singleRow = !portrait
                && getResources().getDisplayMetrics().widthPixels >= dp(1080);
        clockView = text(46, ink, true);
        clockView.setSingleLine(true);
        clockView.setIncludeFontPadding(false);
        dateView = text(18, muted, false);
        dateView.setSingleLine(true);
        dateView.setEllipsize(TextUtils.TruncateAt.END);
        LinearLayout left = Ui.column(this);
        left.addView(clockView, Ui.wrap());
        left.addView(dateView, Ui.wrap());
        // Long-press the clock: demo of the notification island.
        left.setOnLongClickListener(v -> {
            runIslandDemo();
            return true;
        });

        LinearLayout header = Ui.row(this);
        header.setGravity(Gravity.CENTER_VERTICAL);
        if (singleRow) {
            // Driver's seat heat at the driver's (left) edge, passenger's at the
            // right edge — each within reach of whoever sits on that side.
            header.addView(buildSeatPill(true));
            header.addView(spacerH(dp(16)));
        }
        header.addView(left, Ui.weightW(1f));
        header.addView(spacerH(dp(10)));

        tempOutsideView = text(24, ink, true);
        tempOutsideView.setText("—°");
        tempInsideView = text(24, ink, true);
        tempInsideView.setText("—°");
        LinearLayout shade = Ui.row(this);
        shade.setGravity(Gravity.CENTER_VERTICAL);
        shade.setBackground(Ui.round(soft, dp(999), dp(1), line));
        int shx = dp(singleRow ? 16 : 12);
        shade.setPadding(shx, dp(8), shx, dp(8));
        shade.addView(makeShadeLabel(singleRow ? "Снаружи" : "Нар."));
        shade.addView(spacerH(dp(8)));
        shade.addView(tempOutsideView);
        shade.addView(spacerH(dp(14)));
        shade.addView(divider());
        shade.addView(spacerH(dp(14)));
        shade.addView(makeShadeLabel(singleRow ? "Салон" : "Сал."));
        shade.addView(spacerH(dp(8)));
        shade.addView(tempInsideView);
        header.addView(shade);
        header.addView(spacerH(dp(10)));

        header.addView(pill("✎", this::enterEditor));
        header.addView(spacerH(dp(8)));
        header.addView(pill("⚙", () -> safeStart(new Intent(this, SettingsActivity.class))));
        header.addView(spacerH(dp(8)));
        if (!portrait) {
            header.addView(pill("Стат", () -> safeStart(new Intent(this, StatsActivity.class))));
            header.addView(spacerH(dp(8)));
        }
        header.addView(pill("Диаг", () -> safeStart(new Intent(this, DiagnosticsActivity.class))));
        if (singleRow) {
            header.addView(spacerH(dp(16)));
            header.addView(buildWheelHeatButton());
            header.addView(spacerH(dp(8)));
            header.addView(buildSeatPill(false));
            return header;
        }
        LinearLayout column = Ui.column(this);
        column.addView(header, Ui.matchW(ViewGroup.LayoutParams.WRAP_CONTENT));
        LinearLayout seatRow = Ui.row(this);
        seatRow.addView(buildSeatPill(true));
        seatRow.addView(new View(this), new LinearLayout.LayoutParams(0, 0, 1f));
        seatRow.addView(buildWheelHeatButton());
        seatRow.addView(spacerH(dp(10)));
        seatRow.addView(buildSeatPill(false));
        LinearLayout.LayoutParams sp = Ui.matchW(ViewGroup.LayoutParams.WRAP_CONTENT);
        sp.topMargin = dp(10);
        column.addView(seatRow, sp);
        return column;
    }

    private View buildWheelHeatButton() {
        wheelHeatButton = new ImageView(this);
        wheelHeatButton.setImageResource(R.drawable.ic_heated_wheel);
        wheelHeatButton.setScaleType(ImageView.ScaleType.FIT_CENTER);
        int hit = Math.max(dp(48), (int) (44 * getResources().getDisplayMetrics().density));
        int icon = dp(28);
        int padding = Math.max(0, (hit - icon) / 2);
        wheelHeatButton.setPadding(padding, padding, padding, padding);
        wheelHeatButton.setLayoutParams(new LinearLayout.LayoutParams(hit, hit));
        wheelHeatButton.setOnClickListener(v -> {
            if (requestedWheelHeat >= 0) {
                return;
            }
            int level = car.car.state().wheelHeat;
            int target = level == 0 ? 1 : 0;
            if (level >= 0 && car.hub.adapter().setAsLauncher(
                    CarRepository.WHEEL_HEAT, String.valueOf(target))) {
                requestedWheelHeat = target;
                EventJournal.record("климат", "запрошен обогрев руля: " + (target == 1 ? "вкл" : "выкл"));
                renderWheelHeat(car.car.state().wheelHeat);
                if (requestedWheelHeat >= 0) {
                    clock.postDelayed(wheelHeatTimeout, 4_000L);
                }
                return;
            }
            EventJournal.record("климат", level < 0 ? "обогрев руля: нет статуса"
                    : "обогрев руля: адаптер отклонил запись");
            openStockClimate();
        });
        wheelHeatButton.setOnLongClickListener(v -> {
            openStockClimate();
            return true;
        });
        renderWheelHeat(car.car.state().wheelHeat);
        return wheelHeatButton;
    }

    private void openStockClimate() {
        Intent climate = new Intent("com.gwm.intent.action.TOGGLE_HVAC_FRONT_CONTROLS");
        climate.setComponent(new android.content.ComponentName("com.gwm.app.hvac",
                "com.gwm.app.hvac.service.HvacService"));
        try {
            HomeFocusGuard.suppressBriefly();
            if (startService(climate) == null) {
                island.show("Обогрев руля", "Штатная панель климата недоступна", WARN, null);
            }
        } catch (IllegalStateException | SecurityException unavailable) {
            island.show("Обогрев руля", "ГУ отклонило открытие панели климата", WARN, null);
        }
    }

    private void renderWheelHeat(int level) {
        if (requestedWheelHeat >= 0 && level == requestedWheelHeat) {
            clock.removeCallbacks(wheelHeatTimeout);
            requestedWheelHeat = -1;
            EventJournal.record("климат", "обогрев руля: состояние подтверждено");
        }
        if (wheelHeatButton == null) {
            return;
        }
        wheelHeatButton.setEnabled(level >= 0 || car.hub.adapterPresent());
        if (Integer.valueOf(level).equals(wheelHeatButton.getTag())) {
            return;
        }
        wheelHeatButton.setTag(level);
        wheelHeatButton.setColorFilter(level < 0 ? muted : level == 1 ? HEAT : ink);
        wheelHeatButton.setBackground(Ui.round(level == 1 ? tint(HEAT, 40) : soft, dp(999),
                dp(1), level == 1 ? HEAT : line));
        wheelHeatButton.setContentDescription("Обогрев руля: "
                + (level < 0 ? "нет данных" : level == 1 ? "включён" : "выключен"));
    }

    /**
     * Compact seat-heating control: flame + seat name + three level bars.
     * Tap steps 0→1→2→3→0, long-press switches straight off.
     */
    private View buildSeatPill(final boolean driver) {
        final LinearLayout pill = Ui.row(this);
        pill.setGravity(Gravity.CENTER_VERTICAL);
        int ph = dp(14);
        pill.setPadding(ph, dp(6), ph, dp(6));
        final TextView flame = text(26, muted, false);
        flame.setText("♨");
        pill.addView(flame);
        pill.addView(spacerH(dp(8)));
        LinearLayout col = Ui.column(this);
        final TextView name = text(16, muted, true);
        name.setText(driver ? "Водитель" : "Пассажир");
        name.setSingleLine(true);
        col.addView(name, Ui.wrap());
        LinearLayout bars = Ui.row(this);
        final View[] seg = new View[SeatHeatController.MAX_LEVEL];
        for (int i = 0; i < seg.length; i++) {
            seg[i] = new View(this);
            LinearLayout.LayoutParams sp = new LinearLayout.LayoutParams(dp(18), dp(7));
            sp.rightMargin = dp(4);
            bars.addView(seg[i], sp);
        }
        LinearLayout.LayoutParams barsP = Ui.wrap();
        barsP.topMargin = dp(4);
        col.addView(bars, barsP);
        pill.addView(col);
        pill.setOnClickListener(v -> car.seats.cycle(driver));
        pill.setOnLongClickListener(v -> {
            car.seats.set(driver, 0, SeatHeatController.BY_USER);
            return true;
        });
        seatBinders.add(() -> {
            int level = car.seats.state().level(driver);
            boolean on = level > 0;
            pill.setBackground(Ui.round(on ? tint(HEAT, 40) : soft, dp(999), dp(1),
                    on ? HEAT : line));
            flame.setTextColor(on ? HEAT : muted);
            name.setTextColor(on ? HEAT : ink);
            for (int i = 0; i < seg.length; i++) {
                seg[i].setBackground(Ui.round(i < level ? HEAT : line, dp(3)));
            }
        });
        return pill;
    }

    private void bindSeats() {
        for (Runnable binder : seatBinders) {
            binder.run();
        }
    }

    private TextView makeShadeLabel(String label) {
        TextView view = text(16, muted, false);
        view.setText(label);
        return view;
    }

    private View divider() {
        View view = new View(this);
        view.setLayoutParams(new LinearLayout.LayoutParams(dp(1), dp(22)));
        view.setBackgroundColor(line);
        return view;
    }

    // ---- cards -------------------------------------------------------------

    private View buildCarCard() {
        LinearLayout card = card();

        LinearLayout titleRow = Ui.row(this);
        titleRow.addView(cardTitle("Автомобиль"), new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        driveModeView = text(18, accent, true);
        int ph = dp(12);
        driveModeView.setPadding(ph, dp(4), ph, dp(4));
        driveModeView.setBackground(Ui.round(tint(accent, 36), dp(999)));
        driveModeView.setVisibility(View.GONE);
        titleRow.addView(driveModeView);
        titleRow.addView(spacerH(dp(8)));
        doorLockBadge = new ImageView(this);
        doorLockBadge.setScaleType(ImageView.ScaleType.FIT_CENTER);
        int lockPadding = dp(6);
        doorLockBadge.setPadding(lockPadding, lockPadding, lockPadding, lockPadding);
        titleRow.addView(doorLockBadge, new LinearLayout.LayoutParams(dp(36), dp(36)));
        renderDoorLock(car.car.state());
        card.addView(titleRow);

        // Tyres as real text beside the car so they stay large on any card size.
        LinearLayout body = Ui.row(this);
        body.setGravity(Gravity.CENTER_VERTICAL);
        body.addView(tyreColumn(0, 2, Gravity.START));
        carPanel = new CarPanelView(this, car.car.state());
        carPanel.setPalette(palette);
        carPanel.setOnLongClickListener(v -> {
            carPanel.toggleDemo();
            return true;
        });
        body.addView(carPanel, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.MATCH_PARENT, 1f));
        body.addView(tyreColumn(1, 3, Gravity.END));
        card.addView(body, Ui.weightV(1f));

        // No text caption under the car: low/high beam, indicators and hazard
        // are all painted on the silhouette by CarPanelView, next to the TPMS
        // blocks. A text summary outside the car was redundant and noisy.

        LinearLayout stats = Ui.row(this);
        batteryView = statTile(stats, "АКБ", false);
        coolantView = statTile(stats, "Двигатель", false);
        odoView = statTile(stats, "Пробег, км", true);
        card.addView(stats, Ui.matchW(ViewGroup.LayoutParams.WRAP_CONTENT));
        return card;
    }

    /** Front tyre on top, rear at the bottom: pressure big, "бар · temp" under it. */
    private View tyreColumn(int front, int rear, int gravity) {
        LinearLayout col = Ui.column(this);
        col.setGravity(gravity | Gravity.CENTER_VERTICAL);
        col.addView(tyreBlock(front, gravity), new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, 0, 1f));
        col.addView(tyreBlock(rear, gravity), new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, 0, 1f));
        col.setLayoutParams(new LinearLayout.LayoutParams(dp(92),
                ViewGroup.LayoutParams.MATCH_PARENT));
        return col;
    }

    private View tyreBlock(int wheel, int gravity) {
        LinearLayout block = Ui.column(this);
        block.setGravity(gravity | Gravity.CENTER_VERTICAL);
        TextView pressure = text(36, ink, true);
        pressure.setText("—");
        pressure.setIncludeFontPadding(false);
        pressure.setSingleLine(true);
        TextView sub = text(16, muted, false);
        sub.setText("бар");
        sub.setSingleLine(true);
        block.addView(pressure, Ui.wrap());
        block.addView(sub, Ui.wrap());
        tyrePressure[wheel] = pressure;
        tyreSub[wheel] = sub;
        return block;
    }

    /** Radio and third-party music share one card; chips switch the source. */
    private View buildRadioCard() {
        LinearLayout card = card();

        sourceRow = Ui.row(this);
        srcRadioChip = sourceChip("Радио");
        srcRadioChip.setOnClickListener(v -> setSource(false));
        srcMediaChip = sourceChip("Музыка");
        srcMediaChip.setOnClickListener(v -> setSource(true));
        sourceRow.addView(srcRadioChip);
        sourceRow.addView(spacerH(dp(8)));
        sourceRow.addView(srcMediaChip);
        sourceRow.setVisibility(View.GONE);
        LinearLayout.LayoutParams srcP = Ui.matchW(ViewGroup.LayoutParams.WRAP_CONTENT);
        srcP.bottomMargin = dp(6);
        card.addView(sourceRow, srcP);

        radioPane = buildRadioPane();
        card.addView(radioPane, Ui.weightV(1f));
        mediaPane = buildMediaPane();
        mediaPane.setVisibility(View.GONE);
        card.addView(mediaPane, Ui.weightV(1f));
        return card;
    }

    private TextView sourceChip(String label) {
        TextView chip = text(16, ink, true);
        chip.setText(label);
        chip.setSingleLine(true);
        chip.setEllipsize(TextUtils.TruncateAt.END);
        chip.setMaxWidth(dp(200));
        int ph = dp(14);
        chip.setPadding(ph, dp(5), ph, dp(5));
        return chip;
    }

    private void setSource(boolean media) {
        showMedia = media && car.media.track() != null;
        radioPane.setVisibility(showMedia ? View.GONE : View.VISIBLE);
        mediaPane.setVisibility(showMedia ? View.VISIBLE : View.GONE);
        srcRadioChip.setBackground(Ui.round(showMedia ? soft : tint(accent, 50), dp(999),
                dp(1), showMedia ? line : accent));
        srcMediaChip.setBackground(Ui.round(showMedia ? tint(accent, 50) : soft, dp(999),
                dp(1), showMedia ? accent : line));
    }

    private LinearLayout buildRadioPane() {
        LinearLayout pane = Ui.column(this);
        // Tapping the station name / wave opens the full-screen station list.
        LinearLayout info = Ui.column(this);
        LinearLayout top = Ui.row(this);
        // The portrait radio cell is three rows high; these sizes are the
        // largest that keep info + scale + five presets inside it after
        // CardScaler, with the preset row fully visible (was clipped).
        radioNameView = text(24, ink, true);
        radioNameView.setText("Радио");
        radioNameView.setSingleLine(true);
        radioNameView.setEllipsize(TextUtils.TruncateAt.END);
        top.addView(radioNameView, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        radioBandView = text(18, ink, true);
        radioBandView.setText("FM / AM");
        int ph = dp(14);
        radioBandView.setPadding(ph, dp(6), ph, dp(6));
        radioBandView.setBackground(Ui.round(soft, dp(999), dp(1), line));
        radioBandView.setOnClickListener(v -> car.radio.toggleBand());
        top.addView(radioBandView);
        info.addView(top, Ui.matchW(ViewGroup.LayoutParams.WRAP_CONTENT));

        LinearLayout waveRow = Ui.row(this);
        radioWaveView = text(20, accent, true);
        radioWaveView.setText("FM · — МГц");
        radioWaveView.setSingleLine(true);
        waveRow.addView(radioWaveView, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        waveRow.addView(Ui.label(this, 16, muted, false, "все станции ›"));
        info.addView(waveRow, Ui.matchW(ViewGroup.LayoutParams.WRAP_CONTENT));
        radioScale = new RadioScaleView(this);
        radioScale.setColors(accent, muted, line);
        LinearLayout.LayoutParams scaleP = Ui.matchW(dp(28));
        scaleP.topMargin = dp(1);
        info.addView(radioScale, scaleP);
        radioRtView = text(17, muted, false);
        radioRtView.setSingleLine(true);
        radioRtView.setEllipsize(TextUtils.TruncateAt.END);
        radioRtView.setVisibility(View.GONE);
        info.addView(radioRtView);
        info.setOnClickListener(v -> safeStart(new Intent(this, RadioActivity.class)));
        pane.addView(info, Ui.weightV(1f));

        for (int row = 0; row < presetRows.length; row++) {
            LinearLayout presets = Ui.row(this);
            presets.setWeightSum(RadioPresets.SLOTS_PER_ROW);
            LinearLayout.LayoutParams params = Ui.matchW(dp(46));
            params.topMargin = dp(4);
            pane.addView(presets, params);
            presetRows[row] = presets;
        }

        LinearLayout controls = Ui.row(this);
        controls.setGravity(Gravity.CENTER);
        MediaButton previous = new MediaButton(this, MediaButton.PREV, soft, ink);
        radioPlayBtn = new MediaButton(this, MediaButton.PLAY, accent, bg);
        MediaButton next = new MediaButton(this, MediaButton.NEXT, soft, ink);
        previous.setContentDescription("Поиск предыдущей станции");
        next.setContentDescription("Поиск следующей станции");
        previous.setOnClickListener(v -> car.radio.seekDown());
        next.setOnClickListener(v -> car.radio.seekUp());
        radioPlayBtn.setOnClickListener(v -> {
            car.radio.playPause();
            renderRadioPlay(car.radio.info().playing);
        });
        controls.addView(previous, new LinearLayout.LayoutParams(dp(54), dp(40)));
        controls.addView(spacerH(dp(12)));
        controls.addView(radioPlayBtn, new LinearLayout.LayoutParams(dp(64), dp(40)));
        controls.addView(spacerH(dp(12)));
        controls.addView(next, new LinearLayout.LayoutParams(dp(54), dp(40)));
        LinearLayout.LayoutParams controlsParams = Ui.matchW(dp(40));
        controlsParams.topMargin = dp(9);
        pane.addView(controls, controlsParams);
        renderRadioPlay(car.radio.info().playing);
        return pane;
    }

    private void renderRadioPlay(boolean playing) {
        radioPlayBtn.setType(playing ? MediaButton.PAUSE : MediaButton.PLAY);
        radioPlayBtn.setContentDescription(playing ? "Пауза радио" : "Включить радио");
    }

    private LinearLayout buildMediaPane() {
        LinearLayout pane = Ui.column(this);
        LinearLayout top = Ui.row(this);
        mediaArt = new ImageView(this);
        mediaArt.setScaleType(ImageView.ScaleType.CENTER_CROP);
        mediaArt.setClipToOutline(true);
        mediaArt.setBackground(Ui.round(soft, dp(16)));
        top.addView(mediaArt, new LinearLayout.LayoutParams(dp(104), dp(104)));
        top.addView(spacerH(dp(16)));
        LinearLayout texts = Ui.column(this);
        mediaTitle = text(28, ink, true);
        mediaTitle.setMaxLines(2);
        mediaTitle.setEllipsize(TextUtils.TruncateAt.END);
        mediaArtist = text(20, muted, false);
        mediaArtist.setSingleLine(true);
        mediaArtist.setEllipsize(TextUtils.TruncateAt.END);
        mediaApp = text(16, accent, true);
        mediaApp.setSingleLine(true);
        texts.addView(mediaTitle, Ui.matchW(ViewGroup.LayoutParams.WRAP_CONTENT));
        texts.addView(mediaArtist, Ui.matchW(ViewGroup.LayoutParams.WRAP_CONTENT));
        texts.addView(mediaApp, Ui.matchW(ViewGroup.LayoutParams.WRAP_CONTENT));
        top.addView(texts, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        top.setOnClickListener(v -> car.media.open(this));
        pane.addView(top, Ui.matchW(ViewGroup.LayoutParams.WRAP_CONTENT));
        pane.addView(new View(this), Ui.weightV(1f));

        LinearLayout bottom = Ui.row(this);
        bottom.setGravity(Gravity.CENTER);
        MediaButton prev = new MediaButton(this, MediaButton.PREV, soft, ink);
        prev.setOnClickListener(v -> car.media.previous());
        mediaPlayBtn = new MediaButton(this, MediaButton.PLAY, accent, bg);
        mediaPlayBtn.setOnClickListener(v -> car.media.playPause());
        MediaButton next = new MediaButton(this, MediaButton.NEXT, soft, ink);
        next.setOnClickListener(v -> car.media.next());
        bottom.addView(prev, new LinearLayout.LayoutParams(dp(60), dp(60)));
        bottom.addView(spacerH(dp(18)));
        bottom.addView(mediaPlayBtn, new LinearLayout.LayoutParams(dp(74), dp(74)));
        bottom.addView(spacerH(dp(18)));
        bottom.addView(next, new LinearLayout.LayoutParams(dp(60), dp(60)));
        pane.addView(bottom, Ui.matchW(ViewGroup.LayoutParams.WRAP_CONTENT));
        return pane;
    }

    /**
     * Five numbered preset slots: number, frequency and RDS PS. Short tap tunes
     * an assigned slot; an empty slot ("+ назначить") and a long press on any
     * slot open {@link RadioPresetDialog}, where the frequency can be picked
     * from the current station, the car's favourites or in 0.1 MHz steps.
     * Local values live in {@link RadioPresets}; until a slot is assigned, the
     * car's own preset with the same index is shown so the first run is not
     * empty. Rebuilt only when the band, station, slots or names change.
     */
    private void renderPresets(RadioController.RadioInfo info) {
        final int band = info.band;
        StringBuilder sig = new StringBuilder().append(band).append('/').append(info.freqKhz);
        for (int slot = 1; slot <= RadioPresets.SLOTS; slot++) {
            int local = radioPresets.frequency(band, slot);
            RadioController.Preset carPreset = local > 0 || radioPresets.isCleared(band, slot)
                    ? null : carPreset(info, slot);
            sig.append(',').append(slot).append(':')
                    .append(local)
                    .append('/').append(carPreset == null ? "" : carPreset.freqKhz)
                    .append('/').append(local > 0 ? radioPresets.name(band, slot)
                            : carPreset == null ? "" : carPreset.ps);
        }
        if (sig.toString().equals(presetSig)) {
            return;
        }
        presetSig = sig.toString();
        for (LinearLayout row : presetRows) {
            row.removeAllViews();
        }
        for (int slot = 1; slot <= RadioPresets.SLOTS; slot++) {
            int local = radioPresets.frequency(band, slot);
            RadioController.Preset carPreset = local > 0 || radioPresets.isCleared(band, slot)
                    ? null : carPreset(info, slot);
            int freq = local > 0 ? local : carPreset == null ? -1 : carPreset.freqKhz;
            String name = local > 0 ? radioPresets.name(band, slot)
                    : carPreset == null ? "" : carPreset.ps;
            boolean empty = freq <= 0;
            boolean current = !empty && freq == info.freqKhz;

            LinearLayout chip = Ui.column(this);
            chip.setGravity(Gravity.CENTER);
            int ph = dp(3);
            chip.setPadding(ph, dp(2), ph, dp(2));
            chip.setBackground(Ui.round(current ? tint(accent, 50) : soft, dp(14), dp(1),
                    current ? accent : line));

            TextView number = text(11, current ? accent : muted, true);
            number.setIncludeFontPadding(false);
            number.setText(String.valueOf(slot));
            number.setGravity(Gravity.CENTER);
            chip.addView(number, Ui.matchW(ViewGroup.LayoutParams.WRAP_CONTENT));

            TextView freqView = text(empty ? 19 : 16, current ? accent : ink, true);
            freqView.setIncludeFontPadding(false);
            freqView.setText(empty ? "+" : RadioController.formatFreq(band, freq));
            if (empty) {
                chip.setContentDescription("Назначить пресет " + slot);
            }
            freqView.setGravity(Gravity.CENTER);
            freqView.setSingleLine(true);
            freqView.setEllipsize(TextUtils.TruncateAt.END);
            chip.addView(freqView, Ui.matchW(ViewGroup.LayoutParams.WRAP_CONTENT));

            TextView nameView = text(10, muted, false);
            nameView.setIncludeFontPadding(false);
            nameView.setText(name.length() > 12 ? name.substring(0, 12) : name);
            nameView.setGravity(Gravity.CENTER);
            nameView.setSingleLine(true);
            nameView.setEllipsize(TextUtils.TruncateAt.END);
            nameView.setVisibility(empty ? View.GONE : View.VISIBLE);
            chip.addView(nameView, Ui.matchW(ViewGroup.LayoutParams.WRAP_CONTENT));

            final int slotIndex = slot;
            final int slotFreq = freq;
            chip.setOnClickListener(v -> onPresetTap(slotIndex, slotFreq));
            chip.setOnLongClickListener(v -> {
                openPresetMenu(slotIndex);
                return true;
            });
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.MATCH_PARENT, 1f);
            if (slot % RadioPresets.SLOTS_PER_ROW != 0) {
                lp.rightMargin = dp(6);
            }
            presetRows[(slot - 1) / RadioPresets.SLOTS_PER_ROW].addView(chip, lp);
        }
    }

    /** Car's preset in {@code slot} (1-based), or null when that slot is empty. */
    private static RadioController.Preset carPreset(RadioController.RadioInfo info, int slot) {
        for (RadioController.Preset preset : info.presets()) {
            if (preset.index == slot) {
                return preset;
            }
        }
        return null;
    }

    private void onPresetTap(int slot, int freqKhz) {
        if (freqKhz <= 0) {
            // An empty slot has nothing to tune; offer the assignment menu
            // instead of a toast that only explains the hidden gesture.
            openPresetMenu(slot);
            return;
        }
        car.radio.tune(freqKhz);
    }

    private void openPresetMenu(int slot) {
        RadioController.RadioInfo info = car.radio.info();
        // Freeze the band with the dialog: if the tuner switches underneath, the
        // choice still belongs to the list the user was looking at.
        final int band = info.band;
        new RadioPresetDialog(this, palette, info, radioPresets, slot,
                new RadioPresetDialog.Callback() {
                    @Override
                    public void onAssign(int assignedSlot, int freqKhz, String ps) {
                        assignPreset(band, assignedSlot, freqKhz, ps);
                    }

                    @Override
                    public void onClear(int clearedSlot) {
                        clearPreset(band, clearedSlot);
                    }
                }).show();
    }

    /** Launcher presets are local and independent of the tuner's slot capacity. */
    private void assignPreset(int band, int slot, int freqKhz, String ps) {
        if (freqKhz <= 0) {
            return;
        }
        String name = ps == null ? "" : ps.trim();
        if (name.isEmpty()) {
            name = car.radio.info().nameOf(freqKhz);
        }
        radioPresets.save(band, slot, freqKhz, name);
        String label = RadioController.formatFreq(band, freqKhz)
                + (band == RadioController.BAND_AM ? " кГц" : " МГц");
        island.show("Пресет " + slot, label, accent, null);
        presetSig = "";
        renderPresets(car.radio.info());
    }

    private void clearPreset(int band, int slot) {
        radioPresets.clear(band, slot);
        presetSig = "";
        renderPresets(car.radio.info());
    }

    /** A season-tinted accent so the card's color subtly matches the time of year. */
    private int seasonAccent() {
        switch (WeatherService.currentSeason()) {
            case WeatherService.SEASON_WINTER:
                return Color.parseColor("#5ab0ff");
            case WeatherService.SEASON_SPRING:
                return Color.parseColor("#7ddc86");
            case WeatherService.SEASON_SUMMER:
                return Color.parseColor("#ffd166");
            default:
                return Color.parseColor("#ff9a4d");
        }
    }

    private int mix(int base, int overlay, float ratio) {
        int r = Math.round(Color.red(base) * (1 - ratio) + Color.red(overlay) * ratio);
        int g = Math.round(Color.green(base) * (1 - ratio) + Color.green(overlay) * ratio);
        int b = Math.round(Color.blue(base) * (1 - ratio) + Color.blue(overlay) * ratio);
        return Color.rgb(r, g, b);
    }

    /** Today in one row; the full forecast opens full-screen on tap. */
    private View buildWeatherCard() {
        LinearLayout card = card();
        card.setGravity(Gravity.CENTER_VERTICAL);
        int season = seasonAccent();
        card.setBackground(Ui.round(mix(cardColor, season, 0.1f), dp(22),
                dp(1), mix(line, season, 0.4f)));
        LinearLayout row = Ui.row(this);
        row.setGravity(Gravity.CENTER_VERTICAL);
        weatherGlyphView = text(40, season, false);
        weatherGlyphView.setText("—");
        row.addView(weatherGlyphView);
        row.addView(spacerH(dp(10)));
        weatherTempView = text(46, ink, true);
        weatherTempView.setText("—");
        weatherTempView.setIncludeFontPadding(false);
        row.addView(weatherTempView);
        row.addView(spacerH(dp(14)));
        LinearLayout info = Ui.column(this);
        weatherDescView = text(17, ink, false);
        weatherDescView.setMaxLines(2);
        weatherDescView.setEllipsize(TextUtils.TruncateAt.END);
        info.addView(weatherDescView);
        weatherPlaceView = text(15, muted, false);
        weatherPlaceView.setSingleLine(true);
        weatherPlaceView.setEllipsize(TextUtils.TruncateAt.END);
        weatherPlaceView.setText("Погода · подробнее →");
        info.addView(weatherPlaceView);
        row.addView(info, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        card.addView(row, Ui.matchW(ViewGroup.LayoutParams.WRAP_CONTENT));
        card.setClickable(true);
        card.setOnClickListener(v -> safeStart(new Intent(this, WeatherActivity.class)));
        return card;
    }

    private View buildTripCard() {
        LinearLayout card = card();
        LinearLayout titleRow = Ui.row(this);
        titleRow.setGravity(Gravity.CENTER_VERTICAL);
        // No "Поездка" caption: the four figures below identify the card, and
        // the heading duplicated nothing but its own name. The spacer needs an
        // explicit 1 dp height: a WRAP_CONTENT empty View in a horizontal row
        // measures to the row's full AT_MOST height and would eat the card.
        titleRow.addView(new View(this), new LinearLayout.LayoutParams(0, dp(1), 1f));
        TextView stats = text(15, muted, false);
        stats.setText("стат ›");
        stats.setOnClickListener(v -> safeStart(new Intent(this, StatsActivity.class)));
        titleRow.addView(stats, Ui.wrap());
        titleRow.addView(spacerH(dp(10)));
        TextView journal = text(15, muted, false);
        journal.setText("журнал ›");
        titleRow.addView(journal, Ui.wrap());
        card.addView(titleRow, Ui.matchW(ViewGroup.LayoutParams.WRAP_CONTENT));
        card.setClickable(true);
        card.setOnClickListener(v -> safeStart(new Intent(this, LogActivity.class)));

        LinearLayout body = Ui.row(this);
        LinearLayout leftCol = Ui.column(this);
        LinearLayout grid = Ui.row(this);
        grid.setWeightSum(4f);
        tripDistView = bigStat(grid, "км");
        tripTimeView = bigStat(grid, "в пути");
        tripSpeedView = bigStat(grid, "км/ч");
        tripFuelView = bigStat(grid, "л/100");
        leftCol.addView(grid, Ui.matchW(ViewGroup.LayoutParams.WRAP_CONTENT));

        fuelLabelView = text(18, ink, true);
        fuelLabelView.setSingleLine(true);
        fuelLabelView.setEllipsize(TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams fuelParams = Ui.matchW(ViewGroup.LayoutParams.WRAP_CONTENT);
        fuelParams.topMargin = dp(8);
        leftCol.addView(fuelLabelView, fuelParams);

        body.addView(leftCol, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.MATCH_PARENT, 1f));
        body.addView(spacerH(dp(10)));

        LinearLayout tankCol = Ui.column(this);
        tankCol.setGravity(Gravity.CENTER_HORIZONTAL);
        fuelTankPctView = text(22, ink, true);
        fuelTankPctView.setText("—%");
        fuelTankPctView.setGravity(Gravity.CENTER);
        tankCol.addView(fuelTankPctView, Ui.wrap());
        LinearLayout.LayoutParams tankParams = new LinearLayout.LayoutParams(dp(48), 0, 1f);
        tankParams.topMargin = dp(4);
        fuelTank = new FuelTankView(this);
        fuelTank.setAccent(accent);
        tankCol.addView(fuelTank, tankParams);
        body.addView(tankCol);

        card.addView(body, Ui.weightV(1f));
        return card;
    }

    /**
     * Drive-mode selector. Writes {@code car.drive_setting.drive_mode} through
     * the shared hub: the V35 adapter lists it in mRequestSetDataOperationList,
     * and its setter expects the same id the getter reports. Only the six modes
     * confirmed on the F7 are shown (see {@link CarRepository#DRIVE_MODES}).
     * The CAR card keeps its read-only badge.
     */
    private View buildDriveCard() {
        LinearLayout card = card();
        LinearLayout titleRow = Ui.row(this);
        titleRow.setGravity(Gravity.CENTER_VERTICAL);
        titleRow.addView(cardTitle("Режим движения"), new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        driveCurrentView = text(18, accent, true);
        int ph = dp(12);
        driveCurrentView.setPadding(ph, dp(4), ph, dp(4));
        driveCurrentView.setBackground(Ui.round(tint(accent, 36), dp(999)));
        driveCurrentView.setVisibility(View.GONE);
        titleRow.addView(driveCurrentView, Ui.wrap());
        card.addView(titleRow, Ui.matchW(ViewGroup.LayoutParams.WRAP_CONTENT));

        driveModeChips.clear();
        driveModeIds.clear();
        final int perRow = 3;
        int modeCount = CarRepository.DRIVE_MODES.length;
        for (int row = 0; row * perRow < modeCount; row++) {
            int rowStart = row * perRow;
            int rowCount = Math.min(perRow, modeCount - rowStart);
            LinearLayout chips = Ui.row(this);
            chips.setWeightSum(rowCount);
            for (int col = 0; col < rowCount; col++) {
                final int mode = CarRepository.DRIVE_MODES[rowStart + col];
                TextView chip = text(15, ink, true);
                chip.setText(CarRepository.driveModeName(mode));
                chip.setGravity(Gravity.CENTER);
                chip.setSingleLine(true);
                chip.setEllipsize(TextUtils.TruncateAt.END);
                int cp = dp(6);
                chip.setPadding(cp, dp(9), cp, dp(9));
                chip.setOnClickListener(v -> requestDriveMode(mode));
                LinearLayout.LayoutParams chipParams = new LinearLayout.LayoutParams(
                        0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
                chipParams.rightMargin = col < rowCount - 1 ? dp(6) : 0;
                chips.addView(chip, chipParams);
                driveModeChips.add(chip);
                driveModeIds.add(mode);
            }
            LinearLayout.LayoutParams rowParams = Ui.matchW(ViewGroup.LayoutParams.WRAP_CONTENT);
            rowParams.topMargin = dp(6);
            card.addView(chips, rowParams);
        }
        card.addView(new View(this), Ui.weightV(1f));
        return card;
    }

    private void requestDriveMode(int mode) {
        String name = CarRepository.driveModeName(mode);
        if (name == null) {
            return;
        }
        boolean accepted = car.car.requestDriveMode(mode);
        EventJournal.record("режим движения", "запрос " + name + " (" + mode + ") → "
                + (accepted ? "принят адаптером" : "нет связи с gwm_adapter"));
        if (accepted) {
            island.show("Режим: " + name, "Команда отправлена в машину", accent, null);
        } else {
            island.show("Режим не изменён", "Нет связи с gwm_adapter", WARN, null);
        }
    }

    // ---- layout editor -----------------------------------------------------

    /**
     * Editor panel over the dock: hint, hidden cards to bring back, island
     * size, reset / cancel / done. One row on the wide head unit, two on a
     * narrow screen.
     */
    private LinearLayout buildEditorBar() {
        boolean narrow = Ui.isPortrait(this);
        LinearLayout bar = narrow ? Ui.column(this) : Ui.row(this);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setBackground(Ui.round(cardColor, dp(22), dp(2), accent));
        bar.setElevation(dp(10));
        int pad = dp(14);
        bar.setPadding(pad, dp(8), pad, dp(8));

        LinearLayout rowA = Ui.row(this);
        LinearLayout titleCol = Ui.column(this);
        titleCol.addView(Ui.label(this, 20, ink, true, "Редактор экрана"), Ui.wrap());
        titleCol.addView(Ui.label(this, 14, muted, false,
                "Тяните карточку · ⤡ — размер · × — скрыть"), Ui.wrap());
        rowA.addView(titleCol);
        rowA.addView(spacerH(dp(16)));
        HorizontalScrollView hs = new HorizontalScrollView(this);
        hs.setHorizontalScrollBarEnabled(false);
        hiddenChips = Ui.row(this);
        hs.addView(hiddenChips);
        rowA.addView(hs, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        LinearLayout rowB = Ui.row(this);
        rowB.addView(Ui.label(this, 17, muted, false, "Островок"));
        rowB.addView(spacerH(dp(8)));
        rowB.addView(barButton("−", soft, ink, () -> resizeIsland(-0.1f)));
        islandSizeView = Ui.label(this, 18, ink, true, "100%");
        islandSizeView.setGravity(Gravity.CENTER);
        islandSizeView.setMinWidth(dp(64));
        rowB.addView(islandSizeView);
        rowB.addView(barButton("+", soft, ink, () -> resizeIsland(0.1f)));
        rowB.addView(narrow ? new View(this) : spacerH(dp(16)), narrow
                ? new LinearLayout.LayoutParams(0, 0, 1f)
                : new LinearLayout.LayoutParams(dp(16), 0));
        rowB.addView(barButton("Сброс", soft, ink, () -> {
            LayoutStore.Layout d = layoutStore.defaults();
            board.setLayout(d);
            createIsland(d.islandSize);
            island.setPlaceholder(true);
            refreshEditorBar();
        }));
        rowB.addView(spacerH(dp(8)));
        rowB.addView(barButton("Отмена", soft, ink, () -> exitEditor(false)));
        rowB.addView(spacerH(dp(8)));
        rowB.addView(barButton("Готово", accent, bg, () -> exitEditor(true)));

        if (narrow) {
            bar.addView(rowA, Ui.matchW(ViewGroup.LayoutParams.WRAP_CONTENT));
            LinearLayout.LayoutParams bp = Ui.matchW(ViewGroup.LayoutParams.WRAP_CONTENT);
            bp.topMargin = dp(8);
            bar.addView(rowB, bp);
        } else {
            bar.addView(rowA, new LinearLayout.LayoutParams(0,
                    ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            bar.addView(spacerH(dp(12)));
            bar.addView(rowB);
        }
        return bar;
    }

    private TextView barButton(String label, int fill, int color, Runnable action) {
        TextView b = Ui.label(this, 19, color, true, label);
        b.setGravity(Gravity.CENTER);
        int ph = dp(18);
        b.setPadding(ph, dp(14), ph, dp(14));
        b.setMinWidth(dp(56));
        b.setBackground(Ui.round(fill, dp(16)));
        b.setOnClickListener(v -> action.run());
        return b;
    }

    private void enterEditor() {
        if (car.car.state().moving()) {
            island.show("Редактор недоступен на ходу", "Остановитесь, чтобы менять экран",
                    HEAT, null);
            return;
        }
        if (layoutEditing) {
            return;
        }
        layoutEditing = true;
        snapshot = board.layout().copy();
        board.setEditing(true);
        island.setPlaceholder(true);
        dockView.animate().alpha(0f).setDuration(150);
        editorBar.setAlpha(0f);
        editorBar.setTranslationY(dp(40));
        editorBar.setVisibility(View.VISIBLE);
        editorBar.animate().alpha(1f).translationY(0f).setDuration(220);
        refreshEditorBar();
    }

    private void exitEditor(boolean save) {
        if (!layoutEditing) {
            return;
        }
        layoutEditing = false;
        board.setEditing(false);
        if (save) {
            layoutStore.save(board.layout());
            EventJournal.record("раскладка", "сохранена ("
                    + (Ui.isPortrait(this) ? "портрет" : "альбом") + ")");
        } else if (snapshot != null) {
            boolean sizeChanged = snapshot.islandSize != board.layout().islandSize;
            board.setLayout(snapshot);
            if (sizeChanged) {
                createIsland(snapshot.islandSize);
            }
        }
        island.setPlaceholder(false);
        positionIsland();
        dockView.animate().alpha(1f).setDuration(150);
        editorBar.animate().alpha(0f).translationY(dp(40)).setDuration(180)
                .withEndAction(() -> editorBar.setVisibility(View.GONE));
    }

    private void resizeIsland(float delta) {
        LayoutStore.Layout l = board.layout();
        float next = Math.round((l.islandSize + delta) * 10f) / 10f;
        next = Math.max(0.7f, Math.min(1.6f, next));
        if (next == l.islandSize) {
            return;
        }
        l.islandSize = next;
        createIsland(next);
        island.setPlaceholder(true);
        refreshEditorBar();
    }

    @Override
    public void onLayoutEdited() {
        refreshEditorBar();
    }

    private void refreshEditorBar() {
        LayoutStore.Layout l = board.layout();
        islandSizeView.setText(Math.round(l.islandSize * 100) + "%");
        hiddenChips.removeAllViews();
        for (final String id : LayoutStore.CARDS) {
            LayoutStore.Cell c = l.cells.get(id);
            if (c != null && !c.visible) {
                TextView chip = barButton("+ " + LayoutStore.title(id), soft, accent, () -> {
                    if (!board.showCard(id)) {
                        Toast.makeText(this, "Нет места — уменьшите другую карточку",
                                Toast.LENGTH_SHORT).show();
                    }
                });
                LinearLayout.LayoutParams lp = Ui.wrap();
                lp.rightMargin = dp(8);
                hiddenChips.addView(chip, lp);
            }
        }
    }

    // ---- dock --------------------------------------------------------------

    private View buildDock() {
        LinearLayout dockCard = card();
        dockCard.setOrientation(LinearLayout.HORIZONTAL);
        dockCard.setGravity(Gravity.CENTER_VERTICAL);
        dockCard.setPadding(dp(12), dp(8), dp(12), dp(8));

        LinearLayout editBtn = Ui.column(this);
        editBtn.setGravity(Gravity.CENTER);
        editBtn.setBackground(Ui.round(soft, dp(16)));
        final TextView editLabel = text(16, accent, true);
        editLabel.setText("✎");
        editLabel.setGravity(Gravity.CENTER);
        editBtn.addView(editLabel);
        editBtn.setOnClickListener(v -> {
            if (!editMode && car.car.state().moving()) {
                island.show("Недоступно на ходу", "Док можно менять на стоянке", HEAT, null);
                return;
            }
            editMode = !editMode;
            editLabel.setText(editMode ? "Готово" : "✎");
            renderDock();
        });
        LinearLayout.LayoutParams editParams = new LinearLayout.LayoutParams(dp(74), dp(96));
        editParams.rightMargin = dp(8);
        dockCard.addView(editBtn, editParams);

        HorizontalScrollView scroller = new HorizontalScrollView(this);
        scroller.setHorizontalScrollBarEnabled(false);
        dockRow = Ui.row(this);
        scroller.addView(dockRow);
        dockCard.addView(scroller, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.MATCH_PARENT, 1f));
        return dockCard;
    }

    private void renderDock() {
        if (dockRow == null) {
            return;
        }
        dockRow.removeAllViews();
        PackageManager pm = getPackageManager();
        List<DockStore.Entry> entries = dockStore.load();
        for (final DockStore.Entry entry : entries) {
            dockRow.addView(dockTile(pm, entry));
        }
        if (editMode) {
            dockRow.addView(addTile());
        }
    }

    private View dockTile(PackageManager pm, final DockStore.Entry entry) {
        FrameLayout holder = new FrameLayout(this);
        LinearLayout.LayoutParams holderParams = new LinearLayout.LayoutParams(dp(112), dp(104));
        holderParams.rightMargin = dp(6);
        holder.setLayoutParams(holderParams);

        LinearLayout tile = Ui.column(this);
        tile.setGravity(Gravity.CENTER);
        ImageView icon = new ImageView(this);
        try {
            icon.setImageDrawable(pm.getActivityIcon(
                    new android.content.ComponentName(entry.pkg, entry.cls)));
        } catch (Exception missing) {
            icon.setImageDrawable(new GradientDrawable());
        }
        LinearLayout.LayoutParams iconParams = new LinearLayout.LayoutParams(dp(54), dp(54));
        iconParams.bottomMargin = dp(6);
        tile.addView(icon, iconParams);
        TextView label = text(16, ink, false);
        label.setSingleLine(true);
        label.setEllipsize(TextUtils.TruncateAt.END);
        label.setGravity(Gravity.CENTER);
        label.setText(labelOf(pm, entry));
        tile.addView(label, new LinearLayout.LayoutParams(dp(108),
                ViewGroup.LayoutParams.WRAP_CONTENT));
        tile.setOnClickListener(v -> launch(entry));
        holder.addView(tile, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        if (editMode) {
            TextView remove = text(17, Color.WHITE, true);
            remove.setText("×");
            remove.setGravity(Gravity.CENTER);
            GradientDrawable badge = new GradientDrawable();
            badge.setColor(Color.parseColor("#e0564e"));
            badge.setShape(GradientDrawable.OVAL);
            remove.setBackground(badge);
            FrameLayout.LayoutParams badgeParams =
                    new FrameLayout.LayoutParams(dp(30), dp(30), Gravity.TOP | Gravity.END);
            badgeParams.topMargin = dp(2);
            badgeParams.rightMargin = dp(6);
            remove.setLayoutParams(badgeParams);
            remove.setOnClickListener(v -> {
                dockStore.remove(entry.key());
                renderDock();
            });
            holder.addView(remove);
        }
        return holder;
    }

    private View addTile() {
        LinearLayout tile = Ui.column(this);
        tile.setGravity(Gravity.CENTER);
        GradientDrawable dashed = new GradientDrawable();
        dashed.setColor(Color.TRANSPARENT);
        dashed.setCornerRadius(dp(20));
        dashed.setStroke(dp(2), line, dp(6), dp(5));
        tile.setBackground(dashed);
        tile.addView(Ui.label(this, 30, muted, false, "+"));
        tile.addView(Ui.label(this, 15, muted, false, "Добавить"));
        tile.setOnClickListener(v -> {
            HomeFocusGuard.suppressBriefly();
            startActivityForResult(
                    new Intent(HomeActivity.this, AppPickerActivity.class), REQUEST_ADD_APP);
        });
        tile.setLayoutParams(new LinearLayout.LayoutParams(dp(112), dp(104)));
        return tile;
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQUEST_ADD_APP && resultCode == RESULT_OK && data != null) {
            String pkg = data.getStringExtra(AppPickerActivity.EXTRA_PKG);
            String cls = data.getStringExtra(AppPickerActivity.EXTRA_CLS);
            if (pkg != null && cls != null) {
                dockStore.add(new DockStore.Entry(pkg, cls));
                renderDock();
            }
        }
    }

    private void launch(DockStore.Entry entry) {
        Intent intent = new Intent(Intent.ACTION_MAIN);
        intent.addCategory(Intent.CATEGORY_LAUNCHER);
        intent.setClassName(entry.pkg, entry.cls);
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED);
        safeStart(intent);
    }

    private void safeStart(Intent intent) {
        // Opening our own screen or another app is a deliberate user action:
        // do not let the ignition focus guard pull the user back.
        HomeFocusGuard.suppressBriefly();
        try {
            startActivity(intent);
        } catch (Exception failed) {
            Toast.makeText(this, "Не удалось открыть", Toast.LENGTH_SHORT).show();
        }
    }

    private String labelOf(PackageManager pm, DockStore.Entry entry) {
        try {
            return pm.getActivityInfo(
                    new android.content.ComponentName(entry.pkg, entry.cls), 0)
                    .loadLabel(pm).toString();
        } catch (Exception missing) {
            return entry.pkg;
        }
    }

    // ---- state callbacks ---------------------------------------------------

    private void guarded(String what, Runnable action) {
        if (uiBroken) {
            return;
        }
        try {
            action.run();
        } catch (Throwable failed) {
            CrashLog.record(this, "HomeActivity." + what, failed);
        }
    }

    @Override
    public void onCarStateChanged(final CarState state) {
        runOnUiThread(() -> guarded("applyCar", () -> applyCar(state)));
    }

    private void applyCar(CarState state) {
        // Auto mode follows the car's day/night signal. The palette is chosen
        // when the activity is created, so rebuild once when that resolved
        // theme changes; otherwise the screensaver would dim while the home
        // cards kept their previous colors.
        String themeSignature = themeStore.selectedId() + "/" + themeStore.accentOverride();
        if (!themeSignature.equals(appliedThemeSig)
                || !themeStore.resolve(state).id.equals(palette.id)) {
            recreate();
            return;
        }
        tempOutsideView.setText(fmt(state.outsideTempC, 0, "°"));
        tempInsideView.setText(fmt(state.insideTempC, 0, "°"));

        for (int wheel = 0; wheel < 4; wheel++) {
            float bar = state.tyrePressureBar[wheel];
            float temp = state.tyreTempC[wheel];
            tyrePressure[wheel].setText(fmt(bar, 1, ""));
            tyrePressure[wheel].setTextColor(CarState.tyrePressureBad(bar) ? WARN : ink);
            boolean hot = !Float.isNaN(temp) && temp > 75f;
            tyreSub[wheel].setText(Float.isNaN(temp) ? "бар" : "бар · " + fmt(temp, 0, "°"));
            tyreSub[wheel].setTextColor(hot ? WARN : muted);
        }

        String mode = CarRepository.driveModeName(state.driveMode);
        driveModeView.setVisibility(mode == null ? View.GONE : View.VISIBLE);
        if (mode != null) {
            driveModeView.setText(mode);
        }

        applyLightState(state);
        applyDriveModeCard(state);

        batteryView.setText(fmt(state.batteryVoltage, 1, " В"));
        boolean lowBattery = !Float.isNaN(state.batteryVoltage) && state.batteryVoltage > 1f
                && state.batteryVoltage < 11.5f;
        batteryView.setTextColor(lowBattery ? WARN : ink);
        coolantView.setText(fmt(state.coolantTempC, 0, "°C"));
        coolantView.setTextColor(!Float.isNaN(state.coolantTempC)
                && state.coolantTempC >= 105f ? WARN : ink);
        odoView.setText(fmtThousands(state.odometerKm));

        float dist = state.tripDistanceKm;
        tripDistView.setText(fmtPos(dist, !Float.isNaN(dist) && dist >= 100f ? 0 : 1, ""));
        tripTimeView.setText(fmtDuration(state.tripDriveMinutes));
        tripSpeedView.setText(fmtPos(state.tripAvgSpeed, 0, ""));
        tripFuelView.setText(fmtPos(state.tripAvgFuel, 1, ""));
        String fuel = "Запас хода " + fmt(state.rangeKm, 0, " км");
        fuelLabelView.setText(fuel);
        boolean lowFuel = !Float.isNaN(state.fuelPercent) && state.fuelPercent >= 0f
                && state.fuelPercent <= 10f;
        fuelLabelView.setTextColor(lowFuel ? WARN : ink);
        fuelTankPctView.setText(fmt(state.fuelPercent, 0, "%"));
        fuelTank.setPercent(state.fuelPercent);
        carPanel.refresh();
        renderWheelHeat(state.wheelHeat);
        renderDoorLock(state);

        // Editing is a parked-only activity: if the car starts rolling, keep
        // what was done and get out of the way.
        if (layoutEditing && state.moving()) {
            exitEditor(true);
            island.show("Редактор закрыт", "Машина тронулась — изменения сохранены", HEAT, null);
        }
        if (editMode && state.moving()) {
            editMode = false;
            renderDock();
        }

        if (screensaverView != null) {
            screensaverView.setCarState(state);
            screensaverView.setNight(ThemeStore.isNightState(state));
        }
        evaluateParking();
    }

    /**
     * Folds car topics and phone-only debug flags into the lamp view. Debug
     * flags never override a topic that has actually delivered a value, so a
     * forgotten flag cannot fake a lamp state on a real car. All lamp state is
     * visual only (CarPanelView); there is no text caption outside the car.
     */
    private void applyLightState(CarState state) {
        ClusterLampProtocol.Snapshot lamps = car.clusterLamps.snapshot();
        boolean lowBeam = state.lowBeamKnown ? state.lowBeamLightOn
                : lamps != null ? lamps.lowBeam : CarVisualDebug.lowBeam(this);
        boolean highBeam = state.highBeamKnown ? state.highBeamLightOn
                : lamps != null ? lamps.highBeam : CarVisualDebug.highBeam(this);
        boolean leftTurn = state.leftTurnKnown ? state.leftTurnLightOn : CarVisualDebug.leftTurn(this);
        boolean rightTurn = state.rightTurnKnown ? state.rightTurnLightOn : CarVisualDebug.rightTurn(this);
        boolean hazard = state.hazardKnown ? state.hazardLightsOn : CarVisualDebug.hazard(this);
        if (carPanel == null) {
            return;
        }
        // Lamps are painted on the CAR card's car, next to the tyre pressures.
        carPanel.setLights(lowBeam, highBeam, leftTurn, rightTurn, hazard,
                lamps != null && lamps.brake);
        carPanel.setDoorDebug(!state.doorStatusKnown && CarVisualDebug.doorsOpen(this));
    }

    private void renderDoorLock(CarState state) {
        if (doorLockBadge == null) {
            return;
        }
        int lockStatus = state.doorLockKnown ? state.doorLockSts
                : CarVisualDebug.doorUnlocked(this) ? CarState.DOOR_LOCK_ALL_UNLOCKED
                        : CarState.DOOR_LOCK_INVALID;
        if (Integer.valueOf(lockStatus).equals(doorLockBadge.getTag())) {
            return;
        }
        doorLockBadge.setTag(lockStatus);
        boolean known = lockStatus != CarState.DOOR_LOCK_INVALID;
        boolean locked = lockStatus == CarState.DOOR_LOCK_ALL_LOCKED;
        int color = !known ? muted : locked ? ink : WARN;
        doorLockBadge.setImageResource(!known ? R.drawable.ic_lock_unknown
                : locked ? R.drawable.ic_lock_closed : R.drawable.ic_lock_open);
        doorLockBadge.setColorFilter(color);
        doorLockBadge.setBackground(Ui.round(known && !locked ? tint(WARN, 32) : soft,
                dp(999), dp(1), line));
        doorLockBadge.setContentDescription("Центральный замок: " + (!known ? "нет данных"
                : locked ? "заперт" : lockStatus == CarState.DOOR_LOCK_DRIVER_UNLOCKED
                        ? "разблокирована только водительская дверь" : "разблокирован"));
    }

    private void applyDriveModeCard(CarState state) {
        int debugMode = CarVisualDebug.driveMode(this);
        int shownMode = state.driveMode >= 0 ? state.driveMode : debugMode;
        String name = CarRepository.driveModeName(shownMode);
        driveCurrentView.setVisibility(name == null ? View.GONE : View.VISIBLE);
        if (name != null) {
            driveCurrentView.setText(name);
        }
        if (shownMode == lastShownDriveMode) {
            return;
        }
        lastShownDriveMode = shownMode;
        for (int index = 0; index < driveModeChips.size(); index++) {
            boolean selected = driveModeIds.get(index) == shownMode;
            TextView chip = driveModeChips.get(index);
            chip.setTextColor(selected ? accent : ink);
            chip.setBackground(Ui.round(selected ? tint(accent, 60) : soft, dp(12),
                    dp(1), selected ? accent : line));
        }
    }

    @Override
    public void onRadio(final RadioController.RadioInfo info) {
        runOnUiThread(() -> guarded("onRadio", () -> {
            String name = info.nameOf(info.freqKhz);
            radioNameView.setText(name.isEmpty() ? "Радио" : name);
            renderRadioPlay(info.playing);
            radioWaveView.setText(info.waveLabel());
            radioBandView.setText(info.band == RadioController.BAND_AM ? "AM → FM" : "FM → AM");
            radioScale.setStation(info.band, info.freqKhz, info.presets());
            boolean hasRt = info.rt != null && !info.rt.trim().isEmpty();
            radioRtView.setVisibility(hasRt ? View.VISIBLE : View.GONE);
            radioRtView.setText(hasRt ? info.rt.trim() : "");
            renderPresets(info);
        }));
    }

    @Override
    public void onTrack(MediaHub.Track track) {
        guarded("onTrack", () -> {
            sourceRow.setVisibility(track == null ? View.GONE : View.VISIBLE);
            if (track == null) {
                lastTrackPlaying = false;
                setSource(false);
                return;
            }
            srcMediaChip.setText(track.app);
            mediaTitle.setText(track.title.isEmpty() ? track.app : track.title);
            mediaArtist.setText(track.artist);
            mediaApp.setText(track.app + "  ›");
            if (track.art != null) {
                mediaArt.setImageBitmap(track.art);
            } else {
                mediaArt.setImageDrawable(null);
            }
            mediaPlayBtn.setType(track.playing ? MediaButton.PAUSE : MediaButton.PLAY);
            // A player that just started playing takes the card over.
            if (track.playing && !lastTrackPlaying) {
                setSource(true);
            } else {
                setSource(showMedia);
            }
            lastTrackPlaying = track.playing;
        });
    }

    @Override
    public void onSeats(final SeatHeatController.Seats state) {
        runOnUiThread(() -> guarded("onSeats", this::bindSeats));
    }

    @Override
    public void onEvent(Car.Event event) {
        guarded("onEvent", () -> {
            // A warning must not be hidden behind the parking screen.
            if (screensaverVisible && event.level >= Car.Event.WARN) {
                hideScreensaverNow();
            }
            int color = event.level == Car.Event.CRITICAL ? WARN
                    : event.level == Car.Event.WARN ? HEAT : accent;
            island.show(event.title, event.subtitle, color, event.sticky ? event.key : null);
        });
    }

    @Override
    public void onResolved(String key) {
        guarded("onResolved", () -> island.resolve(key));
    }

    /** Sample notifications, one after another, including a sticky critical one. */
    private void runIslandDemo() {
        island.clear();
        island.show("Открыта дверь", "Передняя левая", HEAT, null);
        island.show("Автоподогрев включён", "Снаружи −8° · водитель, уровень 3", accent, null);
        island.show("Европа Плюс", "FM · 106,2 МГц", accent, null);
        island.show("Давление в шинах", "Задняя правая · 1,6 бар", WARN, "demo_tyre");
        // The critical one stays as a red marker; "fix" it after 40 s.
        clock.postDelayed(() -> island.resolve("demo_tyre"), 40_000L);
    }

    @Override
    public void onWeather(final WeatherService.WeatherData data) {
        runOnUiThread(() -> guarded("onWeather", () -> {
            lastWeather = data;
            weatherTempView.setText(fmt(data.temp, 0, "°"));
            weatherGlyphView.setText(WeatherService.glyph(data.code));
            String desc = WeatherService.describe(data.code);
            if (!Float.isNaN(data.apparent)) {
                desc += "\nощущается " + fmt(data.apparent, 0, "°");
            }
            weatherDescView.setText(desc);
            String place = data.place != null && !data.place.isEmpty() ? data.place : "Погода";
            if (!Float.isNaN(data.wind)) {
                place += " · ветер " + fmt(data.wind, 0, " км/ч");
            }
            weatherPlaceView.setText(place);
            if (screensaverView != null) {
                screensaverView.setWeather(data);
            }
        }));
    }

    private void updateClock() {
        if (clockView == null) {
            return;
        }
        Date now = new Date();
        clockView.setText(new SimpleDateFormat("HH:mm", Locale.getDefault()).format(now));
        String pattern = Ui.isPortrait(this) ? "EE, d MMM" : "EEEE, d MMMM";
        dateView.setText(new SimpleDateFormat(pattern, new Locale("ru")).format(now));
        if (screensaverView != null) {
            screensaverView.refreshClock();
        }
    }

    // ---- view helpers ------------------------------------------------------

    private LinearLayout card() {
        LinearLayout view = Ui.column(this);
        view.setBackground(Ui.round(cardColor, dp(22), dp(1), line));
        int pad = dp(16);
        view.setPadding(pad, dp(12), pad, dp(12));
        return view;
    }

    /**
     * Puts a card into the scaling wrapper used by the editor. The card's own
     * background (including the season tint of the weather card) moves to the
     * wrapper, so the rounded frame stays full-size while only the content is
     * scaled. Padding stays inside and therefore scales with the content.
     */
    private View scaledCard(View card) {
        CardScaler scaler = new CardScaler(this);
        android.graphics.drawable.Drawable background = card.getBackground();
        card.setBackground(null);
        if (background != null) {
            scaler.setBackground(background);
        }
        scaler.addView(card, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        return scaler;
    }

    private TextView cardTitle(String title) {
        TextView view = text(21, ink, true);
        view.setText(title);
        LinearLayout.LayoutParams params = Ui.matchW(ViewGroup.LayoutParams.WRAP_CONTENT);
        params.bottomMargin = dp(4);
        view.setLayoutParams(params);
        return view;
    }

    private TextView statTile(LinearLayout parent, String label, boolean last) {
        LinearLayout tile = Ui.column(this);
        tile.setBackground(Ui.round(soft, dp(14)));
        int pad = dp(10);
        tile.setPadding(pad, dp(6), pad, dp(6));
        tile.addView(Ui.label(this, 15, muted, false, label));
        TextView value = text(24, ink, true);
        value.setText("—");
        value.setSingleLine(true);
        tile.addView(value);
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        params.topMargin = dp(6);
        if (!last) {
            params.rightMargin = dp(8);
        }
        parent.addView(tile, params);
        return value;
    }

    private TextView bigStat(LinearLayout parent, String label) {
        LinearLayout tile = Ui.column(this);
        TextView value = text(30, ink, true);
        value.setText("—");
        value.setSingleLine(true);
        value.setIncludeFontPadding(false);
        tile.addView(value);
        tile.addView(Ui.label(this, 15, muted, false, label));
        parent.addView(tile, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        return value;
    }

    private static int tint(int color, int alpha) {
        return Color.argb(alpha, Color.red(color), Color.green(color), Color.blue(color));
    }

    private TextView text(int sizeSp, int color, boolean bold) {
        return Ui.text(this, sizeSp, color, bold);
    }

    private TextView pill(String label, final Runnable action) {
        TextView view = text(19, ink, true);
        view.setText(label);
        view.setGravity(Gravity.CENTER);
        int padH = dp(16);
        view.setPadding(padH, dp(10), padH, dp(10));
        view.setBackground(Ui.round(soft, dp(999)));
        view.setOnClickListener(v -> action.run());
        return view;
    }

    private View spacer(int height) {
        View view = new View(this);
        view.setLayoutParams(Ui.matchW(height));
        return view;
    }

    /** Height 0 keeps this a pure horizontal gap (a WRAP View would fill the row). */
    private View spacerH(int width) {
        View view = new View(this);
        view.setLayoutParams(new LinearLayout.LayoutParams(width, 0));
        return view;
    }

    private LinearLayout.LayoutParams rowParams(int height, float weight) {
        return new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, height, weight);
    }

    private int dp(float value) {
        return Ui.dp(this, value);
    }

    private static String fmt(float value, int digits, String suffix) {
        if (Float.isNaN(value)) {
            return "—";
        }
        String number = digits == 0
                ? String.valueOf(Math.round(value))
                : String.format(Locale.US, "%." + digits + "f", value).replace('.', ',');
        return number + suffix;
    }

    /** 123456 → "123 456" so a six-digit odometer reads at a glance. */
    private static String fmtThousands(float value) {
        if (Float.isNaN(value)) {
            return "—";
        }
        return String.format(Locale.US, "%,d", Math.round(value)).replace(',', ' ');
    }

    /** Like {@link #fmt} but negative reads as "—" (trip computer reports −1 when parked). */
    private static String fmtPos(float value, int digits, String suffix) {
        if (Float.isNaN(value) || value < 0f) {
            return "—";
        }
        return fmt(value, digits, suffix);
    }

    private static String fmtDuration(float minutes) {
        if (Float.isNaN(minutes) || minutes < 0f) {
            return "—";
        }
        int total = Math.round(minutes);
        return (total / 60) + ":" + String.format(Locale.US, "%02d", total % 60);
    }
}
