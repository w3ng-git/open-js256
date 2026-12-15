package cn.js256.thermal;

import android.Manifest;
import android.app.*;
import android.content.*;
import android.content.pm.PackageManager;
import android.graphics.*;
import android.hardware.display.DisplayManager;
import android.hardware.usb.*;
import android.net.Uri;
import android.os.*;
import android.provider.Settings;
import android.view.*;
import android.widget.*;
import android.window.OnBackInvokedCallback;
import android.window.OnBackInvokedDispatcher;
import java.util.List;
import java.util.Locale;
import cn.js256.thermal.ThermalView.Mode;
import static cn.js256.thermal.FlatField.Mode.PATTERN;
import static cn.js256.thermal.FlatField.Mode.SYSTEM;

public final class MainActivity extends Activity implements UsbStream.Listener {
    private static final String USB_GRANT = "cn.js256.thermal.USB_GRANT";
    private static final int[] RETRY_MS = {400, 1000, 2000};
    private static final long WARMUP_MS = 10_000;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Runnable retry = this::retryConnection;
    private int attempts;
    private long firstFrameAt;
    private boolean resumeProbe;
    private UsbManager manager;
    private DisplayManager displays;
    private boolean useCamera;
    private final OnBackInvokedCallback alignmentBack = () -> finishAlignment(true);
    private final DisplayManager.DisplayListener orientation = new DisplayManager.DisplayListener() {
        @Override public void onDisplayAdded(int id) {}
        @Override public void onDisplayRemoved(int id) {}
        @Override public void onDisplayChanged(int id) {
            if (getDisplay().getDisplayId() == id) orientPreview();
        }
    };
    private UsbStream stream;
    private UsbDevice waiting;
    private boolean started, cameraAsked;
    private String state = "连接设备";
    private ProbeSettings probe;
    private static final List<String> UNITS = List.of("°C","°F","K");
    private Captures captures;
    private ThermalView view;
    private SharedPreferences prefs;
    Dashboard ui;

