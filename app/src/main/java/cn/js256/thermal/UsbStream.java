package cn.js256.thermal;

import android.hardware.usb.UsbConstants;
import android.hardware.usb.UsbDevice;
import android.hardware.usb.UsbDeviceConnection;
import android.hardware.usb.UsbEndpoint;
import android.hardware.usb.UsbInterface;
import android.hardware.usb.UsbManager;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.system.OsConstants;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;

final class UsbStream implements Runnable {
    // A replacement Activity can start while the previous one is still closing
    // the interface. Only this worker opens or releases USB connections.
    private static final ExecutorService transfers = Executors.newSingleThreadExecutor();
    private static long lastClose;

    interface Listener {
        void frame(UsbStream source, ThermalFrame frame);
        void failed(UsbStream source, String reason);
        void calibrated(UsbStream source, boolean ok);
    }

    private final UsbManager manager;
    private final Listener listener;
    final UsbDevice device;
    volatile boolean stopped;
    volatile boolean calibrate;
    private final UsbControls controls = new UsbControls(
            new Handler(Looper.getMainLooper())::post, () -> stopped);
    private UsbDeviceConnection connection;
    private final AtomicBoolean pending = new AtomicBoolean();
    private final ExecutorService decoder = Executors.newSingleThreadExecutor();
    private final byte[] packetCopy = new byte[ThermalFrame.FRAME_BYTES];
    private final ThermalFrame[] buffers = {new ThermalFrame(), new ThermalFrame()};
    private int planeWidth;
    private int next;

    UsbStream(UsbManager manager, UsbDevice device, Listener listener) {
        this.manager = manager;
        this.device = device;
        this.listener = listener;
    }

    static boolean matches(UsbDevice device) {
        return device != null && device.getVendorId() == 0x0bda && device.getProductId() == 0x3901;
    }

    void start() {
        transfers.execute(this);
    }

    void readControls(Consumer<UsbControls.State> callback) {
        controls.read(callback);
    }

    void setWide(boolean enabled, Consumer<Boolean> callback) {
        controls.setWide(enabled, callback);
    }

    void setAutoShutter(boolean enabled, Consumer<Boolean> callback) {
        controls.setAutoShutter(enabled, callback);
    }

    void setShutterMin(int seconds, Consumer<Boolean> callback) {
        controls.setShutterMin(seconds, callback);
    }

    void setShutterMax(int seconds, Consumer<Boolean> callback) {
        controls.setShutterMax(seconds, callback);
    }

    @Override public void run() {
        try {
            if (stopped) return;
            long remaining = lastClose + 250 - SystemClock.elapsedRealtime();
            if (remaining > 0) SystemClock.sleep(remaining);
            if (stopped) return;
            System.loadLibrary("js256");
            connection = manager.openDevice(device);
            if (connection == null) throw new IOException("无法打开设备，请重新授权");
            try {
                VideoMode mode = VideoMode.parse(connection.getRawDescriptors());
                UsbInterface base = null;
                for (int i = 0; i < device.getInterfaceCount(); i++) {
                    UsbInterface candidate = device.getInterface(i);
                    if (candidate.getId() == mode.stream && candidate.getAlternateSetting() == 0)
                        base = candidate;
                }
                if (stopped) return;
                if (base == null || !connection.claimInterface(base, true))
                    throw new IOException("设备被占用，请关闭其他热成像应用");
                try {
                    // Stop a stale isochronous alternate setting before UVC probe/commit.
                    if (base.getEndpointCount() == 0) connection.setInterface(base);
                    if (!stopped) stream(mode);
                } finally {
                    controls.close();
                    try {
                        connection.setInterface(base);
                    } finally {
                        connection.releaseInterface(base);
                    }
                }
            } finally {
                connection.close();
                lastClose = SystemClock.elapsedRealtime();
            }
        } catch (IOException | RuntimeException | UnsatisfiedLinkError error) {
            if (!stopped) listener.failed(this, error.getMessage());
        } finally {
            controls.close();
            decoder.shutdownNow();
        }
    }

