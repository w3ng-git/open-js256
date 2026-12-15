package cn.js256.thermal;

import static cn.js256.thermal.ThermalFrame.*;

/** Estimate only the fixed, high-frequency residual of a uniform target. */
final class FlatField {
    static final int FRAMES = 24;
    private final int[] sum = new int[COUNT];
    private final byte[] valid = new byte[COUNT];
    private float initialMean;
    int collected;

    boolean add(ThermalFrame frame) {
        // Reject incomplete scenes, visible objects and temperature drift.
        Stats stats = frame.stats;
        if (stats.count < COUNT * .99f || stats.max - stats.min > 32) return false;
        float mean = stats.average();
        if (collected == 0) initialMean = mean;
        if (Math.abs(mean - initialMean) > 8) return false;
        double variance = 0;
        for (int i = 0; i < COUNT; i++) {
            int sample = frame.raw[i];
            if (sample == 0) continue;
            float difference = sample - mean;
            variance += difference * difference;
            sum[i] += sample;
            valid[i]++;
        }
        if (variance > 36.0 * stats.count) return false;
        collected++;
        return true;
    }

    float[] offsets() {
        float[] result = new float[COUNT];
        for (int i = 0; i < COUNT; i++) {
            if (valid[i] != FRAMES) continue;
            int x = i % WIDTH, y = i / WIDTH;
            int total = 0, count = 0;
            // Keep low-frequency gradients in the scene. Cap corrections
            // at 0.75 C to limit the influence of a poorly chosen target.
            for (int r = Math.max(0,y-3); r <= Math.min(HEIGHT-1,y+3); r++) {
                for (int c = Math.max(0,x-3); c <= Math.min(WIDTH-1,x+3); c++) {
                    int j = r * WIDTH + c;
                    if (valid[j] == FRAMES) {
                        total += sum[j];
                        count++;
                    }
                }
            }
            float offset = (sum[i] - (float)total / count) / FRAMES;
            result[i] = Math.clamp(offset, -12f, 12f);
        }
        return result;
    }
}
