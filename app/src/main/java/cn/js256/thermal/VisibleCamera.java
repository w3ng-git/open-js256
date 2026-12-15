package cn.js256.thermal;

import android.Manifest;
import android.content.Context;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.graphics.ImageFormat;
import android.hardware.camera2.*;
import android.hardware.camera2.params.OutputConfiguration;
import android.hardware.camera2.params.SessionConfiguration;
import android.hardware.camera2.params.StreamConfigurationMap;
import android.media.Image;
import android.media.ImageReader;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Size;
import android.util.SizeF;

import java.nio.ByteBuffer;
import java.util.List;
import java.util.function.Consumer;

/** One Camera2 session. The USB stream remains the clock for presentation and freezing. */
final class VisibleCamera implements AutoCloseable {
    private final Handler main = new Handler(Looper.getMainLooper());
    private final HandlerThread thread = new HandlerThread("JS256-visible");
    private final Handler worker;
    private final Consumer<String> onFailure;
    private final Runnable timeout = () -> fail("主摄没有返回画面");
    private CameraDevice device;
    private ImageReader reader;
    private volatile boolean closed;
    private volatile boolean pending;
    private int[] pixels;
    private final byte[][] planes = new byte[3][];
    private long capturedAt, displayedAt;
    private Bitmap bitmap;
    Bitmap image;
    int orientation;
    float focalPixels;

    VisibleCamera(Context context, Consumer<String> onFailure) {
        this.onFailure = onFailure;
        thread.start();
        worker = new Handler(thread.getLooper());
        main.postDelayed(timeout, 6000);
        worker.post(() -> open(context));
    }

    private record Lens(String id, Size size, int orientation, float focal, float score) {}

