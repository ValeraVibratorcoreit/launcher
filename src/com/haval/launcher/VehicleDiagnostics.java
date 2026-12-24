package com.haval.launcher;

import java.util.Arrays;
import java.util.List;

final class VehicleDiagnostics {
    private static final String BRAKE_PEDAL = "car.basic.brake_pedal";
    static final List<String> EXTRA_TOPICS = Arrays.asList(BRAKE_PEDAL);

    private static final List<String> TRACE_TOPICS = Arrays.asList(
            BRAKE_PEDAL,
            CarRepository.DOOR_LOCK_STATUS, CarRepository.LOW_BEAM,
            CarRepository.HIGH_BEAM, CarRepository.LEFT_TURN, CarRepository.RIGHT_TURN,
            CarRepository.HAZARD, WheelKeys.TOPIC);

    private VehicleDiagnostics() {}

    static void recordTopic(String id, String value) {
        if (TRACE_TOPICS.contains(id)) {
            EventJournal.record("сигнал ГУ", id + " = " + value);
        }
    }

    static void markStart(Car car) {
        EventJournal.record("замер", "Начало ручной проверки");
        for (String id : TRACE_TOPICS) {
            String value = car.hub.value(id);
            EventJournal.record("снимок", id + " = " + (value == null ? "—" : value));
        }
        EventJournal.record("снимок", "Стопы FDBus: " + car.clusterLamps.status());
    }
}