    @Override protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        manager = getSystemService(UsbManager.class);
        displays = getSystemService(DisplayManager.class);
        ui = new Dashboard(this);
        view = ui.viewer;
        setContentView(ui);
        captures = new Captures(this);
        prefs = getSharedPreferences("display",MODE_PRIVATE);
        String oldUnit = prefs.getBoolean("fahrenheit",false) ? "°F" : "°C";
        view.temperatureUnit = prefs.getString("unit",oldUnit);
        boolean oldExtremes = prefs.getBoolean("extremes",false);
        view.hottest = prefs.getBoolean("hottest",oldExtremes);
        view.coldest = prefs.getBoolean("coldest",oldExtremes);
        view.center = prefs.getBoolean("center",true);
        view.showScale = prefs.getBoolean("scale",true);
        view.mode = prefs.getBoolean("y14",false) ? Mode.Y14
                : prefs.getBoolean("fusion",true) ? Mode.SUPER : Mode.NATIVE;
        if (prefs.getBoolean("absolute",false))
            view.scaleRange.setLimits(prefs.getFloat("lower",0),prefs.getFloat("upper",0));
        view.timestamp = prefs.getBoolean("timestamp",false);
        view.jpeg = prefs.getBoolean("jpeg",false);
        view.mountTurns = prefs.getInt("mountTurns",0);
        CameraAlignment alignment = view.alignment;
        alignment.opacity = prefs.getInt("visibleOpacity",40);
        alignment.distanceCm = prefs.getInt("distanceCm",100);
        alignment.scale = prefs.getFloat("visibleScale",1);
        alignment.shiftX = prefs.getFloat("visibleX",0);
        alignment.shiftY = prefs.getFloat("visibleY",0);
        view.flipX = prefs.getBoolean("mirror",false);
        view.flipY = prefs.getBoolean("flip",false);
        view.brightness = prefs.getInt("brightness",0);
        view.contrast = prefs.getInt("contrast",100);
        view.alarm = prefs.getInt("alarm",0);
        view.palette(Palette.valueOf(prefs.getString("palette","IRON")));
        refresh();
        IntentFilter filter = new IntentFilter(USB_GRANT);
        filter.addAction(UsbManager.ACTION_USB_DEVICE_DETACHED);
        filter.addAction(UsbManager.ACTION_USB_DEVICE_ATTACHED);
        registerReceiver(events, filter, RECEIVER_NOT_EXPORTED);
    }

    @Override protected void onStart() {
        super.onStart();
        started = true;
        displays.registerDisplayListener(orientation,main);
        orientPreview();
        captures.gallery(false);
        attempts = 0;
        UsbDevice attached = device();
        if (waiting != null && !waiting.equals(attached)) waiting = null;
        if (attached != null) connect(false);
        else if (resumeProbe) recover("未检测到 JS256，请检查 OTG 连接");
    }

    @Override protected void onResume() {
        super.onResume();
        // Some devices deliver the grant while our Activity is in the background.
        if (waiting != null && manager.hasPermission(waiting)) connect(false);
    }

    @Override protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        if (started && UsbManager.ACTION_USB_DEVICE_ATTACHED.equals(intent.getAction())) connect(false);
    }

    @Override protected void onStop() {
        started = false;
        displays.unregisterDisplayListener(orientation);
        resumeProbe = stream != null || main.hasCallbacks(retry);
        message("");
        super.onStop();
    }

    @Override protected void onDestroy() {
        unregisterReceiver(events);
        captures.close();
        super.onDestroy();
    }

    private UsbDevice device() {
        if (manager != null) {
            for (UsbDevice d : manager.getDeviceList().values()) if (UsbStream.matches(d)) return d;
        }
        return null;
    }

    private final BroadcastReceiver events = new BroadcastReceiver() {
        @Override public void onReceive(Context context, Intent intent) {
            String action = intent.getAction();
            if (USB_GRANT.equals(action)) {
                UsbDevice requested = waiting;
                if (requested == null || !requested.getDeviceName().equals(intent.getIdentifier())) return;
                waiting = null;
                if (started && requested.equals(device())) {
                    if (manager.hasPermission(requested)) connect(false);
                    else message("USB 授权未通过");
                }
                return;
            }
            if (!started) return;
            if (UsbManager.ACTION_USB_DEVICE_ATTACHED.equals(action)) {
                if (device() != null) connect(false);
            } else if (UsbManager.ACTION_USB_DEVICE_DETACHED.equals(action)) {
                UsbDevice removed = intent.getParcelableExtra(UsbManager.EXTRA_DEVICE, UsbDevice.class);
                if (UsbStream.matches(removed) && (removed.equals(waiting)
                        || stream != null && removed.equals(stream.device) || main.hasCallbacks(retry))) {
                    waiting = null;
                    message("设备已断开");
                }
            }
        }
    };

    private static String usbId(UsbDevice device) {
        return String.format(Locale.ROOT, "%04X:%04X", device.getVendorId(), device.getProductId());
    }

    void connect(boolean user) {
        if (!started) return;
        UsbDevice target = device();
        if (user) {
            attempts = 0;
            main.removeCallbacks(retry);
            waiting = null;
            if (target == null) message("");
        }
        if (stream != null && target != null && !stream.device.equals(target)) message("");
        if (waiting != null && (!waiting.equals(target) || manager.hasPermission(waiting))) waiting = null;
        if (user && (target == null || stream != null)) {
            Panel panel = new Panel(this,"USB 设备");
            if (target == null) {
                panel.note("请插入 JS256 热成像探头。若手机未识别，可在 vivo 系统设置中搜索并打开 OTG，再重新插入。");
                if (manager != null) {
                    for (UsbDevice usb : manager.getDeviceList().values()) {
                        for (int i = 0; i < usb.getInterfaceCount(); i++) {
                            if (usb.getInterface(i).getInterfaceClass() == UsbConstants.USB_CLASS_VIDEO) {
                                panel.note("检测到其他 USB 视频设备  " + usbId(usb) + "，预期 0BDA:3901。");
                                break;
                            }
                        }
                    }
                }
                panel.choice("重新检测",true,() -> {
                    if (device() == null) toast("未检测到 JS256");
                    else connect(false);
                });
            } else {
                panel.note("JS256  ·  256 × 192  ·  USB " + usbId(target));
                panel.choice("探头设置",false,this::probeOptions);
                panel.choice("重新连接",true,() -> { closeStream(); connect(true); });
            }
            panel.show();
            return;
        }
        if (target == null || stream != null || waiting != null || cameraAsked) return;
        closeStream();
        view.reset();
        view.frozen = false;
        view.update(null);
        state = "连接中";
        view.status = "正在连接 JS256";
        refresh();
        if (checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
            if (user && prefs.getBoolean("asked",false) && !shouldShowRequestPermissionRationale(Manifest.permission.CAMERA)) {
                Panel panel = new Panel(this,"允许相机权限");
                panel.note("Android 需要相机权限才能访问 USB 视频探头。请在应用权限中允许使用相机。");
                panel.choice("打开应用设置",true,() -> startActivity(new Intent(
                        Settings.ACTION_APPLICATION_DETAILS_SETTINGS,Uri.parse("package:"+getPackageName()))));
                panel.show();
                message("等待相机权限");
            } else {
                cameraAsked = true;
                prefs.edit().putBoolean("asked",true).apply();
                requestPermissions(new String[]{Manifest.permission.CAMERA},1);
            }
            return;
        }
        try {
            if (!manager.hasPermission(target)) {
                waiting = target;
                PendingIntent callback = PendingIntent.getBroadcast(this,0,
                        new Intent(USB_GRANT).setPackage(getPackageName()).setIdentifier(target.getDeviceName()),
                        PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_CANCEL_CURRENT);
                manager.requestPermission(target,callback);
                return;
            }
            stream = new UsbStream(manager,target,this);
            stream.start();
        } catch (RuntimeException error) {
            waiting = null;
            message("无法获得 USB 访问权限");
        }
    }

    @Override public void onRequestPermissionsResult(int code, String[] names, int[] grants) {
        super.onRequestPermissionsResult(code,names,grants);
        if (code == 1) {
            cameraAsked = false;
            if (grants.length > 0 && grants[0] == PackageManager.PERMISSION_GRANTED) {
                if (device() == null) message("请连接 JS256");
                else connect(false);
            } else message("连接探头需要相机权限");
        }
    }

    private void closeStream() {
        main.removeCallbacks(retry);
        if (stream != null) {
            stream.stopped = true;
            stream = null;
        }
        if (view.onAlign != null) finishAlignment(true);
        closeCamera();
        captures.stop();
        if (probe != null) {
            probe.dismiss();
            probe = null;
        }
        getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
    }

    private void message(String detail) {
        closeStream();
        state = "连接设备";
        view.status = detail == null ? "设备连接失败" : detail;
        view.frozen = false;
        view.update(null);
        refresh();
    }

    private void recover(String reason) {
        if (attempts >= RETRY_MS.length) {
            message(reason);
            return;
        }
        message("连接中断，正在重试 " + (attempts + 1) + "/" + RETRY_MS.length);
        main.postDelayed(retry,RETRY_MS[attempts++]);
    }

    private void retryConnection() {
        if (!started || stream != null) return;
        if (device() == null) recover("未检测到 JS256，请检查 OTG 连接");
        else connect(false);
    }

    @Override public void frame(UsbStream source, ThermalFrame frame) {
        if (source.stopped) return;
        String notice = source.fusion.apply(frame,view.mode == Mode.SUPER);
        runOnUiThread(() -> {
            if (source != stream || source.stopped) return;
            if (notice != null) toast(notice);
            long now = SystemClock.elapsedRealtime();
            if (view.frame == null) {
                if (useCamera) openCamera();
                firstFrameAt = now;
                state = "已连接";
                view.status = "";
                getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
            }
            long age = now - firstFrameAt;
            if (age >= 2000) attempts = 0;
            if (view.camera != null) {
                boolean ready = view.camera.image != null;
                view.camera.pair(view.frozen);
                if (ready != (view.camera.image != null)) {
                    if (view.onAlign != null) ui.alignment.update();
                    ui.updateFusion();
                }
            }
            if (!view.frozen) {
                ThermalFrame previous = view.frame;
                if (previous == null || (previous.calibrationProgress > 0) != (frame.calibrationProgress > 0)
                        || previous.systemCorrected != frame.systemCorrected) {
                    ui.calibrationState(frame.calibrationProgress > 0,frame.systemCorrected);
                }
                view.warmupSeconds = (int)Math.max(0,(WARMUP_MS - age + 999) / 1000);
                view.update(frame);
            }
            ui.frameArrived(now);
            source.displayed();
            if (!ui.usb.active) refresh();
        });
    }

    @Override public void failed(UsbStream source, String reason) {
        runOnUiThread(() -> { if (started && stream == source) recover(reason); });
    }

    @Override public void calibrated(UsbStream source, boolean ok) {
        runOnUiThread(() -> {
            if (stream != source) return;
            if (ok) {
                boolean hadReference = source.fusion.correction() != null || source.fusion.collecting() != null;
                source.fusion.clearReference();
                if (!view.frozen) view.scaleRange.resetAuto();
                toast(hadReference ? "已发送快门校正指令，已清除软件校正" : "已发送快门校正指令");
            } else toast("校正请求失败");
        });
    }

    void refresh() {
        ui.state(state,stream != null && view.frame != null);
    }

    void toast(String message) {
        if (!isDestroyed()) Toast.makeText(this,message,Toast.LENGTH_SHORT).show();
    }

    // Decode already normalizes the JS256 plane to portrait. Display rotation
    // is counterclockwise, while Canvas rotates clockwise in screen coordinates.
    private void orientPreview() {
        int turns = (view.mountTurns + 4 - getDisplay().getRotation()) % 4;
        view.orient(turns);
        ui.rotate.active = view.mountTurns != 0;
        ui.rotate.label = view.mountTurns == 0 ? "旋转" : "+" + (90 * view.mountTurns) + "°";
        ui.rotate.setContentDescription("顺时针旋转 90 度，当前偏转 " + (90 * view.mountTurns) + " 度");
        ui.rotate.invalidate();
    }

    void rotate() {
        view.mountTurns = (view.mountTurns + 1) % 4;
        prefs.edit().putInt("mountTurns",view.mountTurns).apply();
        orientPreview();
    }

    private void openCamera() {
        useCamera = true;
        view.camera = new VisibleCamera(this, reason -> {
            finishAlignment(false);
            toast(reason + "，已切回热成像");
        });
    }

    private void closeCamera() {
        if (view.camera != null) {
            view.camera.close();
            view.camera = null;
            view.invalidate();
        }
    }

    void alignCamera() {
        if (view.frame == null || view.onAlign != null) return;
        if (view.frozen && view.camera == null) {
            toast("请先继续取景，再开启主摄融合");
            return;
        }
        if (view.camera == null) openCamera();
        ui.showAlignment(true);
        getOnBackInvokedDispatcher().registerOnBackInvokedCallback(
                OnBackInvokedDispatcher.PRIORITY_DEFAULT, alignmentBack);
    }

    void finishAlignment(boolean enabled) {
        useCamera = enabled;
        if (!enabled) closeCamera();
        if (view.onAlign != null) {
            getOnBackInvokedDispatcher().unregisterOnBackInvokedCallback(alignmentBack);
            ui.showAlignment(false);
        }
        saveAlignment();
        refresh();
    }

    private void saveAlignment() {
        CameraAlignment alignment = view.alignment;
        prefs.edit().putInt("visibleOpacity",alignment.opacity)
                .putInt("distanceCm",alignment.distanceCm)
                .putFloat("visibleScale",alignment.scale)
                .putFloat("visibleX",alignment.shiftX)
                .putFloat("visibleY",alignment.shiftY).apply();
    }

    void freeze() {
        if (view.frame == null) return;
        if (stream != null && stream.fusion.collecting() != null) {
            toast("请等待校正采集完成");
            return;
        }
        if (!view.frozen && view.camera != null && view.camera.image == null) {
            toast("请等待主摄画面或关闭融合");
            return;
        }
        view.frozen = !view.frozen;
        if (view.frozen) view.update(view.frame.snapshot());
        view.invalidate();
        refresh();
    }

    void snapshot() {
        ui.photo.performHapticFeedback(HapticFeedbackConstants.CONFIRM);
        captures.photo();
    }

    void video() { captures.toggle(); }

    void gallery() { captures.gallery(true); }

    void showGallery(List<Uri> uris, List<Bitmap> images) {
        Panel panel = new Panel(this,"最近拍摄");
        if (images.isEmpty()) panel.note("拍照或录像后，作品会保存在系统相册的 JS256 目录。");
        LinearLayout row = null;
        for (int i = 0; i < images.size(); i++) {
            if (i % 3 == 0) row = panel.row(140);
            Uri uri = uris.get(i);
            boolean video = uri.getPath().contains("/video/");
            panel.tile(row,images.get(i),video ? "▶ 视频" : "照片",false,() -> {
                try {
                    startActivity(new Intent(Intent.ACTION_VIEW).setDataAndType(uri,getContentResolver().getType(uri))
                            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION));
                } catch (ActivityNotFoundException e) {
                    toast("请在系统相册中查看");
                }
            });
        }
        for (int i = images.size(); i % 3 != 0; i++) row.addView(new View(this),panel.flex());
        panel.show();
    }

    void palettes() {
        Panel panel = new Panel(this,"调色板");
        scaleChoice(panel);
        LinearLayout row = null;
        for (Palette p : Palette.values()) {
            if (p.ordinal() % 4 == 0) row = panel.row(122);
            panel.tile(row,view.thumbnail(p),p.title,p == view.palette,() -> {
                view.palette(p);
                prefs.edit().putString("palette",p.name()).apply();
            });
        }
        panel.show();
    }

    private void scaleChoice(Panel panel) {
        if (view.mode == Mode.Y14) {
            panel.choice("Y14 原图按亮度上色  ·  切换成像模式",false,this::resolution);
            return;
        }
        String label = "自动温标  ·  可切换为绝对温标";
        if (view.scaleRange.absolute) {
            label = "绝对温标  ·  " + ThermalFrame.value(view.scaleRange.low,view.unit()) + " 至 "
                    + ThermalFrame.value(view.scaleRange.high,view.unit()) + " " + view.unit();
        }
        panel.choice(label + "   ›",view.scaleRange.absolute,this::scaleOptions);
    }

    private void scaleOptions() {
        Panel panel = new Panel(this,"温标范围");
        TemperatureScale range = view.scaleRange;
        String unit = view.unit();
        panel.choice("自动温标  ·  最小跨度 4 °C",!range.absolute,() -> {
            range.absolute = false;
            range.resetAuto();
            prefs.edit().putBoolean("absolute",false).apply();
            view.update(view.frame);
            refresh();
        });
        panel.section("绝对温标  ·  " + unit);
        panel.note("同一温度保持同一颜色。超出范围的温度使用两端颜色，测温读数仍显示实际值。");
        float lower = prefs.getFloat("lower",TemperatureScale.raw(0,"°C"));
        float upper = prefs.getFloat("upper",TemperatureScale.raw(100,"°C"));
        LinearLayout labels = panel.row(30);
        for (String name : new String[]{"下限","上限"}) {
            TextView label = panel.text(name,13,Control.MUTED);
            label.setGravity(Gravity.CENTER);
            labels.addView(label,panel.flex());
        }
        LinearLayout fields = panel.row(52);
        EditText bottom = panel.number(fields,"温标下限",ThermalFrame.value(lower,unit));
        EditText top = panel.number(fields,"温标上限",ThermalFrame.value(upper,unit));
        TextView message = panel.note("固定范围会在下次打开应用时保留。");
        if (view.frame != null && view.frame.stats.max > view.frame.stats.min) {
            panel.button("填入当前画面范围",false,() -> {
                if (view.frame == null) return;
                bottom.setText(ThermalFrame.value(view.frame.stats.min,unit));
                top.setText(ThermalFrame.value(view.frame.stats.max,unit));
            });
        }
        panel.button("应用绝对温标",true,() -> {
            try {
                float low = Float.parseFloat(bottom.getText().toString().replace(',','.'));
                float high = Float.parseFloat(top.getText().toString().replace(',','.'));
                if (!range.setLimits(TemperatureScale.raw(low,unit),TemperatureScale.raw(high,unit))) {
                    message.setTextColor(0xffff9578);
                    message.setText("请检查温度范围，上限应大于下限且至少相差一个采样刻度。");
                    return;
                }
            } catch (NumberFormatException error) {
                message.setTextColor(0xffff9578);
                message.setText("请输入有效的温度下限和上限。");
                return;
            }
            prefs.edit().putBoolean("absolute",true).putFloat("lower",range.low)
                    .putFloat("upper",range.high).apply();
            panel.dismiss();
            view.update(view.frame);
            refresh();
        });
        panel.show();
    }

    void measurements() {
        Panel panel = new Panel(this,"测温工具");
        panel.note("拖动端点或中心调整位置，轻点标记删除。下方读数对应最近操作的线或框，双击热图复位。");
        for (ThermalView.Tool tool : ThermalView.Tool.values()) {
            String name = switch (tool) {
                case SPOT -> "单点测温";
                case MULTI -> "多点测温  ·  最多 4 点";
                case LINE -> "直线测温  ·  最多 3 条";
                case AREA -> "区域测温  ·  最多 3 个";
            };
            panel.choice(name,view.tool == tool,() -> {
                view.tool = tool;
                view.overlays = true;
                view.changed();
                refresh();
            });
        }
        if (view.frame != null) {
            panel.choice("清空标记",false,view::clearMarks);
            if (view.frame.stats.count > 0)
                panel.choice("导出温度矩阵  ·  CSV (°C)",false,captures::exportTemperatures);
        }
        panel.show();
    }

    void resolution() {
        Panel panel = new Panel(this,"成像模式");
        panel.choice("原生    256 × 192",view.mode == Mode.NATIVE,() -> setMode(Mode.NATIVE));
        panel.choice("2× 超分    512 × 384",view.mode == Mode.SUPER,() -> setMode(Mode.SUPER));
        panel.choice("Y14 原图    256 × 192",view.mode == Mode.Y14,() -> setMode(Mode.Y14));
        panel.note("原生和超分自动降噪。Y14 按亮度上色，暂停温标。冻结后可切换模式对比同一帧。");
        if (stream != null && view.frame != null) {
            FlatField.Correction current = stream.fusion.correction();
            String status = stream.fusion.collecting() == PATTERN ? "采集中" :
                    current != null && current.mode() == PATTERN ? "已标定" : "未标定";
            panel.choice(PATTERN.title + "  ·  " + status + "   ›",false,() -> flatFieldOptions(PATTERN));
        }
        panel.show();
    }

    private void setMode(Mode mode) {
        if (view.mode == mode) return;
        view.mode = mode;
        if (mode == Mode.SUPER && stream != null && view.frozen && view.frame != null && view.frame.contributors == 0)
            stream.fusion.enlargeFrozen(view.frame);
        view.update(view.frame);
        prefs.edit().putBoolean("fusion",mode == Mode.SUPER).putBoolean("y14",mode == Mode.Y14).apply();
        refresh();
    }

    void systemCalibration() {
        if (stream == null || view.frame == null) return;
        if (stream.fusion.cancelReference(SYSTEM)) {
            toast("已停止采集");
            return;
        }
        flatFieldOptions(SYSTEM);
    }

    private void flatFieldOptions(FlatField.Mode mode) {
        UsbStream source = stream;
        if (source == null || view.frame == null) return;
        ThermalFusion fusion = source.fusion;
        FlatField.Correction current = fusion.correction();
        boolean active = current != null && current.mode() == mode;
        FlatField.Mode collecting = fusion.collecting();
        Panel panel = new Panel(this,mode.title);
        if (mode == SYSTEM) {
            panel.dismissLabel("取消");
            if (active) panel.section("已启用  ·  标定基准 " +
                    ThermalFrame.value(current.baseline(),view.unit()) + " " + view.unit());
            panel.note("用于修正探头发热造成的局部偏温。以完整热图右上角 5×5 像素的均温为基准，逐点校正热图、测温、提醒和 CSV。");
        } else {
            panel.note("减少固定颗粒，仅调整原生和超分画面的显示。");
        }
        panel.note("预热后，对准温度均匀的哑光白纸或桌面，让它填满整个视野，避开反光、手印和边缘。采集 " + FlatField.FRAMES + " 帧期间保持稳定。");
        if (current != null && !active) {
            panel.note("采集成功后会替换当前的" + current.mode().title + "。");
        }
        panel.note("本次连接内有效。重新连接或手动快门校正成功后需重新采集。");
        if (collecting == null) {
            String action = mode == SYSTEM ? "校正" : "采集";
            panel.choice((active ? "重新" : "开始") + action,true,() -> {
                if (stream != source || view.frame == null) return;
                if (view.frozen) toast("请先继续取景");
                else if (mode == PATTERN && view.mode == Mode.Y14) toast("请先切换至原生或超分模式");
                else if (view.warmupSeconds > 0) toast("请等待预热结束");
                else {
                    fusion.startReference(mode,view.rotation,view.flipX,view.flipY);
                    if (mode == PATTERN) toast("正在采集均匀平面，请保持稳定");
                }
            });
        } else {
            panel.choice("停止采集  ·  " + collecting.title,false,() -> {
                if (stream == source && fusion.cancelReference(collecting)) toast("已停止采集");
            });
        }
        if (active && collecting == null) {
            panel.choice(mode == SYSTEM ? "关闭校正" : "清除校正",false,() -> {
                if (stream != source || fusion.correction() != current) return;
                fusion.clearReference();
                toast(view.frozen ? "继续取景后生效" : "已清除" + mode.title);
            });
        }
        panel.show();
    }

    private void probeOptions() {
        if (stream == null || view.frame == null) {
            toast("请先连接 JS256 探头");
            return;
        }
        probe = new ProbeSettings(this,stream);
    }

    void options() {
        Panel panel = new Panel(this,"设置");
        panel.choice("探头设置  ·  宽温与自动快门",false,this::probeOptions);
        if (stream != null && view.frame != null) {
            panel.choice("手动快门校正",false,() -> { if (stream != null) stream.calibrate = true; });
        }
        panel.section("温度单位");
        panel.segments(new String[]{"摄氏 °C","华氏 °F","开尔文 K"},UNITS.indexOf(view.unit()),i -> {
            view.temperatureUnit = UNITS.get(i);
            view.update(view.frame);
        });
        panel.section("热图");
        panel.slider("亮度",-80,80,view.brightness,v -> {
            view.brightness = v;
            view.update(view.frame);
        });
        panel.slider("对比度",25,200,view.contrast,v -> {
            view.contrast = v;
            view.update(view.frame);
        });
        scaleChoice(panel);
        panel.toggle("左右镜像",view.flipX,enabled -> view.flip(enabled,view.flipY));
        panel.toggle("上下翻转",view.flipY,enabled -> view.flip(view.flipX,enabled));
        panel.toggle("显示色标",view.showScale,enabled -> { view.showScale = enabled; view.invalidate(); });
        panel.section("测温标记");
        panel.toggle("显示最高温",view.hottest,enabled -> { view.hottest = enabled; view.invalidate(); });
        panel.toggle("显示最低温",view.coldest,enabled -> { view.coldest = enabled; view.invalidate(); });
        panel.toggle("显示中心温度",view.center,enabled -> { view.center = enabled; view.invalidate(); });
        panel.toggle("隐藏全部标记和色标",!view.overlays,hidden -> { view.overlays = !hidden; view.changed(); });
        panel.slider("高温提醒 °C",0,550,view.alarm,v -> {
            view.alarm = v;
            view.invalidate();
        });
        panel.note("达到阈值时在热图上提示。设为 0 关闭提醒。");
        panel.section("照片格式");
        panel.segments(new String[]{"PNG","JPEG"},view.jpeg ? 1 : 0,i -> view.jpeg = i == 1);
        panel.toggle("拍摄时添加时间水印",view.timestamp,enabled -> view.timestamp = enabled);
        panel.choice("恢复默认显示",false,this::resetDisplay);
        panel.choice("关于 JS256",false,this::about);
        panel.setOnDismissListener(dialog -> saveDisplay());
        panel.show();
    }

    private void saveDisplay() {
        prefs.edit().putString("unit",view.unit()).putBoolean("scale",view.showScale)
                .putBoolean("center",view.center).putBoolean("hottest",view.hottest)
                .putBoolean("coldest",view.coldest).putBoolean("flip",view.flipY)
                .putBoolean("mirror",view.flipX).putInt("mountTurns",view.mountTurns)
                .putBoolean("timestamp",view.timestamp).putBoolean("jpeg",view.jpeg)
                .putInt("brightness",view.brightness).putInt("contrast",view.contrast)
                .putInt("alarm",view.alarm).putString("palette",view.palette.name())
                .putBoolean("fusion",view.mode == Mode.SUPER).putBoolean("y14",view.mode == Mode.Y14).apply();
    }

    private void resetDisplay() {
        view.alignment.reset();
        view.alignment.opacity = 40;
        view.alignment.distanceCm = 100;
        finishAlignment(false);
        view.brightness = view.alarm = 0;
        view.contrast = 100;
        view.temperatureUnit = "°C";
        view.mountTurns = 0;
        view.flip(false,false);
        orientPreview();
        view.hottest = view.coldest = view.scaleRange.absolute = false;
        view.scaleRange.resetAuto();
        if (stream != null) stream.fusion.clearReference();
        prefs.edit().remove("absolute").remove("lower").remove("upper").apply();
        view.showScale = view.center = view.overlays = true;
        view.palette(Palette.IRON);
        setMode(Mode.SUPER);
        refresh();
        saveDisplay();
    }

    private void about() {
        Panel panel = new Panel(this,"JS256 热成像  ·  1.5");
        panel.note("连接或恢复取景后，请预热约 10 秒再测温。预热期间读数可能有偏差。");
        panel.note("USB-C 热成像探头  ·  256 × 192\nAndroid 16 及以上  ·  arm64");
        panel.note("照片和无声录像保存到系统相册中的 JS256 目录。温度矩阵保存到 Download/JS256。");
        panel.show();
    }
}