    private static Lens primary(CameraManager manager) throws CameraAccessException {
        Lens best = null;
        for (String id : manager.getCameraIdList()) {
            CameraCharacteristics info = manager.getCameraCharacteristics(id);
            if (!Integer.valueOf(CameraCharacteristics.LENS_FACING_BACK).equals(
                    info.get(CameraCharacteristics.LENS_FACING))) continue;
            StreamConfigurationMap map = info.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP);
            if (map == null) continue;
            Size size = previewSize(map.getOutputSizes(ImageFormat.YUV_420_888));
            Integer angle = info.get(CameraCharacteristics.SENSOR_ORIENTATION);
            if (size == null || angle == null) continue;
            SizeF sensor = info.get(CameraCharacteristics.SENSOR_INFO_PHYSICAL_SIZE);
            float[] lengths = info.get(CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS);
            float focal = 0, score = Float.MAX_VALUE;
            // Prefer the standard wide lens over ultra-wide, macro and telephoto cameras.
            if (sensor != null && sensor.getWidth() > 0 && sensor.getHeight() > 0 && lengths != null) {
                for (float mm : lengths) {
                    if (mm <= 0) continue;
                    float equivalent = (float)(43.27 * mm / Math.hypot(sensor.getWidth(), sensor.getHeight()));
                    float error = Math.abs(equivalent - 24);
                    if (error < score) {
                        score = error;
                        focal = mm * Math.max(size.getWidth() / sensor.getWidth(), size.getHeight() / sensor.getHeight());
                    }
                }
            }
            if (focal == 0) {
                focal = (float)(Math.hypot(size.getWidth(), size.getHeight()) * 24 / 43.27);
                score = 8;
            }
            if ("0".equals(id)) score -= 5;
            if (best == null || score < best.score) best = new Lens(id, size, angle, focal, score);
        }
        return best;
    }

    private static Size previewSize(Size[] sizes) {
        if (sizes == null) return null;
        Size best = null;
        float score = Float.MAX_VALUE;
        for (Size size : sizes) {
            int w = size.getWidth(), h = size.getHeight();
            if (w > 1280 || h > 960) continue;
            float cost = Math.abs(w - 800) + Math.abs(h - 600) + 1500 * Math.abs((float)w/h - 4f/3);
            if (cost < score) {
                score = cost;
                best = size;
            }
        }
        return best;
    }

    private void open(Context context) {
        try {
            CameraManager manager = context.getSystemService(CameraManager.class);
            Lens lens = primary(manager);
            if (closed) return;
            if (lens == null) {
                main.post(() -> fail("没有可用的后置主摄"));
                return;
            }
            if (context.checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
                main.post(() -> fail("请先允许相机权限"));
                return;
            }
            int w = lens.size.getWidth(), h = lens.size.getHeight();
            orientation = lens.orientation;
            focalPixels = lens.focal;
            pixels = new int[w * h];
            bitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
            reader = ImageReader.newInstance(w, h, ImageFormat.YUV_420_888, 3);
            reader.setOnImageAvailableListener(this::receive, worker);
            // Open callbacks outlive the worker if the user dismisses fusion during startup.
            if (!closed) manager.openCamera(lens.id, main::post, callbacks);
        } catch (CameraAccessException | RuntimeException e) {
            main.post(() -> fail("无法打开主摄，请检查相机是否被占用"));
        }
    }

    private final CameraDevice.StateCallback callbacks = new CameraDevice.StateCallback() {
        @Override public void onOpened(CameraDevice camera) {
            if (closed) {
                camera.close();
                return;
            }
            device = camera;
            worker.post(() -> configure(camera));
        }

        @Override public void onDisconnected(CameraDevice camera) {
            if (device == null) camera.close();
            fail("主摄已断开");
        }

        @Override public void onError(CameraDevice camera, int error) {
            if (device == null) camera.close();
            fail("主摄不可用，请检查相机权限或占用情况");
        }
    };

    private void configure(CameraDevice camera) {
        if (closed) return;
        try {
            OutputConfiguration output = new OutputConfiguration(reader.getSurface());
            camera.createCaptureSession(new SessionConfiguration(SessionConfiguration.SESSION_REGULAR,
                    List.of(output), worker::post, sessionCallbacks));
        } catch (CameraAccessException | RuntimeException e) {
            main.post(() -> fail("主摄预览配置失败"));
        }
    }

    private final CameraCaptureSession.StateCallback sessionCallbacks = new CameraCaptureSession.StateCallback() {
        @Override public void onConfigured(CameraCaptureSession session) {
            if (closed) return;
            try {
                CaptureRequest.Builder request = device.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW);
                request.addTarget(reader.getSurface());
                request.set(CaptureRequest.CONTROL_ZOOM_RATIO, 1f);
                request.set(CaptureRequest.SCALER_ROTATE_AND_CROP, CaptureRequest.SCALER_ROTATE_AND_CROP_NONE);
                session.setRepeatingRequest(request.build(), null, null);
            } catch (CameraAccessException | RuntimeException e) {
                main.post(() -> fail("主摄取景失败"));
            }
        }

        @Override public void onConfigureFailed(CameraCaptureSession session) {
            main.post(() -> fail("主摄不支持此预览格式"));
        }
    };

    private void receive(ImageReader source) {
        if (closed) return;
        try (Image frame = source.acquireLatestImage()) {
            if (frame == null || pending) return;
            if (frame.getWidth() != source.getWidth() || frame.getHeight() != source.getHeight()) {
                main.post(() -> fail("主摄预览尺寸已改变"));
                return;
            }
            capturedAt = SystemClock.elapsedRealtime();
            Image.Plane[] data = frame.getPlanes();
            for (int i = 0; i < data.length; i++) {
                ByteBuffer buffer = data[i].getBuffer();
                int length = buffer.remaining();
                if (planes[i] == null || planes[i].length < length) planes[i] = new byte[length];
                buffer.get(planes[i], 0, length);
            }
            // Y has pixel stride 1. The two chroma planes share strides, even for interleaved UV.
            convert(planes, pixels, frame.getWidth(), frame.getHeight(), data[0].getRowStride(),
                    data[1].getRowStride(), data[1].getPixelStride());
            pending = true;
        } catch (RuntimeException e) {
            main.post(() -> fail("无法读取主摄画面"));
        }
    }

    static void convert(byte[][] data, int[] output, int w, int h, int rowY, int rowUV, int stepUV) {
        byte[] luma = data[0], blue = data[1], red = data[2];
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) {
                int uv = (y / 2) * rowUV + (x / 2) * stepUV;
                int u = (blue[uv] & 255) - 128;
                int v = (red[uv] & 255) - 128;
                int value = 298 * ((luma[y * rowY + x] & 255) - 16) + 128;
                int r = Math.max(0, Math.min(255, (value + 409*v) >> 8));
                int g = Math.max(0, Math.min(255, (value - 100*u - 208*v) >> 8));
                int b = Math.max(0, Math.min(255, (value + 516*u) >> 8));
                output[y*w + x] = 0xff000000 | (r << 16) | (g << 8) | b;
            }
        }
    }

    // Only the UI thread writes the displayed bitmap. The volatile handoff protects the pixel buffer.
    void pair(boolean frozen) {
        long now = SystemClock.elapsedRealtime();
        if (pending) {
            if (!frozen && now - capturedAt < 300) {
                int width = bitmap.getWidth();
                bitmap.setPixels(pixels, 0, width, 0, 0, width, bitmap.getHeight());
                image = bitmap;
                displayedAt = capturedAt;
            }
            pending = false;
            main.removeCallbacks(timeout);
            main.postDelayed(timeout, 4000);
        }
        if (!frozen && now - displayedAt >= 300) image = null;
    }

    private void fail(String reason) {
        if (closed) return;
        close();
        onFailure.accept(reason);
    }

    @Override public void close() {
        if (closed) return;
        closed = true;
        main.removeCallbacks(timeout);
        image = null;
        worker.post(() -> {
            if (device != null) device.close();
            if (reader != null) reader.close();
            thread.quitSafely();
        });
    }
}
