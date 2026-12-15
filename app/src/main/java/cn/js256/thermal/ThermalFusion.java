package cn.js256.thermal;

import android.os.SystemClock;
import java.nio.ByteBuffer;

final class ThermalFusion {
    static { System.loadLibrary("js256"); }

    private static native int capacity();
    private static native int process(ByteBuffer workspace, float[] samples, float[] image,
                                      boolean reset, boolean frozen);

    private final ByteBuffer workspace = ByteBuffer.allocateDirect(capacity());
    private long lastFrame = -1;
    private FlatField reference;
    private float[] offsets;

    // This object belongs to a single USB connection. Synchronize with the
    // UI so clearing a reference cannot race the end of a capture.
    synchronized String apply(ThermalFrame frame, boolean enlarge) {
        long now = SystemClock.elapsedRealtime();
        boolean gap = lastFrame >= 0 && now - lastFrame > 200;
        String notice = null;
        if (reference != null) {
            if (gap || !reference.add(frame)) {
                reference = null;
                notice = "采集失败，请对准温度均匀的平面并保持稳定";
            } else if (reference.collected == FlatField.FRAMES) {
                offsets = reference.offsets();
                reference = null;
                lastFrame = -1;
                notice = "已应用固定图案校正";
            }
        }
        if (offsets != null) {
            for (int i = 0; i < frame.raw.length; i++) {
                if (frame.raw[i] != 0) frame.display[i] = Math.max(1f, frame.raw[i] - offsets[i]);
            }
        }
        frame.contributors = process(workspace, frame.display, enlarge ? frame.detail : null,
                lastFrame < 0 || gap, false);
        lastFrame = now;
        return notice;
    }

    synchronized void enlargeFrozen(ThermalFrame frame) {
        // Reuse the exact filtered snapshot, never mix in newer live frames.
        frame.contributors = process(workspace, frame.display, frame.detail, true, true);
        lastFrame = -1;
    }

    synchronized void startReference() {
        reference = new FlatField();
    }

    synchronized boolean hasReference() { return offsets != null; }

    synchronized boolean collecting() { return reference != null; }

    synchronized void clearReference() {
        reference = null;
        offsets = null;
        lastFrame = -1;
    }
}