    private int negotiate(VideoMode mode) throws IOException {
        int length = mode.probeLength;
        byte[] sizes = new byte[2];
        if (connection.controlTransfer(0xa1, 0x85, 0x100, mode.stream, sizes, 2, 500) == 2) {
            int reported = (sizes[0] & 255) + ((sizes[1] & 255) << 8);
            if (reported == 26 || reported == 34 || reported == 48) length = reported;
        }
        byte[] probe = mode.probe(length);
        if (connection.controlTransfer(0x21, 1, 0x100, mode.stream, probe, length, 1000) != length)
            throw new IOException("无法请求视频格式");
        int received = connection.controlTransfer(0xa1, 0x81, 0x100, mode.stream, probe, length, 1000);
        if (received < 26 || (probe[2] & 255) != mode.format || (probe[3] & 255) != mode.frame)
            throw new IOException("设备拒绝了双层视频格式");
        if (connection.controlTransfer(0x21, 1, 0x200, mode.stream, probe, received, 1000) != received)
            throw new IOException("无法启动视频流");
        return ByteBuffer.wrap(probe).order(ByteOrder.LITTLE_ENDIAN).getInt(22);
    }

    private void stream(VideoMode mode) throws IOException {
        int payload = negotiate(mode);
        UsbInterface selected = null;
        UsbEndpoint endpoint = null;
        int capacity = 0;
        for (int i = 0; i < device.getInterfaceCount(); i++) {
            UsbInterface usb = device.getInterface(i);
            if (usb.getId() != mode.stream) continue;
            for (int j = 0; j < usb.getEndpointCount(); j++) {
                UsbEndpoint ep = usb.getEndpoint(j);
                if (ep.getDirection() != UsbConstants.USB_DIR_IN) continue;
                if (ep.getType() == UsbConstants.USB_ENDPOINT_XFER_BULK) {
                    selected = usb;
                    endpoint = ep;
                    capacity = payload > 0 ? payload : 16384;
                    break;
                }
                if (ep.getType() != UsbConstants.USB_ENDPOINT_XFER_ISOC) continue;
                int packet = ep.getMaxPacketSize();
                int bytes = (packet & 2047) * (1 + ((packet >> 11) & 3));
                // Choose the least bandwidth satisfying the probe, or the largest
                // alt setting when the device gives no usable bandwidth estimate.
                if (capacity == 0 || (capacity < payload || payload <= 0
                        ? bytes > capacity : bytes >= payload && bytes < capacity)) {
                    capacity = bytes;
                    selected = usb;
                    endpoint = ep;
                }
            }
        }
        if (endpoint == null || (selected.getAlternateSetting() != 0 && !connection.setInterface(selected)))
            throw new IOException("无法启用视频端点");
        if (stopped) return;
        boolean iso = endpoint.getType() == UsbConstants.USB_ENDPOINT_XFER_ISOC;
        controls.attach(connection::controlTransfer);
        int result = readPackets(connection.getFileDescriptor(), endpoint.getAddress(), capacity, iso);
        if (result == -OsConstants.ETIMEDOUT) throw new IOException("未收到完整视频帧，请检查 OTG 连接");
        if (result < 0) throw new IOException("USB 传输中断（" + result + "）");
    }

    private native int readPackets(int fd, int endpoint, int capacity, boolean iso);

    // Native capture reuses the same byte array. Return it promptly so that
    // isochronous requests can be resubmitted while the CPU decodes the image.
    private void onFrame(byte[] raw) {
        if (stopped) return;
        if (calibrate) {
            calibrate = false;
            controls.calibrate(ok -> listener.calibrated(this, ok));
        }
        if (!pending.compareAndSet(false, true)) return;
        System.arraycopy(raw, 0, packetCopy, 0, packetCopy.length);
        decoder.execute(this::decodeFrame);
    }

    private void decodeFrame() {
        if (planeWidth == 0) planeWidth = ThermalFrame.detectPlaneWidth(packetCopy);
        ThermalFrame target = buffers[next];
        next ^= 1;
        target.decode(packetCopy, planeWidth);
        if (!stopped && !Thread.currentThread().isInterrupted()) listener.frame(this, target);
    }

    void displayed() {
        pending.set(false);
    }
}
