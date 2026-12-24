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
 *       music, weather, trip. The grid button opens the layout editor.</li>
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
    private static final int DOCK_HEIGHT = 94;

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
    private boolean dockEditing;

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
    private final TyreGauge[] tyres = new TyreGauge[4];
    private View dockDone, dockAdd;
    private final android.graphics.Rect dockBounds = new android.graphics.Rect();
    private boolean closingDock;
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
    private SplitCard splitCard;
    private static boolean firstHome = true;
    private boolean autoPending;

    private void cancelAutoPair() {
        autoPending = false;
        clock.removeCallbacks(autoPair);
    }

    private void startPairIfIdle() {
        if (hasWindowFocus() && !isFinishing() && !isDestroyed() && !isInMultiWindowMode()
                && !layoutEditing && !dockEditing && !screensaverVisible && !island.hasSticky()
                && !car.car.state().moving() && !HomeFocusGuard.suppressed()) {
            SplitLaunchActivity.open(this, true);
        }
    }

    private final Runnable autoPair = this::startPairIfIdle;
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
            if (autoPending) {
                autoPending = false;
                clock.postDelayed(autoPair, 1800L);
            }
        } else if (hadWindowFocus) {
            cancelAutoPair();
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
            splitCard.refresh();
            if (firstHome) {
                firstHome = false;
                autoPending = new SplitPair(this).automatic();
            }
        }
    }

    @Override
    protected void onPause() {
        cancelAutoPair();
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
            cancelAutoPair();
            SplitService.cancelPending();
            // A tap means the person is using the screen: do not pull it back.
            HomeFocusGuard.suppressBriefly();
            parkedSinceMs = SystemClock.elapsedRealtime();
            closingDock = dockEditing && dockView.getGlobalVisibleRect(dockBounds)
                    && !dockBounds.contains((int) event.getRawX(), (int) event.getRawY());
            if (closingDock) setDockEditing(false);
        }
        // Dismiss without launching a card or operating a control underneath.
        if (closingDock) {
            if (event.getActionMasked() == MotionEvent.ACTION_UP
                    || event.getActionMasked() == MotionEvent.ACTION_CANCEL) closingDock = false;
            return true;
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
        dockEditing = false;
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
        // Active alerts are replayed on start. A resolved alert must not survive
        // in the old island if the resolution arrived while Home was hidden.
        island.reset();
        startSafely("weather.stop", weather::stop);
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        cancelAutoPair();
        SplitService.cancelPending();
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
        if (dockEditing) {
            setDockEditing(false);
        } else if (layoutEditing) {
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
        if (dockEditing || layoutEditing || !ScreensaverConfig.enabled(this)) {
            parkedSinceMs = -1L;
            hideScreensaverNow();
            return;
        }
        float speed = car.car.state().speedKmh;
        // The editor's walking-pace threshold is too high for the parking clock.
        if (island.hasSticky() || (!Float.isNaN(speed) && speed != 0f)) {
            parkedSinceMs = -1L;
            hideScreensaverNow();
            return;
        }
        if (Float.isNaN(speed) && !ScreensaverConfig.debugParked(this)) {
            // Keep a manually opened preview on a phone without vehicle data.
            parkedSinceMs = -1L;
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
        if (layoutEditing || dockEditing || island.hasSticky()
                || (!Float.isNaN(state.speedKmh) && state.speedKmh != 0f)) return;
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
        board.addCard(LayoutStore.CAR, scaledCard(buildCarCard(), 274, 260));
        board.addCard(LayoutStore.RADIO, scaledCard(buildRadioCard(), 280, 278));
        board.addCard(LayoutStore.WEATHER, scaledCard(buildWeatherCard(), 280, 84));
        board.addCard(LayoutStore.TRIP, scaledCard(buildTripCard(), 274, 158));
        board.addCard(LayoutStore.DRIVE, scaledCard(buildDriveCard(), 350, 155));
        splitCard = new SplitCard(this, palette);
        board.addCard(LayoutStore.SPLIT, scaledCard(splitCard, 320, 218));
        board.setLayout(layoutStore.load());
        board.setListener(this);
        root.addView(board, rowParams(0, 1f));
        root.addView(spacer(dp(10)));
        dockView = buildDock();
        LinearLayout.LayoutParams dockParams = rowParams(dp(DOCK_HEIGHT), 0f);
        dockParams.gravity = Gravity.CENTER_HORIZONTAL;
        dockParams.width = ViewGroup.LayoutParams.WRAP_CONTENT;
        root.addView(dockView, dockParams);

        frame = new FrameLayout(this);
        frame.setBackground(new Wallpaper(palette));
        frame.addView(root, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        editorBar = buildEditorBar();
        // Empty areas between buttons must not pass taps to hidden dock apps.
        editorBar.setClickable(true);
        FrameLayout.LayoutParams barP = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                dp(DOCK_HEIGHT),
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
        boolean replacing = island != null;
        if (replacing) {
            frame.removeView(island);
        }
        island = new IslandView(this, size);
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(island.pillHeight(),
                island.pillHeight(), Gravity.TOP | Gravity.CENTER_HORIZONTAL);
        frame.addView(island, lp);
        island.setOnTouchListener(new IslandDrag());
        if (replacing) {
            island.setPlaceholder(true);
            car.alerts.replayActiveSticky(this);
        }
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
        float width = getResources().getDisplayMetrics().widthPixels * 100f / dp(100);
        boolean narrow = width < 870;
        clockView = text(37, ink, true);
        clockView.setSingleLine(true);
        clockView.setIncludeFontPadding(false);
        dateView = text(14, ink, false);
        dateView.setSingleLine(true);
        dateView.setEllipsize(TextUtils.TruncateAt.END);
        LinearLayout clockBox = Ui.column(this);
        clockBox.addView(clockView, Ui.wrap());
        clockBox.addView(dateView, Ui.wrap());
        clockBox.setOnLongClickListener(v -> {
            runIslandDemo();
            return true;
        });

        LinearLayout header = Ui.row(this);
        if (!narrow) {
            header.addView(buildSeatPill(true));
            header.addView(spacerH(dp(14)));
        }
        header.addView(clockBox, Ui.weightW(1));
        LinearLayout temperatures = Ui.row(this);
        temperatures.setBackground(Ui.surface(this, palette, 19));
        temperatures.setPadding(dp(14), dp(5), dp(14), dp(5));
        tempOutsideView = temperature(temperatures, "Снаружи");
        temperatures.addView(spacerH(dp(12)));
        temperatures.addView(divider());
        temperatures.addView(spacerH(dp(12)));
        tempInsideView = temperature(temperatures, "Салон");
        if (width >= 540) header.addView(temperatures);
        LinearLayout actions = Ui.row(this);
        actions.setBackground(Ui.surface(this, palette, 19));
        actions.addView(tool(R.drawable.ic_layout, "Редактор экрана", this::enterEditor));
        actions.addView(tool(R.drawable.ic_stats, "Статистика",
                () -> safeStart(new Intent(this, StatsActivity.class))));
        actions.addView(tool(R.drawable.ic_diagnostics, "Диагностика",
                () -> safeStart(new Intent(this, DiagnosticsActivity.class))));
        actions.addView(tool(R.drawable.ic_settings, "Настройки",
                () -> safeStart(new Intent(this, SettingsActivity.class))));
        header.addView(spacerH(dp(10)));
        header.addView(actions);
        if (!narrow) {
            header.addView(spacerH(dp(12)));
            header.addView(buildSeatPill(false));
            return header;
        }
        LinearLayout column = Ui.column(this);
        column.addView(header, Ui.matchW(ViewGroup.LayoutParams.WRAP_CONTENT));
        LinearLayout seats = Ui.row(this);
        seats.addView(buildSeatPill(true));
        seats.addView(new View(this), new LinearLayout.LayoutParams(0, 0, 1));
        if (width < 540) {
            seats.addView(temperatures);
            seats.addView(new View(this), new LinearLayout.LayoutParams(0, 0, 1));
        }
        seats.addView(buildSeatPill(false));
        LinearLayout.LayoutParams lp = Ui.matchW(ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(6);
        column.addView(seats, lp);
        return column;
    }

    private TextView temperature(LinearLayout parent, String title) {
        LinearLayout col = Ui.column(this);
        col.setGravity(Gravity.CENTER_HORIZONTAL);
        col.addView(Ui.label(this, 12, muted, false, title));
        TextView value = text(20, ink, true);
        value.setIncludeFontPadding(false);
        col.addView(value);
        parent.addView(col, Ui.wrap());
        return value;
    }

    private View tool(int icon, String name, Runnable handler) {
        ImageView button = Ui.icon(this, icon, ink, 48);
        int p = dp(12);
        button.setPadding(p, p, p, p);
        button.setContentDescription(name);
        button.setTooltipText(name);
        button.setBackground(new android.graphics.drawable.RippleDrawable(
                android.content.res.ColorStateList.valueOf(tint(accent, 60)), null,
                Ui.round(Color.WHITE, dp(16))));
        button.setOnClickListener(v -> handler.run());
        return button;
    }

    /**
     * Compact seat-heating control: seat icon + seat name + three level bars.
     * Tap steps 0→1→2→3→0, long-press switches straight off.
     */
    private View buildSeatPill(final boolean driver) {
        final LinearLayout pill = Ui.row(this);
        pill.setGravity(Gravity.CENTER_VERTICAL);
        int ph = dp(14);
        pill.setPadding(ph, dp(9), ph, dp(9));
        final ImageView flame = Ui.icon(this, R.drawable.ic_seat, muted, 25);
        pill.addView(flame);
        pill.addView(spacerH(dp(8)));
        LinearLayout col = Ui.column(this);
        final TextView name = text(14, muted, true);
        name.setText(driver ? "Водитель" : "Пассажир");
        name.setSingleLine(true);
        col.addView(name, Ui.wrap());
        LinearLayout bars = Ui.row(this);
        final View[] seg = new View[SeatHeatController.MAX_LEVEL];
        for (int i = 0; i < seg.length; i++) {
            seg[i] = new View(this);
            LinearLayout.LayoutParams sp = new LinearLayout.LayoutParams(dp(18), dp(4));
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
            pill.setBackground(on ? Ui.round(Ui.mix(cardColor, HEAT, .18f), dp(19), dp(1), HEAT)
                    : Ui.surface(this, palette, 19));
            pill.setContentDescription("Подогрев сиденья, " + name.getText() + ", уровень " + level);
            flame.setColorFilter(on ? HEAT : muted);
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
        titleRow.addView(Ui.badge(this, R.drawable.ic_car, 0xff1976eb));
        titleRow.addView(spacerH(dp(8)));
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
        card.setOnClickListener(v -> safeStart(new Intent(this, StatsActivity.class)
                .putExtra(StatsActivity.EXTRA_TAB, StatsActivity.TAB_HEALTH)));
        card.addView(titleRow);

        // Keep the front and rear readings aligned with their wheels.
        LinearLayout body = Ui.row(this);
        body.setGravity(Gravity.CENTER_VERTICAL);
        body.addView(tyreColumn(0, 2));
        carPanel = new CarPanelView(this, car.car.state());
        carPanel.setPalette(palette);
        carPanel.setOnClickListener(v -> card.performClick());
        carPanel.setOnLongClickListener(v -> {
            carPanel.toggleDemo();
            return true;
        });
        body.addView(carPanel, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.MATCH_PARENT, 1f));
        body.addView(tyreColumn(1, 3));
        card.addView(body, Ui.weightV(1f));

        // No text caption under the car: low/high beam, indicators and hazard
        // are all painted on the silhouette by CarPanelView, next to the TPMS
        // blocks. A text summary outside the car was redundant and noisy.

        LinearLayout stats = Ui.row(this);
        stats.setBackground(Ui.round(Ui.alpha(soft, 184), dp(16)));
        batteryView = statTile(stats, "АКБ", false);
        coolantView = statTile(stats, "Мотор", false);
        odoView = statTile(stats, "Пробег, км", true);
        card.addView(stats, Ui.matchW(ViewGroup.LayoutParams.WRAP_CONTENT));
        return card;
    }

    private View tyreColumn(int front, int rear) {
        LinearLayout col = Ui.column(this);
        for (int wheel : new int[]{front, rear}) {
            tyres[wheel] = new TyreGauge(this, palette, wheel, true);
            col.addView(tyres[wheel], Ui.weightV(1));
        }
        col.setLayoutParams(new LinearLayout.LayoutParams(dp(83), ViewGroup.LayoutParams.MATCH_PARENT));
        return col;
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
        top.addView(Ui.badge(this, R.drawable.ic_radio, 0xffe54765));
        top.addView(spacerH(dp(8)));
        radioNameView = text(20, ink, true);
        radioNameView.setText("Радио");
        radioNameView.setSingleLine(true);
        radioNameView.setEllipsize(TextUtils.TruncateAt.END);
        top.addView(radioNameView, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        radioBandView = text(15, accent, true);
        radioBandView.setText("FM / AM");
        int ph = dp(14);
        radioBandView.setPadding(ph, dp(6), ph, dp(6));
        radioBandView.setBackground(Ui.round(soft, dp(999)));
        radioBandView.setOnClickListener(v -> car.radio.toggleBand());
        top.addView(radioBandView);
        info.addView(top, Ui.matchW(ViewGroup.LayoutParams.WRAP_CONTENT));

        LinearLayout waveRow = Ui.row(this);
        radioWaveView = text(Ui.isPortrait(this) ? 22 : 29, accent, true);
        radioWaveView.setText("FM · — МГц");
        radioWaveView.setSingleLine(true);
        radioWaveView.setAutoSizeTextTypeUniformWithConfiguration(dp(14), dp(26), 1,
                android.util.TypedValue.COMPLEX_UNIT_PX);
        waveRow.addView(radioWaveView, new LinearLayout.LayoutParams(0, dp(34), 1f));
        waveRow.addView(spacerH(dp(8)));
        waveRow.addView(Ui.label(this, 14, muted, false, "Станции ›"));
        LinearLayout.LayoutParams wave = Ui.matchW(ViewGroup.LayoutParams.WRAP_CONTENT);
        wave.topMargin = dp(2);
        info.addView(waveRow, wave);
        radioScale = new RadioScaleView(this);
        radioScale.setColors(accent, muted, line);
        LinearLayout.LayoutParams scaleP = Ui.weightV(1);
        scaleP.topMargin = dp(4);
        scaleP.bottomMargin = dp(8);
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
            LinearLayout.LayoutParams params = Ui.matchW(dp(43));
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
            chip.setBackground(Ui.round(current ? tint(accent, 50) : soft, dp(14)));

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

    private View buildWeatherCard() {
        LinearLayout card = card();
        card.setGravity(Gravity.CENTER_VERTICAL);
        int season = seasonAccent();
        GradientDrawable sky = new GradientDrawable(GradientDrawable.Orientation.TL_BR,
                new int[]{palette.light ? 0xff2255a0 : 0xff182c58,
                        Ui.mix(palette.light ? 0xff2475b5 : 0xff244277, season, .22f)});
        sky.setCornerRadius(dp(25));
        sky.setStroke(Math.max(1, dp(.8f)), 0x55ffffff);
        card.setBackground(sky);
        card.setPadding(dp(13), dp(6), dp(13), dp(6));
        LinearLayout row = Ui.row(this);
        row.setGravity(Gravity.CENTER_VERTICAL);
        weatherGlyphView = text(34, Color.WHITE, false);
        weatherGlyphView.setVisibility(View.GONE);
        row.addView(weatherGlyphView);
        row.addView(spacerH(dp(10)));
        weatherTempView = text(38, Color.WHITE, true);
        weatherTempView.setText("—°");
        weatherTempView.setIncludeFontPadding(false);
        row.addView(weatherTempView);
        row.addView(spacerH(dp(10)));
        LinearLayout info = Ui.column(this);
        weatherDescView = text(14, 0xffedf5ff, false);
        weatherDescView.setMaxLines(2);
        weatherDescView.setEllipsize(TextUtils.TruncateAt.END);
        weatherPlaceView = text(16, Color.WHITE, true);
        weatherPlaceView.setSingleLine(true);
        weatherPlaceView.setEllipsize(TextUtils.TruncateAt.END);
        weatherPlaceView.setText("Погода ›");
        info.addView(weatherPlaceView);
        info.addView(weatherDescView);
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
        titleRow.addView(Ui.badge(this, R.drawable.ic_route, 0xff008f79));
        titleRow.addView(spacerH(dp(8)));
        titleRow.addView(cardTitle("Поездка"), Ui.weightW(1));
        TextView journal = text(15, accent, true);
        journal.setText("Журнал ›");
        titleRow.addView(journal, Ui.wrap());
        card.addView(titleRow, Ui.matchW(ViewGroup.LayoutParams.WRAP_CONTENT));
        card.setClickable(true);
        card.setOnClickListener(v -> safeStart(new Intent(this, LogActivity.class)));

        LinearLayout grid = Ui.row(this);
        tripDistView = bigStat(grid, "км");
        tripTimeView = bigStat(grid, "в пути");
        tripSpeedView = bigStat(grid, "км/ч");
        tripFuelView = bigStat(grid, "л/100");
        card.addView(grid, Ui.weightV(1));

        LinearLayout fuel = Ui.row(this);
        fuel.setBackground(Ui.round(Ui.alpha(soft, 184), dp(16)));
        fuel.setPadding(dp(10), dp(4), dp(10), dp(4));
        fuelTank = new FuelTankView(this);
        fuelTank.setAccent(accent);
        fuel.addView(fuelTank, new LinearLayout.LayoutParams(dp(23), dp(37)));
        fuel.addView(spacerH(dp(6)));
        fuelTankPctView = text(16, ink, true);
        fuel.addView(fuelTankPctView, Ui.wrap());
        fuel.addView(spacerH(dp(6)));
        fuelLabelView = text(16, ink, true);
        fuelLabelView.setGravity(Gravity.END | Gravity.CENTER_VERTICAL);
        fuelLabelView.setSingleLine(true);
        fuelLabelView.setAutoSizeTextTypeUniformWithConfiguration(dp(11), dp(16), 1,
                android.util.TypedValue.COMPLEX_UNIT_PX);
        fuel.addView(fuelLabelView, new LinearLayout.LayoutParams(0, dp(30), 1));
        card.addView(fuel, Ui.matchW(ViewGroup.LayoutParams.WRAP_CONTENT));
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
            island.show("Запрошен режим «" + name + "»", "Ждём подтверждения автомобиля", accent, null);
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
        int width = getResources().getDisplayMetrics().widthPixels;
        boolean narrow = width < dp(830);
        LinearLayout bar = narrow ? Ui.column(this) : Ui.row(this);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setBackground(Ui.round(cardColor, dp(22), dp(2), accent));
        bar.setElevation(dp(10));
        int pad = dp(14);
        bar.setPadding(pad, dp(4), pad, dp(4));

        LinearLayout rowA = Ui.row(this);
        LinearLayout titleCol = Ui.column(this);
        titleCol.addView(Ui.label(this, 17, ink, true, "Редактор экрана"), Ui.wrap());
        titleCol.addView(Ui.label(this, 12, muted, false,
                width >= dp(1100) ? "Свайп — прокрутка · удержание — перенос"
                        : "Удерживай для переноса"), Ui.wrap());
        rowA.addView(titleCol);
        rowA.addView(spacerH(dp(16)));
        HorizontalScrollView hs = new HorizontalScrollView(this);
        hs.setHorizontalScrollBarEnabled(false);
        hiddenChips = Ui.row(this);
        hs.addView(hiddenChips);
        rowA.addView(hs, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        LinearLayout rowB = Ui.row(this);
        rowB.addView(Ui.label(this, 15, muted, false, "Островок"));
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
            refreshEditorBar();
        }));
        rowB.addView(spacerH(dp(8)));
        rowB.addView(barButton("Отмена", soft, ink, () -> exitEditor(false)));
        rowB.addView(spacerH(dp(8)));
        rowB.addView(barButton("Готово", accent, bg, () -> exitEditor(true)));

        if (narrow) {
            bar.addView(rowA, Ui.matchW(ViewGroup.LayoutParams.WRAP_CONTENT));
            LinearLayout.LayoutParams bp = Ui.matchW(ViewGroup.LayoutParams.WRAP_CONTENT);
            bp.topMargin = dp(2);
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
        TextView b = Ui.label(this, 16, color, true, label);
        b.setSingleLine(true);
        b.setGravity(Gravity.CENTER);
        int ph = dp(12);
        b.setPadding(ph, 0, ph, 0);
        b.setHeight(dp(getResources().getDisplayMetrics().widthPixels < dp(830) ? 41 : 49));
        b.setMinWidth(dp(46));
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
        setDockEditing(false);
        layoutEditing = true;
        snapshot = board.layout().copy();
        board.setEditing(true);
        island.setPlaceholder(true);
        dockView.setVisibility(View.INVISIBLE);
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
        dockView.setVisibility(View.VISIBLE);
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
        dockCard.setPadding(dp(12), dp(4), dp(12), dp(4));
        dockCard.setBackground(Ui.surface(this, palette, 30));
        HorizontalScrollView scroller = new HorizontalScrollView(this);
        scroller.setHorizontalScrollBarEnabled(false);
        scroller.setFillViewport(true);
        dockRow = Ui.row(this);
        dockRow.setGravity(Gravity.CENTER);
        scroller.addView(dockRow);
        dockCard.addView(scroller, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.MATCH_PARENT, 1f));
        // Keep both actions in reach even with a long, horizontally scrolling dock.
        dockAdd = addTile();
        dockCard.addView(dockAdd);
        dockDone = tool(R.drawable.ic_done, "Готово", () -> setDockEditing(false));
        dockDone.setBackground(Ui.round(soft, dp(18)));
        dockCard.addView(dockDone);
        return dockCard;
    }

    private boolean dockEditable() {
        if (layoutEditing) return false;
        if (!car.car.state().moving()) return true;
        island.show("Недоступно на ходу", "Док можно менять на стоянке", HEAT, null);
        return false;
    }

    private void setDockEditing(boolean editing) {
        if (dockEditing == editing || (editing && !dockEditable())) return;
        dockEditing = editing;
        renderDock();
    }

    private void renderDock() {
        if (dockRow == null) return;
        dockRow.removeAllViews();
        PackageManager pm = getPackageManager();
        List<DockStore.Entry> entries = dockStore.load();
        for (final DockStore.Entry entry : entries) {
            dockRow.addView(dockTile(pm, entry));
        }
        dockAdd.setVisibility(dockEditing || entries.isEmpty() ? View.VISIBLE : View.GONE);
        dockDone.setVisibility(dockEditing ? View.VISIBLE : View.GONE);
    }

    private View dockTile(PackageManager pm, final DockStore.Entry entry) {
        FrameLayout holder = new FrameLayout(this);
        LinearLayout.LayoutParams holderParams = new LinearLayout.LayoutParams(dp(104), dp(84));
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
        LinearLayout.LayoutParams iconParams = new LinearLayout.LayoutParams(dp(50), dp(50));
        iconParams.bottomMargin = dp(4);
        icon.setBackground(Ui.round(Color.WHITE, dp(13)));
        icon.setClipToOutline(true);
        icon.setElevation(dp(2));
        tile.addView(icon, iconParams);
        TextView label = text(13, ink, true);
        label.setSingleLine(true);
        label.setEllipsize(TextUtils.TruncateAt.END);
        label.setGravity(Gravity.CENTER);
        label.setText(labelOf(pm, entry));
        tile.addView(label, new LinearLayout.LayoutParams(dp(100),
                ViewGroup.LayoutParams.WRAP_CONTENT));
        tile.setOnClickListener(v -> {
            if (dockEditing) setDockEditing(false);
            else launch(entry);
        });
        tile.setOnLongClickListener(v -> {
            setDockEditing(!dockEditing);
            return true;
        });
        holder.addView(tile, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        if (dockEditing) {
            TextView remove = text(17, Color.WHITE, true);
            remove.setText("×");
            remove.setContentDescription("Убрать из дока " + label.getText());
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
                if (!dockEditing || !dockEditable()) return;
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
        dashed.setCornerRadius(dp(13));
        dashed.setStroke(dp(2), line, dp(5), dp(4));
        TextView plus = Ui.label(this, 30, accent, false, "+");
        plus.setGravity(Gravity.CENTER);
        plus.setBackground(dashed);
        LinearLayout.LayoutParams iconParams = new LinearLayout.LayoutParams(dp(50), dp(50));
        iconParams.bottomMargin = dp(4);
        tile.addView(plus, iconParams);
        tile.addView(Ui.label(this, 13, ink, true, "Добавить"), Ui.wrap());
        tile.setOnClickListener(v -> {
            if (!dockEditable()) return;
            HomeFocusGuard.suppressBriefly();
            startActivityForResult(
                    new Intent(HomeActivity.this, AppPickerActivity.class), REQUEST_ADD_APP);
        });
        tile.setLayoutParams(new LinearLayout.LayoutParams(dp(104), dp(84)));
        return tile;
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (splitCard != null && splitCard.result(requestCode, resultCode, data)) return;
        if (requestCode == REQUEST_ADD_APP && resultCode == RESULT_OK && data != null) {
            String pkg = data.getStringExtra(AppPickerActivity.EXTRA_PKG);
            String cls = data.getStringExtra(AppPickerActivity.EXTRA_CLS);
            if (pkg != null && cls != null && dockEditable()) {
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
            tyres[wheel].update(state.tyrePressureBar[wheel], state.tyreTempC[wheel], false);
        }

        String mode = CarRepository.driveModeName(state.driveMode);
        driveModeView.setVisibility(mode == null ? View.GONE : View.VISIBLE);
        if (mode != null) {
            driveModeView.setText(mode);
        }

        applyLightState(state);
        applyDriveModeCard(state);

        boolean hasVoltage = Float.isFinite(state.batteryVoltage) && state.batteryVoltage > 1f;
        batteryView.setText(hasVoltage ? fmt(state.batteryVoltage, 1, " В") : "—");
        batteryView.setTextColor(hasVoltage && state.batteryVoltage < 11.5f ? WARN : ink);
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
        renderDoorLock(state);

        // Editing is a parked-only activity: if the car starts rolling, keep
        // what was done and get out of the way.
        if (layoutEditing && state.moving()) {
            exitEditor(true);
            island.show("Редактор закрыт", "Машина тронулась — изменения сохранены", HEAT, null);
        }
        if (dockEditing && state.moving()) setDockEditing(false);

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
            if (event.level >= Car.Event.WARN) {
                parkedSinceMs = SystemClock.elapsedRealtime();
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
            weatherGlyphView.setVisibility(data.code < 0 ? View.GONE : View.VISIBLE);
            weatherGlyphView.setText(WeatherService.glyph(data.code));
            String desc = WeatherService.describe(data.code);
            if (!Float.isNaN(data.apparent) && desc.length() <= 13) {
                desc += "\nощущается " + fmt(data.apparent, 0, "°");
            }
            weatherDescView.setText(desc);
            String place = data.place != null && !data.place.isEmpty() ? data.place : "Погода";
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
        view.setBackground(Ui.surface(this, palette, 25));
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
    private View scaledCard(View card, int minWidth, int minHeight) {
        CardScaler scaler = new CardScaler(this, dp(minWidth), dp(minHeight));
        android.graphics.drawable.Drawable background = card.getBackground();
        card.setBackground(null);
        if (background != null) {
            scaler.setBackground(background);
        }
        scaler.setClipToOutline(true);
        scaler.addView(card, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        return scaler;
    }

    private TextView cardTitle(String title) {
        TextView view = text(19, ink, true);
        view.setSingleLine(true);
        view.setEllipsize(TextUtils.TruncateAt.END);
        view.setText(title);
        LinearLayout.LayoutParams params = Ui.matchW(ViewGroup.LayoutParams.WRAP_CONTENT);
        params.bottomMargin = dp(4);
        view.setLayoutParams(params);
        return view;
    }

    private TextView statTile(LinearLayout parent, String label, boolean last) {
        LinearLayout tile = Ui.column(this);
        tile.setPadding(dp(3), dp(5), dp(3), dp(5));
        tile.setGravity(Gravity.CENTER);
        tile.addView(Ui.label(this, 13, muted, false, label), Ui.wrap());
        TextView value = text(19, ink, true);
        value.setText("—");
        value.setSingleLine(true);
        value.setGravity(Gravity.CENTER);
        value.setAutoSizeTextTypeUniformWithConfiguration(dp(11), dp(19), 1,
                android.util.TypedValue.COMPLEX_UNIT_PX);
        tile.addView(value, Ui.matchW(dp(25)));
        parent.addView(tile, Ui.weightW(1));
        if (!last) parent.addView(divider());
        return value;
    }

    private TextView bigStat(LinearLayout parent, String label) {
        LinearLayout tile = Ui.column(this);
        tile.setGravity(Gravity.CENTER);
        TextView value = text(24, ink, true);
        value.setGravity(Gravity.CENTER);
        value.setText("—");
        value.setSingleLine(true);
        value.setIncludeFontPadding(false);
        value.setAutoSizeTextTypeUniformWithConfiguration(dp(11), dp(24), 1,
                android.util.TypedValue.COMPLEX_UNIT_PX);
        value.setPadding(dp(2), 0, dp(2), 0);
        tile.addView(value, Ui.matchW(dp(31)));
        tile.addView(Ui.label(this, 13, muted, false, label), Ui.wrap());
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
