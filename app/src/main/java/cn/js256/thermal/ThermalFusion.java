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
    private FlatField.Correction correction;

    // This object belongs to a single USB connection. Synchronize with the
    // UI so clearing a reference cannot race the end of a capture.
    synchronized String apply(ThermalFrame frame, boolean enlarge) {
        long now = SystemClock.elapsedRealtime();
        long interval = lastFrame < 0 ? 0 : now - lastFrame;
        boolean gap = interval > 200;
        String notice = null;
        if (reference != null) {
            // A brief UI stall invalidates motion history, but a stable uniform target
            // can still be sampled. Ignore time elapsed before the first sample.
            long maxInterval = reference.mode == FlatField.Mode.SYSTEM ? 1000 : 200;
            boolean interrupted = reference.collected > 0 && interval > maxInterval;
            boolean stable = !interrupted && reference.add(frame);
            if (!stable || reference.collected == FlatField.FRAMES) {
                FlatField.Correction next = stable ? reference.finish() : null;
                reference = null;
                if (next == null) {
                    notice = interrupted ? "画面中断，请重新采集" : "请检查温度数据，对准均匀平面保持稳定后重试";
                } else {
                    // Commit only a complete calibration. Never stack two offset maps.
                    correction = next;
                    lastFrame = -1;
                    notice = "已应用" + next.mode().title;
                }
            } else if (reference.mode == FlatField.Mode.SYSTEM) {
                frame.calibrationProgress = reference.collected;
            }
        }
        if (correction != null) frame.correct(correction);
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

    synchronized void startReference(FlatField.Mode mode, int rotation, boolean flipX, boolean flipY) {
        reference = new FlatField(mode, rotation, flipX, flipY);
    }

    synchronized FlatField.Correction correction() { return correction; }

    synchronized FlatField.Mode collecting() { return reference == null ? null : reference.mode; }

    synchronized boolean cancelReference(FlatField.Mode mode) {
        if (reference == null || reference.mode != mode) return false;
        reference = null;
        return true;
    }

    synchronized void clearReference() {
        reference = null;
        correction = null;
        lastFrame = -1;
    }
}
