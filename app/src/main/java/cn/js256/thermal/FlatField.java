package cn.js256.thermal;

import static cn.js256.thermal.ThermalFrame.*;

/** Accumulate one uniform target in native sensor coordinates. */
final class FlatField {
    static final int FRAMES = 24;
    private static final int SIDE = 5;
    private static final int MIN_ANCHOR_PIXELS = 20;
    private static final int MIN_SAMPLES = FRAMES * 3 / 4;
    enum Mode {
        PATTERN("固定图案校正"), SYSTEM("系统误差校正");
        final String title;
        Mode(String title) { this.title = title; }
    }

    record Correction(Mode mode, float[] offsets, float baseline) {}

    final Mode mode;
    private final int[] anchor = new int[SIDE * SIDE];
    private final int[] sum = new int[COUNT];
    private final byte[] valid = new byte[COUNT];
    private float initialMean, initialAnchor;
    int collected;

    FlatField(Mode mode, int rotation, boolean flipX, boolean flipY) {
        this.mode = mode;
        // Lock the upper-right patch at the start, even if the display rotates mid-capture.
        int columns = rotation % 2 == 0 ? WIDTH : HEIGHT;
        for (int i = 0; i < anchor.length; i++) {
            anchor[i] = sensorIndex(columns - SIDE + i % SIDE, i / SIDE, rotation, flipX, flipY);
        }
    }

    boolean add(ThermalFrame frame) {
        Stats stats = frame.stats;
        if (stats.count < COUNT * .99f) return false;
        float mean = stats.average();
        if (collected == 0) initialMean = mean;
        if (Math.abs(mean - initialMean) > 8) return false;
        if (mode == Mode.SYSTEM) {
            // A stable warm corner is the error to be measured, not evidence of motion.
            int total = 0, count = 0;
            for (int i : anchor) {
                if (frame.raw[i] == 0) continue;
                total += frame.raw[i];
                count++;
            }
            if (count < MIN_ANCHOR_PIXELS) return false;
            float patch = (float)total / count;
            if (collected == 0) initialAnchor = patch;
            if (Math.abs(patch - initialAnchor) > 8) return false;
        } else if (stats.max - stats.min > 32) return false;

        double variance = 0;
        int changed = 0;
        for (int i = 0; i < COUNT; i++) {
            int sample = frame.raw[i];
            if (sample == 0) continue;
            if (mode == Mode.PATTERN) {
                float difference = sample - mean;
                variance += difference * difference;
            } else if (valid[i] > 0 && Math.abs(sample * valid[i] - sum[i]) > 16 * valid[i]) {
                // More than 1 °C away from this pixel's running average.
                changed++;
            }
            sum[i] += sample;
            valid[i]++;
        }
        if (variance > 36.0 * stats.count || changed > COUNT / 100) return false;
        collected++;
        return true;
    }

    Correction finish() {
        if (collected != FRAMES) throw new IllegalStateException("未完成采集");
        if (mode == Mode.PATTERN) return new Correction(mode, patternOffsets(), 0);

        // Weight each reliable pixel equally, even if some USB samples were invalid.
        double total = 0;
        int count = 0;
        for (int i : anchor) {
            if (valid[i] < MIN_SAMPLES) continue;
            total += (double)sum[i] / valid[i];
            count++;
        }
        if (count < MIN_ANCHOR_PIXELS) return null;
        float baseline = (float)(total / count);
        float[] offsets = new float[COUNT];
        for (int i = 0; i < COUNT; i++) {
            if (valid[i] >= MIN_SAMPLES) offsets[i] = (float)sum[i] / valid[i] - baseline;
        }
        return new Correction(mode, offsets, baseline);
    }

    private float[] patternOffsets() {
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
