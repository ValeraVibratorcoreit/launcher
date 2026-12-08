package com.haval.launcher;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Watches {@link CarState} for problems and turns transitions into island
 * events. An alert is announced when it becomes active; a flapping one (fuel at
 * 10↔11 %) at most once a minute. Critical alerts are sticky: after the
 * announcement the island keeps a red marker until the condition clears.
 *
 * <p>Speed matters: an open door or an unbuckled belt is a reminder while
 * parked and a critical alert once the car rolls (a separate key, so it is
 * announced again when driving starts). Thresholds match the Split cluster
 * warnings (diag/NotifWheel).
 *
 * <p>Also announces station changes made outside this app (steering-wheel
 * buttons) and seat-heat changes made with the car's own buttons.
 */
public final class AlertMonitor implements CarRepository.Listener,
        RadioController.Listener, SeatHeatController.ChangeListener {

    private static final long REANNOUNCE_MS = 60_000L;
    private static final long STATION_SETTLE_MS = 1500L;
    private static final long USER_ACTION_GRACE_MS = 4000L;

    private static final String[] WHEELS = {
            "Передняя левая", "Передняя правая", "Задняя левая", "Задняя правая"};

    private static final String[] BELT_SEATS = {"Водитель", "Передний пассажир",
            "Сзади слева", "Сзади по центру", "Сзади справа"};

    private final Car car;
    private final Map<String, Car.Event> active = new LinkedHashMap<String, Car.Event>();
    private final Map<String, Long> lastAnnounced = new HashMap<String, Long>();
    private int lastFreq = -1;
    private int lastBand = -1;
    private final Runnable announceStation = this::announceStation;

    AlertMonitor(Car car) {
        this.car = car;
        car.mainHandler().post(() -> {
            car.car.addListener(this);
            car.radio.addListener(this);
            car.seats.addChangeListener(this);
        });
    }

    @Override
    public void onCarStateChanged(final CarState state) {
        final List<Car.Event> now = collect(state);
        car.mainHandler().post(() -> diff(now));
    }

    private void diff(List<Car.Event> now) {
        long t = System.currentTimeMillis();
        Map<String, Car.Event> next = new LinkedHashMap<String, Car.Event>();
        for (Car.Event e : now) {
            next.put(e.key, e);
            if (active.containsKey(e.key)) {
                continue;
            }
            Long last = lastAnnounced.get(e.key);
            if (last != null && t - last < REANNOUNCE_MS && !e.sticky) {
                continue;
            }
            lastAnnounced.put(e.key, t);
            car.post(e);
        }
        for (String key : active.keySet()) {
            if (!next.containsKey(key) && active.get(key).sticky) {
                car.resolveKey(key);
            }
        }
        active.clear();
        active.putAll(next);
    }

    /** Re-sends sticky alerts that are still active to a newly attached screen. */
    void replayActiveSticky(Car.EventListener listener) {
        for (Car.Event e : active.values()) {
            if (e.sticky) {
                listener.onEvent(e);
            }
        }
    }

    private static Car.Event warn(String key, String title, String sub) {
        return new Car.Event(key, title, sub, Car.Event.WARN, false);
    }

    private static Car.Event critical(String key, String title, String sub) {
        return new Car.Event(key, title, sub, Car.Event.CRITICAL, true);
    }

    static List<Car.Event> collect(CarState s) {
        List<Car.Event> out = new ArrayList<Car.Event>();
        boolean moving = s.moving();
        List<String> doors = new ArrayList<String>();
        for (int i = 0; i < 4; i++) {
            if (s.doorOpen[i]) {
                doors.add(WHEELS[i]);
            }
        }
        if (!doors.isEmpty()) {
            String title = doors.size() > 1 ? "Открыты двери" : "Открыта дверь";
            String sub = android.text.TextUtils.join(", ", doors);
            out.add(moving ? critical("door_moving", title + " на ходу!", sub)
                    : warn("door", title, sub));
        }
        if (s.doorOpen[5]) {
            out.add(moving ? critical("trunk_moving", "Открыт багажник на ходу!", "Остановитесь")
                    : warn("trunk", "Открыт багажник", "Закройте перед поездкой"));
        }
        if (s.doorOpen[4]) {
            out.add(critical("hood", "Открыт капот", moving ? "Остановитесь" : "Закройте перед поездкой"));
        }
        if (s.anyBeltUnbuckled()) {
            List<String> seats = new ArrayList<>();
            for (int i = 0; i < s.beltUnbuckled.length; i++) {
                if (s.beltUnbuckled[i]) {
                    seats.add(BELT_SEATS[i]);
                }
            }
            String positions = android.text.TextUtils.join(", ", seats);
            out.add(moving ? critical("belt_moving", "Пристегнитесь!", positions)
                    : warn("belt", "Не пристёгнут ремень", positions));
        }
        for (int i = 0; i < 4; i++) {
            float bar = s.tyrePressureBar[i];
            if (CarState.tyrePressureBad(bar)) {
                out.add(critical("tyre", "Давление в шинах",
                        WHEELS[i] + " · " + fmt(bar, 1) + " бар"));
                break;
            }
        }
        if (!Float.isNaN(s.fuelPercent) && s.fuelPercent >= 0f && s.fuelPercent <= 10f) {
            out.add(warn("fuel", "Мало топлива", "Запас хода " + fmt(s.rangeKm, 0) + " км"));
        }
        if (!Float.isNaN(s.coolantTempC) && s.coolantTempC >= 105f) {
            out.add(critical("coolant", "Перегрев двигателя",
                    "Охлаждающая жидкость " + fmt(s.coolantTempC, 0) + "°C"));
        }
        if (!Float.isNaN(s.batteryVoltage) && s.batteryVoltage > 1f && s.batteryVoltage < 11.5f) {
            out.add(warn("battery", "Низкое напряжение АКБ", fmt(s.batteryVoltage, 1) + " В"));
        }
        if (s.washerLow()) {
            out.add(warn("washer", "Долейте омыватель", "Низкий уровень жидкости"));
        }
        if (!Float.isNaN(s.outsideTempC) && s.outsideTempC >= -3f && s.outsideTempC <= 3f) {
            out.add(warn("ice", "Возможен гололёд",
                    "Снаружи " + fmt(s.outsideTempC, 0) + "° — дорога может быть скользкой"));
        }
        return out;
    }

    // ---- radio: station changed from the wheel buttons ----------------------

    @Override
    public void onRadio(RadioController.RadioInfo info) {
        final int freq = info.freqKhz;
        final int band = info.band;
        car.mainHandler().post(() -> {
            if (freq <= 0 || (freq == lastFreq && band == lastBand)) {
                return;
            }
            boolean first = lastFreq < 0;
            lastFreq = freq;
            lastBand = band;
            car.mainHandler().removeCallbacks(announceStation);
            if (first) {
                return;
            }
            car.mainHandler().postDelayed(announceStation, STATION_SETTLE_MS);
        });
    }

    private void announceStation() {
        RadioController.RadioInfo info = car.radio.info();
        if (System.currentTimeMillis() - car.radio.lastUserActionMs() < USER_ACTION_GRACE_MS) {
            return;
        }
        String name = info.nameOf(info.freqKhz);
        car.post(new Car.Event("radio", name.isEmpty() ? "Радио" : name, info.waveLabel(),
                Car.Event.INFO, false));
    }

    // ---- seats: changed with the car's own buttons --------------------------

    @Override
    public void onSeatChanged(boolean driver, int level, int origin) {
        if (origin != SeatHeatController.BY_CAR) {
            return;
        }
        car.post(new Car.Event("seat", "Подогрев " + (driver ? "водителя" : "пассажира"),
                level == 0 ? "Выключен" : "Уровень " + level, Car.Event.INFO, false));
    }

    private static String fmt(float value, int digits) {
        if (Float.isNaN(value)) {
            return "—";
        }
        if (digits == 0) {
            return String.valueOf(Math.round(value));
        }
        return String.format(java.util.Locale.US, "%." + digits + "f", value).replace('.', ',');
    }
}
