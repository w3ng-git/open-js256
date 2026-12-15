package cn.js256.thermal;

/** Palette limits are in the same Kelvin × 16 units as the temperature plane. */
final class TemperatureScale {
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
        if (!absolute) update(frame.min,frame.max);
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
