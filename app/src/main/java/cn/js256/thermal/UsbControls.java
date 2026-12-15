package cn.js256.thermal;

import java.util.concurrent.Executor;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.Supplier;

/** JS256 vendor controls for one physical USB session only. */
final class UsbControls {
    static final class State {
        // Switches are normalized to 1 for enabled, 0 for disabled. -1 means unavailable.
        final int wide, autoShutter, minSeconds, maxSeconds;

        State(int wide, int autoShutter, int minSeconds, int maxSeconds) {
            this.wide = wide;
            this.autoShutter = autoShutter;
            this.minSeconds = minSeconds;
            this.maxSeconds = maxSeconds;
        }
    }

    interface Transfer {
        int send(int type, int request, int value, int index, byte[] data, int length, int timeout);
    }

    private static final State UNKNOWN = new State(-1, -1, -1, -1);
    private static final int GAIN_READ = 0x018a;
    private static final int HIGH_GAIN = 0x0142, LOW_GAIN = 0x0143;
    private static final int SHUTTER_READ = 0x038a, SHUTTER_WRITE = 0x03c4;
    private static final int AUTO = 0, MIN_TIME = 2, MAX_TIME = 3;
    private static final int CALIBRATE = 0x0345;
    private static final int TIMEOUT_MS = 1000;

    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private final Executor callbacks;
    private final BooleanSupplier stopped;
    private Transfer transport;
    private int min = -1, max = -1;

    UsbControls(Executor callbacks, BooleanSupplier stopped) {
        this.callbacks = callbacks;
        this.stopped = stopped;
    }

    synchronized void attach(Transfer transfer) {
        transport = transfer;
    }

    // Called from the streaming thread before it releases the interface.
    // A control operation already using the fd finishes before it is closed.
    synchronized void close() {
        transport = null;
        worker.shutdown();
    }

    private <T> void submit(Supplier<T> command, T failure, Consumer<T> callback) {
        try {
            worker.execute(() -> {
                T result = execute(command, failure);
                callbacks.execute(() -> {
                    boolean closed = stopped.getAsBoolean() || worker.isShutdown();
                    callback.accept(closed ? failure : result);
                });
            });
        } catch (RejectedExecutionException closed) {
            callbacks.execute(() -> callback.accept(failure));
        }
    }

    private synchronized <T> T execute(Supplier<T> command, T failure) {
        if (transport == null || stopped.getAsBoolean()) return failure;
        try {
            return command.get();
        } catch (RuntimeException disconnected) {
            return failure;
        }
    }

    private int readByte(int index, int field, int limit) {
        if (stopped.getAsBoolean()) return -1;
        byte[] data = new byte[1];
        int received = transport.send(0xc1, 0x19, field, index, data, 1, TIMEOUT_MS);
        int value = data[0] & 255;
        return received == 1 && value <= limit ? value : -1;
    }

    private boolean writeByte(int index, int field, int value) {
        if (stopped.getAsBoolean()) return false;
        byte[] data = {(byte)value};
        return transport.send(0x41, 0x20, field, index, data, 1, TIMEOUT_MS) == 1;
    }

    void read(Consumer<State> callback) {
        submit(() -> {
            // A failed refresh must never leave stale limits available for a later write.
            min = -1;
            max = -1;
            int auto = readByte(SHUTTER_READ, AUTO, 1);
            int minimum = readByte(SHUTTER_READ, MIN_TIME, 100);
            int maximum = readByte(SHUTTER_READ, MAX_TIME, 200);
            int gain = readByte(GAIN_READ, 0, 1);
            min = minimum;
            max = maximum;
            // Low gain covers the wider temperature range.
            return new State(gain < 0 ? -1 : 1 - gain, auto, min, max);
        }, UNKNOWN, callback);
    }

    void setWide(boolean enabled, Consumer<Boolean> callback) {
        submit(() -> writeByte(enabled ? LOW_GAIN : HIGH_GAIN, 0, 0), false, callback);
    }

    void setAutoShutter(boolean enabled, Consumer<Boolean> callback) {
        submit(() -> writeByte(SHUTTER_WRITE, AUTO, enabled ? 1 : 0), false, callback);
    }

    void setShutterMin(int seconds, Consumer<Boolean> callback) {
        submit(() -> {
            if (seconds < 0 || seconds > 100 || seconds > max || min < 0) return false;
            if (!writeByte(SHUTTER_WRITE, MIN_TIME, seconds)) return false;
            min = seconds;
            return true;
        }, false, callback);
    }

    void setShutterMax(int seconds, Consumer<Boolean> callback) {
        submit(() -> {
            if (seconds > 200 || seconds < min || min < 0 || max < 0) return false;
            if (!writeByte(SHUTTER_WRITE, MAX_TIME, seconds)) return false;
            max = seconds;
            return true;
        }, false, callback);
    }

    void calibrate(Consumer<Boolean> callback) {
        submit(() -> transport.send(0x41, 0x20, 0, CALIBRATE, null, 0, TIMEOUT_MS) == 0,
                false, callback);
    }
}
