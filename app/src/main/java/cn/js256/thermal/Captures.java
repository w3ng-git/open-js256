package cn.js256.thermal;

import android.content.*;
import android.database.Cursor;
import android.graphics.*;
import android.media.MediaRecorder;
import android.net.Uri;
import android.os.*;
import android.provider.MediaStore;
import android.util.Size;
import android.view.Surface;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import static android.provider.MediaStore.MediaColumns.*;

final class Captures {
    private final MainActivity app;
    private final ContentResolver resolver;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService io = Executors.newSingleThreadExecutor();
    private MediaRecorder recorder;
    private Surface surface;
    private Uri videoUri;
    private long started;
    private int lastSecond;

    Captures(MainActivity app) {
        this.app = app;
        resolver = app.getContentResolver();
    }

    private Uri create(boolean video, boolean jpeg) throws IOException {
        ContentValues row = new ContentValues();
        row.put(DISPLAY_NAME, "JS256_" + System.currentTimeMillis() + (video ? ".mp4" : jpeg ? ".jpg" : ".png"));
        row.put(MIME_TYPE, video ? "video/mp4" : jpeg ? "image/jpeg" : "image/png");
        row.put(RELATIVE_PATH, video ? "Movies/JS256/" : "Pictures/JS256/");
        row.put(IS_PENDING, 1);
        Uri uri = resolver.insert(video ? MediaStore.Video.Media.EXTERNAL_CONTENT_URI
                : MediaStore.Images.Media.EXTERNAL_CONTENT_URI, row);
        if (uri == null) throw new IOException("无法写入相册");
        return uri;
    }

    private void finish(Uri uri) throws IOException {
        ContentValues values = new ContentValues();
        values.put(IS_PENDING, 0);
        if (resolver.update(uri,values,null,null) != 1) throw new IOException("保存失败");
    }

    private void discard(Uri uri) {
        if (uri == null) return;
        try { resolver.delete(uri,null,null); } catch (RuntimeException ignored) {}
    }

    void exportTemperatures() {
        ThermalView viewer = app.ui.viewer;
        if (viewer.frame == null || viewer.frame.stats.count == 0) {
            app.toast("暂无可导出的温度数据");
            return;
        }
        ThermalFrame frame = viewer.frame.snapshot();
        int rotation = viewer.rotation;
        boolean flipX = viewer.flipX, flipY = viewer.flipY;
        io.execute(() -> {
            Uri uri = null;
            try {
                ContentValues row = new ContentValues();
                row.put(DISPLAY_NAME, "JS256_" + System.currentTimeMillis() + "_C.csv");
                row.put(MIME_TYPE, "text/csv");
                row.put(RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/JS256/");
                row.put(IS_PENDING, 1);
                uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, row);
                if (uri == null) throw new IOException("无法创建文件");
                OutputStream stream = resolver.openOutputStream(uri);
                if (stream == null) throw new IOException("无法写入文件");
                try (Writer out = new BufferedWriter(new OutputStreamWriter(stream, StandardCharsets.UTF_8))) {
                    frame.writeCsv(out, rotation, flipX, flipY);
                }
                finish(uri);
                main.post(() -> app.toast("温度矩阵已保存到 Download/JS256"));
            } catch (IOException | RuntimeException error) {
                discard(uri);
                main.post(() -> app.toast("导出失败，请检查可用空间"));
            }
        });
    }

    void photo() {
        ThermalView viewer = app.ui.viewer;
        boolean portrait = viewer.rotation % 2 == 0;
        boolean jpeg = viewer.jpeg;
        Bitmap.CompressFormat format = jpeg ? Bitmap.CompressFormat.JPEG : Bitmap.CompressFormat.PNG;
        Bitmap bmp = Bitmap.createBitmap(portrait ? 1080 : 1440,portrait ? 1440 : 1080,Bitmap.Config.ARGB_8888);
        viewer.export(new Canvas(bmp));
        app.ui.photo.setEnabled(false);
        io.execute(() -> {
            Uri uri = null;
            try {
                uri = create(false,jpeg);
                try (OutputStream out = resolver.openOutputStream(uri)) {
                    if (out == null || !bmp.compress(format,100,out))
                        throw new IOException("编码失败");
                }
                finish(uri);
                main.post(() -> app.toast("照片已保存到相册"));
                loadGallery(false);
            } catch (IOException | RuntimeException e) {
                discard(uri);
                main.post(() -> app.toast("照片保存失败，请检查可用空间"));
            } finally {
                bmp.recycle();
                main.post(app::refresh);
            }
        });
    }

