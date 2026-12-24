package com.haval.launcher;

/**
 * Tolerant parsers for the string-array telemetry the GWM adapter returns.
 *
 * <p>The adapter hands back values such as {@code "[2.4,18.0,2.3,17.0]"} or
 * {@code "[1,0,0,0,0,0]"}. A malformed token becomes {@code NaN} on its own
 * slot so that neighbouring indices never shift — the same contract the GWM
 * Split reconstruction (NotifWheel.parseFloatArray) relies on.
 */
final class Parsing {

    private Parsing() {
    }

    static float[] floatArray(String raw) {
        if (raw == null) {
            return new float[0];
        }
        String trimmed = raw.trim();
        if (trimmed.startsWith("[")) {
            trimmed = trimmed.substring(1);
        }
        if (trimmed.endsWith("]")) {
            trimmed = trimmed.substring(0, trimmed.length() - 1);
        }
        trimmed = trimmed.trim();
        if (trimmed.isEmpty()) {
            return new float[0];
        }
        String[] tokens = trimmed.split(",");
        float[] out = new float[tokens.length];
        for (int index = 0; index < tokens.length; index++) {
            out[index] = parseOne(tokens[index]);
        }
        return out;
    }

    static float parseOne(String token) {
        if (token == null) {
            return Float.NaN;
        }
        String cleaned = token.trim();
        if (cleaned.isEmpty()) {
            return Float.NaN;
        }
        try {
            float value = Float.parseFloat(cleaned);
            return isFinite(value) ? value : Float.NaN;
        } catch (NumberFormatException notANumber) {
            return Float.NaN;
        }
    }

    static float firstFloat(String raw, float fallback) {
        float[] values = floatArray(raw);
        if (values.length == 0 || Float.isNaN(values[0])) {
            return fallback;
        }
        return values[0];
    }

    static boolean isFinite(float value) {
        return !Float.isNaN(value) && !Float.isInfinite(value);
    }
}
