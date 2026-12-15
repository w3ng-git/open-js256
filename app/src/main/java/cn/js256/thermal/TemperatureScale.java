package cn.js256.thermal;

/** Palette limits are in the same Kelvin × 16 units as the temperature plane. */
final class TemperatureScale {
    private static final float MIN_SPAN = 4 * 16; // 4 °C in Kelvin × 16 units
    boolean absolute;
    float low, high;
    private float multiplier;

    static float raw(float value, String unit) {
        return switch (unit) {
            case "°F" -> ((value - 32f) / 1.8f + 273.15f) * 16;
            case "K" -> value * 16;
            default -> (value + 273.15f) * 16;
        };
    }

    boolean setLimits(float lower, float upper) {
        if (!(lower > 0 && upper <= 65534 && upper - lower >= 1)) return false;
        absolute = true;
        update(lower,upper);
        return true;
    }

    void follow(ThermalFrame.Stats frame) {
        if (absolute) return;
        if (frame.count == 0) {
            resetAuto();
            return;
        }
        float span = Math.max(MIN_SPAN, frame.max - frame.min);
        float lower = Math.clamp((frame.min + frame.max - span) / 2, 1f, 65534f - span);
        float upper = lower + span;
        // Expand immediately for new extremes, contract gradually to avoid flicker.
        if (high > low) {
            if (lower > low) lower = low + .2f * (lower - low);
            if (upper < high) upper = high + .2f * (upper - high);
        }
        update(lower,upper);
    }

    void resetAuto() {
        if (!absolute) update(0,0);
    }

    private void update(float lower, float upper) {
        low = lower;
        high = upper;
        multiplier = high > low ? 255f / (high - low) : 0;
    }

    int level(float raw) {
        if (raw <= 0 || multiplier == 0) return -1;
        return Math.clamp(Math.round((raw - low) * multiplier),0,255);
    }
}