    void toggle() {
        if (recorder != null) {
            stop();
            return;
        }
        try {
            videoUri = create(true,false);
            recorder = new MediaRecorder(app);
            recorder.setVideoSource(MediaRecorder.VideoSource.SURFACE);
            recorder.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4);
            recorder.setVideoEncoder(MediaRecorder.VideoEncoder.H264);
            boolean portrait = app.ui.viewer.rotation % 2 == 0;
            recorder.setVideoSize(portrait ? 1080 : 1440, portrait ? 1440 : 1080);
            recorder.setVideoFrameRate(25);
            recorder.setVideoEncodingBitRate(5_000_000);
            try (ParcelFileDescriptor fd = resolver.openFileDescriptor(videoUri,"w")) {
                if (fd == null) throw new IOException();
                recorder.setOutputFile(fd.getFileDescriptor());
                recorder.prepare();
            }
            recorder.setOnErrorListener((source,what,extra) -> {
                if (source == recorder) failVideo();
            });
            surface = recorder.getSurface();
            recorder.start();
            started = SystemClock.elapsedRealtime();
            lastSecond = -1;
            tick.run();
            app.refresh();
        } catch (IOException | RuntimeException e) {
            failVideo();
        }
    }

    private final Runnable tick = new Runnable() {
        @Override public void run() {
            if (recorder == null) return;
            ThermalView viewer = app.ui.viewer;
            int seconds = (int)((SystemClock.elapsedRealtime()-started)/1000);
            if (seconds != lastSecond) {
                lastSecond = seconds;
                viewer.timer = String.format(Locale.ROOT,"%02d:%02d",seconds/60,seconds%60);
                viewer.invalidate();
            }
            long frameStart = SystemClock.uptimeMillis();
            try {
                Canvas canvas = surface.lockHardwareCanvas();
                try { viewer.export(canvas); }
                finally { surface.unlockCanvasAndPost(canvas); }
                main.postAtTime(this,Math.max(frameStart+40,SystemClock.uptimeMillis()+4));
            } catch (RuntimeException e) {
                failVideo();
            }
        }
    };

    void stop() {
        if (recorder == null) return;
        try {
            recorder.stop();
            finish(videoUri);
            app.toast("视频已保存到相册");
            gallery(false);
        } catch (RuntimeException | IOException e) {
            discard(videoUri);
            app.toast("录像未保存，请检查时长和可用空间");
        } finally {
            release();
        }
    }

    private void failVideo() {
        discard(videoUri);
        release();
        app.toast("录像失败，请检查编码器和可用空间");
    }

    private void release() {
        main.removeCallbacks(tick);
        if (surface != null) surface.release();
        if (recorder != null) recorder.release();
        recorder = null;
        surface = null;
        videoUri = null;
        app.ui.viewer.timer = null;
        app.ui.viewer.invalidate();
        app.refresh();
    }

    void gallery(boolean open) {
        io.execute(() -> loadGallery(open));
    }

    private void loadGallery(boolean open) {
        ArrayList<Uri> uris = new ArrayList<>();
        ArrayList<Bitmap> images = new ArrayList<>();
        try (Cursor c = resolver.query(MediaStore.Files.getContentUri("external"),
                new String[]{_ID,MIME_TYPE}, RELATIVE_PATH + " IN (?,?) AND " + IS_PENDING + "=0",
                new String[]{"Pictures/JS256/","Movies/JS256/"}, DATE_ADDED+" DESC, "+_ID+" DESC")) {
            while (c != null && c.moveToNext() && images.size() < (open ? 60 : 1)) {
                boolean video = "video/mp4".equals(c.getString(1));
                Uri uri = ContentUris.withAppendedId(video ? MediaStore.Video.Media.EXTERNAL_CONTENT_URI
                        : MediaStore.Images.Media.EXTERNAL_CONTENT_URI, c.getLong(0));
                try {
                    images.add(resolver.loadThumbnail(uri,new Size(256,256),null));
                    uris.add(uri);
                } catch (IOException ignored) {}
            }
        } catch (RuntimeException e) {
            if (open) main.post(() -> app.toast("暂时无法读取相册"));
            return;
        }
        main.post(() -> {
            if (app.isDestroyed()) return;
            app.ui.album.thumbnail = images.isEmpty() ? null : images.get(0);
            app.ui.album.invalidate();
            if (open && app.hasWindowFocus()) app.showGallery(uris,images);
        });
    }

    void close() { stop(); io.shutdown(); }
}
