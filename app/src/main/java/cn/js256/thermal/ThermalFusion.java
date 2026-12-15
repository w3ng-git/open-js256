package cn.js256.thermal;

import android.os.SystemClock;
import java.nio.ByteBuffer;

final class ThermalFusion {
    static { System.loadLibrary("js256"); }

    private static native int capacity();
    private static native int process(ByteBuffer workspace, int[] samples, float[] image, boolean reset);

    private final ByteBuffer workspace = ByteBuffer.allocateDirect(capacity());
    private long lastFrame;
    private UsbStream previous;

    // The USB decoder thread owns the history. Discard samples across
    // connections, calibration and interruptions in the frame stream.
    synchronized void apply(UsbStream source, ThermalFrame frame) {
        long now = SystemClock.elapsedRealtime();
        boolean reset = source == null || previous != source || now - lastFrame > 200;
        frame.contributors = process(workspace, frame.raw, frame.detail, reset);
        lastFrame = now;
        previous = source;
    }

    synchronized void clear() {
        previous = null;
    }
}
