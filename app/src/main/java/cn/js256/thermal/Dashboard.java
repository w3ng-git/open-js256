package cn.js256.thermal;

import android.content.Context;
import android.graphics.*;
import android.view.*;
import android.widget.LinearLayout;

import static cn.js256.thermal.Control.*;
import static cn.js256.thermal.Control.Icon.*;

final class Dashboard extends ViewGroup {
    private final float d = getResources().getDisplayMetrics().density;
    final ThermalView viewer;
    final Control usb, freeze, album, record, meter, color, photo, sr, rotate, fusion;
    final FusionControls alignment;
    private final LinearLayout header, tools, capture;
    private final Control calibration;
    private final Summary stats;
    private final StreamInfo info;

    Dashboard(MainActivity app) {
        super(app);
        setBackgroundColor(0xff0c0e12);
        setOnApplyWindowInsetsListener((v, insets) -> {
            Insets edges = insets.getInsets(WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
            setPadding(edges.left, edges.top, edges.right, edges.bottom);
            return insets;
        });
        viewer = new ThermalView(app);
        addView(viewer);
        stats = new Summary(app);
        addView(stats);
        viewer.onMeasureChanged = stats::invalidate;
        header = row(app);
        header.addView(new Control(app, BRAND,null,"JS256",null), flex());
        calibration = new Control(app, CALIBRATION,"校正","系统误差校正",v -> app.systemCalibration());
        header.addView(calibration,px(66),-1);
        header.addView(new Control(app, SLIDERS,null,"设置",v -> app.options()),px(48),-1);
        usb = new Control(app, USB,"连接设备","连接设备",v -> app.connect(true));
        header.addView(usb, px(105), -1);
        info = new StreamInfo(app);
        addView(info);
        tools = row(app);
        tools.setBackground(rounded(0xff191b21, d * 23));
        tools.setPadding(px(4),0,px(4),0);
        color = new Control(app, PALETTE,"调色板","调色板",v -> app.palettes());
        meter = new Control(app, METER,"测温","测温工具",v -> app.measurements());
        freeze = new Control(app, PAUSE,"冻结","冻结画面",v -> app.freeze());
        sr = new Control(app, SR,"超分","热成像超分",v -> app.resolution());
        tools.addView(color,flex());
        tools.addView(meter,flex());
        tools.addView(sr,flex());
        fusion = new Control(app, FUSION,"融合","主摄与热成像融合",v -> app.alignCamera());
        tools.addView(fusion,flex());
        tools.addView(freeze,flex());
        rotate = new Control(app, ROTATE,"旋转","旋转画面",v -> app.rotate());
        tools.addView(rotate,flex());
        capture = row(app);
        album = new Control(app, ALBUM,null,"相册",v -> app.gallery());
        photo = new Control(app, PHOTO,null,"拍照",v -> app.snapshot());
        record = new Control(app, VIDEO,null,"开始录像",v -> app.video());
        capture.addView(album,flex());
        capture.addView(photo,px(88),-1);
        capture.addView(record,flex());
        alignment = new FusionControls(app, viewer);
        alignment.panel.setVisibility(GONE);
        addView(alignment.panel);
    }

    private int px(float value) { return Math.round(value * d); }

    private LinearLayout row(Context context) {
        LinearLayout row = new LinearLayout(context);
        row.setOrientation(LinearLayout.HORIZONTAL);
        addView(row);
        return row;
    }

    private LinearLayout.LayoutParams flex() {
        return new LinearLayout.LayoutParams(0, LayoutParams.MATCH_PARENT, 1);
    }

    private void place(View v, float x, float y, float w, float h) {
        int width = Math.max(1,px(w)), height = Math.max(1,px(h));
        v.measure(MeasureSpec.makeMeasureSpec(width, MeasureSpec.EXACTLY),
                MeasureSpec.makeMeasureSpec(height, MeasureSpec.EXACTLY));
        int left = getPaddingLeft() + px(x), top = getPaddingTop() + px(y);
        v.layout(left,top,left + width,top + height);
    }

    @Override protected void onMeasure(int width, int height) {
        setMeasuredDimension(MeasureSpec.getSize(width), MeasureSpec.getSize(height));
    }

    @Override protected void onLayout(boolean changed, int left, int top, int right, int bottom) {
        float w = (getWidth() - getPaddingLeft() - getPaddingRight()) / d;
        float h = (getHeight() - getPaddingTop() - getPaddingBottom()) / d;
        float aspect = viewer.frame == null || viewer.rotation % 2 == 0 ? .75f : 4f/3;
        float margin = Math.min(16,w*.04f);
        if (w > h * 1.14f) {
            float side = Math.max(260,Math.min(w*.42f,405));
            float available = w - side - 3 * margin;
            float vw = Math.min(available,(h-16)*aspect);
            place(viewer,margin+(available-vw)/2,(h-vw/aspect)/2,vw,vw/aspect);
            float x = w - margin - side;
            float item = Math.min(74,h/4.85f);
            place(header,x,0,side,item*.9f);
            place(info,x,item*.9f,side,item*.55f);
            if (viewer.onAlign != null) {
                float start = item * 1.5f;
                place(alignment.panel,x,start,side,h-start-4);
                return;
            }
            place(stats,x,h*.409f-item/2,side,item);
            place(tools,x,h*.63f-item*.46f,side,item*.92f);
            place(capture,x,h*.86f-item*.55f,side,item*1.1f);
        } else {
            float bar = Math.min(60, h*.087f);
            float metadata = Math.min(35,h*.046f);
            float summary = Math.min(80, h*.112f);
            float menu = Math.min(71,h*.1f);
            float shutter = Math.min(106,h*.147f);
            float width = Math.min(550,w-2*margin);
            float x = (w-width)/2;
            float area = h - bar - metadata - summary - menu - shutter;
            float vw = Math.min(width,area*aspect);
            place(header,x,0,width,bar);
            place(info,x,bar,width,metadata);
            if (viewer.frame == null) place(viewer,x,bar+metadata,width,area);
            else place(viewer,(w-vw)/2,bar+metadata+(area-vw/aspect)/2,vw,vw/aspect);
            if (viewer.onAlign != null) {
                float height = shutter+menu+summary;
                place(alignment.panel,x,h-height,width,height-4);
                return;
            }
            place(stats,x,h-shutter-menu-summary,width,summary);
            place(tools,x,h-shutter-menu,width,menu);
            place(capture,x,h-shutter,width,shutter);
        }
    }

    void showAlignment(boolean show) {
        viewer.onAlign = show ? alignment::update : null;
        if (show) alignment.begin();
        alignment.panel.setVisibility(show ? VISIBLE : GONE);
        stats.setVisibility(show ? GONE : VISIBLE);
        tools.setVisibility(show ? GONE : VISIBLE);
        capture.setVisibility(show ? GONE : VISIBLE);
        viewer.invalidate();
    }

    void updateFusion() {
        fusion.active = viewer.camera != null;
        boolean waiting = fusion.active && viewer.camera.image == null;
        fusion.label = waiting ? "等待" : "融合";
        fusion.setContentDescription(waiting ? "等待主摄画面，轻点调整或关闭" :
                fusion.active ? "主摄融合，调整或关闭" : "开启主摄融合");
        fusion.invalidate();
    }

    void calibrationState(boolean collecting, boolean applied) {
        calibration.active = collecting || applied;
        calibration.label = collecting ? "采集中" : applied ? "已校正" : "校正";
        calibration.setContentDescription(collecting ? "停止采集" : applied ?
                "系统误差已校正，重新校正或关闭" : "系统误差校正");
        calibration.invalidate();
    }

    void state(String label, boolean connected) {
        calibration.setVisibility(connected ? VISIBLE : GONE);
        if (!connected) calibrationState(false,false);
        usb.label = label;
        usb.active = connected;
        usb.setContentDescription(label);
        usb.invalidate();
        info.update();
        boolean y14 = viewer.mode == ThermalView.Mode.Y14;
        color.active = !y14 && viewer.scaleRange.absolute;
        color.setContentDescription("调色板，" + (y14 ? "原图亮度" : color.active ? "绝对温标" : "自动温标"));
        color.invalidate();
        sr.active = viewer.mode == ThermalView.Mode.SUPER;
        sr.icon = y14 ? Y14 : SR;
        sr.label = y14 ? "原图" : "超分";
        sr.setContentDescription(y14 ? "成像模式，Y14 原图" : sr.active ? "热成像超分，已开启 2 倍" : "热成像超分，已关闭");
        sr.invalidate();
        updateFusion();
        rotate.setEnabled(viewer.frame != null);
        rotate.setAlpha(rotate.isEnabled() ? 1 : .48f);
        freeze.icon = viewer.frozen ? PLAY : PAUSE;
        freeze.label = viewer.frozen ? "继续" : "冻结";
        freeze.active = viewer.frozen;
        freeze.setContentDescription(freeze.label);
        freeze.invalidate();
        meter.active = viewer.tool != ThermalView.Tool.SPOT;
        meter.label = meter.active ? viewer.tool.label : "测温";
        meter.invalidate();
        boolean recording = viewer.timer != null;
        record.icon = recording ? STOP : VIDEO;
        record.setContentDescription(recording ? "停止录像" : "开始录像");
        record.invalidate();
        for (Control action : new Control[]{fusion,freeze,photo,record}) {
            action.setEnabled(viewer.frame != null);
            action.setAlpha(action.isEnabled() ? 1 : .48f);
        }
    }

    void frameArrived(long millis) {
        if (info.contributors != info.currentMode()) info.update();
        if (info.since == 0) info.since = millis;
        else info.frames++;
        if (millis - info.since >= 1000) {
            info.rate = Math.round(1000f * info.frames / (millis - info.since)) + " FPS";
            info.since = millis;
            info.frames = 0;
            info.update();
        }
    }

    private final class StreamInfo extends View {
        final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        long since;
        int frames;
        String rate = "— FPS";
        String mode = "";

        StreamInfo(MainActivity app) {
            super(app);
            setOnClickListener(v -> app.resolution());
            paint.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        }

        int contributors;

        int currentMode() {
            if (viewer.frame == null || !viewer.useDetail) return 0;
            return Math.min(2, viewer.frame.contributors);
        }

        void update() {
            contributors = currentMode();
            if (viewer.frame == null) {
                frames = 0;
                since = 0;
                rate = "— FPS";
            }
            if (viewer.mode == ThermalView.Mode.Y14) mode = "Y14 原图";
            else if (viewer.mode == ThermalView.Mode.NATIVE) mode = "";
            else if (viewer.frame == null) mode = "超分 512×384";
            else if (contributors == 0) mode = "原生显示";
            else mode = contributors > 1 ? "多帧 512×384" : "单帧 512×384";
            setContentDescription("原生 256×192  " + mode + "  " + rate);
            invalidate();
        }

        @Override protected void onDraw(Canvas c) {
            c.scale(d, d);
            float w = getWidth()/d;
            float y = getHeight()/d/2 + 2;
            paint.setTextSize(Math.min(12, w/23));
            paint.setTextAlign(Paint.Align.LEFT);
            paint.setColor(MUTED);
            c.drawText("原生 256×192",4,y,paint);
            float left = 4 + paint.measureText("原生 256×192");
            if (!mode.isEmpty()) {
                paint.setStrokeWidth(1.2f);
                c.drawLine(left+9,y-4,left+20,y-4,paint);
                c.drawLine(left+16,y-8,left+20,y-4,paint);
                c.drawLine(left+16,y,left+20,y-4,paint);
                paint.setColor(AMBER);
                c.drawText(mode,left+30,y,paint);
            }
            paint.setColor(viewer.frame == null ? MUTED : 0xff80dfbf);
            paint.setTextAlign(Paint.Align.RIGHT);
            c.drawText(viewer.frozen ? "已冻结" : rate,w-4,y,paint);
        }
    }

    private final class Summary extends View {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Typeface medium = Typeface.create("sans-serif-medium",Typeface.NORMAL);
        private final String[] names = {"最高", "平均", "最低"};
        private final int[] colors = {0xffff775c, 0xffa5aab7, 0xff5ebcff};

        Summary(Context context) { super(context); }

        @Override protected void onDraw(Canvas c) {
            c.scale(d,d);
            float width = getWidth()/d, h = getHeight()/d;
            float cell = width / 3;
            ThermalFrame.Stats data = viewer.frame == null ? null : viewer.stats();
            paint.setStrokeCap(Paint.Cap.ROUND);
            for (int i = 0; i < 3; i++) {
                float center = cell * (i + .5f);
                if (i > 0) {
                    paint.setStrokeWidth(.8f);
                    paint.setColor(0xff2d3038);
                    c.drawLine(i*cell,h/2-14,i*cell,h/2+14,paint);
                }
                paint.setColor(colors[i]);
                float cy = h/2 - 15, cx = center - 17;
                paint.setStrokeWidth(1.7f);
                if (i != 1) {
                    int sign = i == 0 ? 1 : -1;
                    c.drawLine(cx,cy-5*sign,cx,cy+5*sign,paint);
                    c.drawLine(cx, cy-5*sign, cx-3.5f, cy-1.4f*sign, paint);
                    c.drawLine(cx, cy-5*sign, cx+3.5f, cy-1.4f*sign, paint);
                } else {
                    c.drawLine(cx-4,cy-2,cx+4,cy-2,paint);
                    c.drawLine(cx-4,cy+2,cx+4,cy+2,paint);
                }
                paint.setTypeface(Typeface.DEFAULT);
                paint.setColor(MUTED);
                paint.setTextSize(12);
                c.drawText(names[i],center-7,cy+4.5f,paint);
                float reading = data == null ? 0 : i == 0 ? data.max : i == 1 ? data.average() : data.min;
                String value = ThermalFrame.value(reading, viewer.unit());
                paint.setTextSize(Math.min(26,(cell-23)/(value.length()*.55f)));
                paint.setColor(data == null ? 0xff8a8e9c : INK);
                paint.setTypeface(medium);
                float extent = paint.measureText(value);
                float start = center-(extent+17)/2;
                c.drawText(value,start,h/2+19,paint);
                paint.setTextSize(13);
                paint.setColor(MUTED);
                c.drawText(viewer.unit(),start+extent+2,h/2+18,paint);
            }
        }
    }
}
