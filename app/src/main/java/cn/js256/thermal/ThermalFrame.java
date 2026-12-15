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
    final int[] readings = new int[COUNT];
    final int[] luminance = new int[COUNT];
    final int[] raw = new int[COUNT];
    final float[] detail = new float[4 * COUNT];
    int contributors;
    private final int[] window = new int[9];
    final Stats stats = new Stats();

    // JS256 packs 14-bit intensities into little-endian words. The low
    // byte alone wraps every 256 counts and destroys spatial correlation.
    private static int intensity(byte[] frame, int i) {
        return (frame[2*i] & 255) | ((frame[2*i+1] & 63) << 8);
    }

    // The native preview in the supplied app rotates two 256x192 planes.
    // Only switch to portrait input when adjacent rows clearly match it.
    static int detectPlaneWidth(byte[] frame) {
        if (frame.length != FRAME_BYTES) throw new IllegalArgumentException("帧长度错误");
        int portrait = 0, landscape = 0;
        for (int i = HEIGHT; i < COUNT; i += 17) {
            int y = intensity(frame, i);
            portrait += Math.abs(y - intensity(frame, i - WIDTH));
            landscape += Math.abs(y - intensity(frame, i - HEIGHT));
        }
        // Wait for contrast if the shutter is closed or the scene is flat.
        if (portrait * 4 < landscape * 3) return WIDTH;
        if (landscape * 4 < portrait * 3) return HEIGHT;
        return 0;
    }

    void decode(byte[] frame) {
        decode(frame, detectPlaneWidth(frame));
    }

    void decode(byte[] frame, int planeWidth) {
        if (frame.length != FRAME_BYTES) throw new IllegalArgumentException("帧长度错误");
        contributors = 0;
        for (int i = 0; i < COUNT; i++) {
            int dest = planeWidth == WIDTH ? i : (i % HEIGHT) * WIDTH + WIDTH - 1 - i / HEIGHT;
            int src = 2 * i;
            luminance[dest] = intensity(frame, i) >> 6;
            int t = (frame[src + PLANE] & 255) | ((frame[src + PLANE + 1] & 255) << 8);
            raw[dest] = t == 65535 ? 0 : t;
        }
        // Median filter the temperature plane only. Do not infer degrees
        // from picture brightness, even if a sensor has no valid readings.
        for (int i = 0; i < COUNT; i++) {
            if (raw[i] == 0 || i < WIDTH || i >= COUNT - WIDTH || i % WIDTH == 0 || i % WIDTH == WIDTH - 1) {
                readings[i] = raw[i];
            } else {
                for (int row = 0; row < 3; row++)
                    System.arraycopy(raw, i - 1 + (row - 1) * WIDTH, window, row * 3, 3);
                Arrays.sort(window);
                readings[i] = window[4] == 0 ? raw[i] : window[4];
            }
        }
        summarize();
    }

    ThermalFrame snapshot() {
        ThermalFrame copy = new ThermalFrame();
        System.arraycopy(readings, 0, copy.readings, 0, COUNT);
        System.arraycopy(luminance, 0, copy.luminance, 0, COUNT);
        System.arraycopy(raw, 0, copy.raw, 0, COUNT);
        copy.contributors = contributors;
        if (contributors > 0) System.arraycopy(detail, 0, copy.detail, 0, detail.length);
        copy.summarize();
        return copy;
    }

    /** A full-resolution temperature grid in the same orientation as the preview. */
    void writeCsv(Writer out, int rotation, boolean flipX, boolean flipY) throws IOException {
        boolean sideways = rotation % 2 != 0;
        int columns = sideways ? HEIGHT : WIDTH;
        int rows = sideways ? WIDTH : HEIGHT;
        for (int row = 0; row < rows; row++) {
            int y = flipY ? rows - 1 - row : row;
            for (int col = 0; col < columns; col++) {
                int x = flipX ? columns - 1 - col : col;
                if (col > 0) out.write(',');
                int pixel = switch (rotation) {
                    case 1 -> (HEIGHT - 1 - x) * WIDTH + y;
                    case 2 -> COUNT - 1 - (y * WIDTH + x);
                    case 3 -> x * WIDTH + WIDTH - 1 - y;
                    default -> y * WIDTH + x;
                };
                int sample = readings[pixel];
                if (sample != 0) {
                    // One step is 0.0625 °C. Preserve it without float rounding noise.
                    out.write(Double.toString((sample * 625 - 2731500) / 10000.0));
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
        int cold, hot, min, max, count;
        long sum;

        void clear() {
            sum = count = min = max = cold = hot = 0;
        }

        void add(int index, int value) {
            if (value == 0) return;
            if (count == 0 || value < min) { cold = index; min = value; }
            if (count == 0 || value > max) { hot = index; max = value; }
            sum += value;
            count++;
        }

        float average() { return count > 0 ? (float)sum / count : 0; }
    }
}
