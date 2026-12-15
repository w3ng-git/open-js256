package cn.js256.thermal;

import java.io.IOException;
import java.io.Writer;
import java.util.Arrays;
import java.util.Locale;

/** The common coordinate system for the thermal image and measurement tools is portrait. */
final class ThermalFrame {
    static final int WIDTH = 192, HEIGHT = 256, COUNT = WIDTH * HEIGHT;
    private static final int PLANE = COUNT * 2;
    static final int FRAME_BYTES = PLANE * 2;
    final float[] readings = new float[COUNT];
    final int[] luminance = new int[COUNT];
    final int[] raw = new int[COUNT];
    // The temperature plane is calibrated before display denoising and super-resolution.
    final float[] display = new float[COUNT];
    final float[] detail = new float[4 * COUNT];
    int contributors;
    boolean systemCorrected;
    int calibrationProgress;
    private final float[] window = new float[9];
    final Stats stats = new Stats();

    // JS256 packs 14-bit intensities into little-endian words. The low
    // byte alone wraps every 256 counts and destroys spatial correlation.
    private static int intensity(byte[] frame, int i) {
        return (frame[2*i] & 255) | ((frame[2*i+1] & 63) << 8);
    }

    // VideoMode negotiates 256x384. Both 256x192 planes rotate clockwise.
    void decode(byte[] frame) {
        if (frame.length != FRAME_BYTES) throw new IllegalArgumentException("帧长度错误");
        contributors = 0;
        systemCorrected = false;
        calibrationProgress = 0;
        for (int i = 0; i < COUNT; i++) {
            int dest = (i % HEIGHT) * WIDTH + WIDTH - 1 - i / HEIGHT;
            int src = 2 * i;
            luminance[dest] = intensity(frame, i) >> 6;
            int t = (frame[src + PLANE] & 255) | ((frame[src + PLANE + 1] & 255) << 8);
            raw[dest] = t == 65535 ? 0 : t;
            display[dest] = raw[dest];
        }
        updateReadings();
    }

    void correct(FlatField.Correction correction) {
        float[] offsets = correction.offsets();
        for (int i = 0; i < COUNT; i++) {
            display[i] = raw[i] == 0 ? 0 : Math.clamp(raw[i] - offsets[i], 1f, 65534f);
        }
        systemCorrected = correction.mode() == FlatField.Mode.SYSTEM;
        if (systemCorrected) updateReadings();
    }

    private void updateReadings() {
        // Filter after subtracting each sensor pixel's own offset, before display processing.
        for (int i = 0; i < COUNT; i++) {
            if (display[i] == 0 || i < WIDTH || i >= COUNT - WIDTH || i % WIDTH == 0 || i % WIDTH == WIDTH - 1) {
                readings[i] = display[i];
            } else {
                for (int row = 0; row < 3; row++)
                    System.arraycopy(display, i - 1 + (row - 1) * WIDTH, window, row * 3, 3);
                Arrays.sort(window);
                readings[i] = window[4] == 0 ? display[i] : window[4];
            }
        }
        summarize();
    }

    ThermalFrame snapshot() {
        ThermalFrame copy = new ThermalFrame();
        System.arraycopy(readings, 0, copy.readings, 0, COUNT);
        System.arraycopy(luminance, 0, copy.luminance, 0, COUNT);
        System.arraycopy(raw, 0, copy.raw, 0, COUNT);
        System.arraycopy(display, 0, copy.display, 0, COUNT);
        copy.systemCorrected = systemCorrected;
        copy.contributors = contributors;
        if (contributors > 0) System.arraycopy(detail, 0, copy.detail, 0, detail.length);
        copy.summarize();
        return copy;
    }

    // Coordinates in the full preview, independent of the current digital zoom.
    static int sensorIndex(int col, int row, int rotation, boolean flipX, boolean flipY) {
        boolean sideways = rotation % 2 != 0;
        int x = flipX ? (sideways ? HEIGHT : WIDTH) - 1 - col : col;
        int y = flipY ? (sideways ? WIDTH : HEIGHT) - 1 - row : row;
        return switch (rotation) {
            case 1 -> (HEIGHT - 1 - x) * WIDTH + y;
            case 2 -> COUNT - 1 - (y * WIDTH + x);
            case 3 -> x * WIDTH + WIDTH - 1 - y;
            default -> y * WIDTH + x;
        };
    }

    /** A full-resolution temperature grid in the same orientation as the preview. */
    void writeCsv(Writer out, int rotation, boolean flipX, boolean flipY) throws IOException {
        boolean sideways = rotation % 2 != 0;
        int columns = sideways ? HEIGHT : WIDTH;
        int rows = sideways ? WIDTH : HEIGHT;
        for (int row = 0; row < rows; row++) {
            for (int col = 0; col < columns; col++) {
                if (col > 0) out.write(',');
                float sample = readings[sensorIndex(col, row, rotation, flipX, flipY)];
                if (sample != 0) {
                    // Keep the original 0.0625 °C steps exact and retain fractional offsets.
                    out.write(Double.toString((Math.round(sample * 625d) - 2731500) / 10000.0));
                }
            }
            out.write('\n');
        }
    }

    private void summarize() {
        stats.clear();
        for (int i = 0; i < COUNT; i++) stats.add(i, readings[i]);
    }

    void measure(Stats result, int a, int b, boolean line) {
        result.clear();
        int x = a % WIDTH, y = a / WIDTH, dx = b % WIDTH - x, dy = b / WIDTH - y;
        if (line) {
            int n = Math.max(1, Math.max(Math.abs(dx), Math.abs(dy)));
            for (int i = 0; i <= n; i++) {
                int index = Math.round(x + dx * i / (float)n) + WIDTH * Math.round(y + dy * i / (float)n);
                result.add(index, readings[index]);
            }
        } else {
            for (int row = Math.min(y, y + dy); row <= Math.max(y, y + dy); row++)
                for (int col = Math.min(x, x + dx); col <= Math.max(x, x + dx); col++) {
                    int index = row * WIDTH + col;
                    result.add(index, readings[index]);
                }
        }
    }

    static float celsius(float t) { return t / 16f - 273.15f; }

    static String value(float t, String unit) {
        if (t <= 0) return "—";
        float c = celsius(t);
        float display = switch (unit) {
            case "°F" -> c * 1.8f + 32;
            case "K" -> t / 16f;
            default -> c;
        };
        return String.format(Locale.ROOT, "%.1f", display);
    }

    static final class Stats {
        int cold, hot, count;
        float min, max;
        double sum;

        void clear() {
            count = cold = hot = 0;
            sum = min = max = 0;
        }

        void add(int index, float value) {
            if (value == 0) return;
            if (count == 0 || value < min) { cold = index; min = value; }
            if (count == 0 || value > max) { hot = index; max = value; }
            sum += value;
            count++;
        }

        float average() { return count > 0 ? (float)(sum / count) : 0; }
    }
}
