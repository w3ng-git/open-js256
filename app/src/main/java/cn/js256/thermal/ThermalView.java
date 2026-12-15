package cn.js256.thermal;

import android.content.Context;
import android.graphics.*;
import android.view.*;
import java.util.ArrayList;
import java.util.Locale;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;

import static cn.js256.thermal.ThermalFrame.*;

final class ThermalView extends View {
    enum Tool {
        SPOT("单点"), MULTI("多点"), LINE("直线"), AREA("区域");
        final String label;
        Tool(String label) { this.label = label; }
    }

    private final float dp = getResources().getDisplayMetrics().density;
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
    private final Bitmap image = Bitmap.createBitmap(WIDTH, HEIGHT, Bitmap.Config.ARGB_8888);
    private final Bitmap enhanced = Bitmap.createBitmap(WIDTH * 2, HEIGHT * 2, Bitmap.Config.ARGB_8888);
    private final int[] pixels = new int[4 * COUNT];
    private final Standby standby = new Standby();
    private static final DateTimeFormatter STAMP = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");
    boolean useDetail;
    final CameraAlignment alignment = new CameraAlignment(android.os.Build.MODEL);
    VisibleCamera camera;
    int mountTurns;
    Runnable onAlign;
    private float previousX, previousY, previousSpan;
    final TemperatureScale scaleRange = new TemperatureScale();
    private static final int MISSING = 0xff30333a;
    enum Mode { NATIVE, SUPER, Y14 }
    volatile Mode mode = Mode.SUPER;
    private final Matrix transform = new Matrix(), inverse = new Matrix();
    private final float[] xy = new float[2];
    private static final class Mark {
        final Tool kind;
        int a, b;
        Mark(Tool kind, int a, int b) {
            this.kind = kind;
            this.a = a;
            this.b = b;
        }
        boolean range() { return kind == Tool.AREA || kind == Tool.LINE; }
    }

    private final ArrayList<Mark> marks = new ArrayList<>();
    private final ArrayList<RectF> labelBounds = new ArrayList<>();
    private int labelCount;
    private Mark drag;
    private int anchor, initialA, initialB, handle;
    private float downX, downY;
    private boolean moving, existing;
    private final int[] levels = new int[COUNT];
    private final int[] tones = new int[256];
    private final ScaleGestureDetector scale;
    private final GestureDetector gestures;
    private final Stats selection = new Stats();
    private final Stats markStats = new Stats();
    private float zoom = 1, panX, panY, lastX, lastY;
    private boolean scaling;
    private Shader spectrum;
    ThermalFrame frame;
    Palette palette = Palette.IRON;
    Tool tool = Tool.SPOT;
    String status = "";
    int warmupSeconds;
    String timer;
    String temperatureUnit = "°C";
    boolean frozen, hottest, coldest, timestamp, flipX, flipY, jpeg;
    boolean showScale = true, center = true, overlays = true;
    int rotation, brightness, contrast = 100, alarm;
    Runnable onMeasureChanged;

    ThermalView(Context context) {
        super(context);
        setContentDescription("插入探头后，点击右上角连接设备");
        setClickable(true);
        setBackground(Control.rounded(0xff171921, 20 * dp));
        setClipToOutline(true);
        scale = new ScaleGestureDetector(context, new ScaleGestureDetector.SimpleOnScaleGestureListener() {
            @Override public boolean onScaleBegin(ScaleGestureDetector detector) {
                lastX = detector.getFocusX();
                lastY = detector.getFocusY();
                return true;
            }

            @Override public boolean onScale(ScaleGestureDetector detector) {
                float before = zoom;
                zoom = Math.max(1, Math.min(4, zoom * detector.getScaleFactor()));
                float factor = zoom / before;
                panX = panX * factor + (1-factor) * (lastX / getWidth() - 0.5f)
                        + (detector.getFocusX() - lastX) / getWidth();
                panY = panY * factor + (1-factor) * (lastY / getHeight() - 0.5f)
                        + (detector.getFocusY() - lastY) / getHeight();
                lastX = detector.getFocusX();
                lastY = detector.getFocusY();
                constrain();
                invalidate();
                return true;
            }
        });
        scale.setQuickScaleEnabled(false);
        gestures = new GestureDetector(context, new GestureDetector.SimpleOnGestureListener() {
            @Override public boolean onDown(android.view.MotionEvent e) { return true; }
            @Override public boolean onDoubleTap(android.view.MotionEvent e) {
                scaling = true;
                reset();
                return true;
            }
        });
        reset();
    }

    void clearMarks() {
        marks.clear();
        drag = null;
        changed();
    }

    void reset() {
        zoom = 1;
        panX = panY = 0;
        clearMarks();
    }

    private void constrain() {
        float limit = (zoom - 1) / 2;
        panX = Math.max(-limit, Math.min(limit, panX));
        panY = Math.max(-limit, Math.min(limit, panY));
    }

    void changed() {
        if (onMeasureChanged != null) onMeasureChanged.run();
        invalidate();
    }

    Stats stats() {
        if (!overlays || marks.isEmpty()) return frame.stats;
        Mark last = marks.get(marks.size()-1);
        if (!last.range()) return frame.stats;
        frame.measure(selection, last.a, last.b, last.kind == Tool.LINE);
        return selection;
    }

    void update(ThermalFrame next) {
        if ((frame == null) != (next == null)) {
            setContentDescription(next == null ? "插入探头后，点击右上角连接设备" : "热图，轻触测温，双指缩放，双击复位");
            requestLayout();
        }
        boolean advance = frame != next && !frozen;
        if (advance && frame != null && next != null && (frame.systemCorrected != next.systemCorrected
                || frame.calibrationProgress > 0 && next.calibrationProgress == 0)) {
            scaleRange.resetAuto();
        }
        frame = next;
        if (next == null) {
            useDetail = false;
            scaleRange.resetAuto();
        }
        if (next != null) {
            for (int i = 0; i < tones.length; i++) {
                int color = palette.colors[adjust(i)];
                if (tones[i] != color) spectrum = null;
                tones[i] = color;
            }
            if (advance || scaleRange.high <= scaleRange.low) scaleRange.follow(next.stats);
            useDetail = mode == Mode.SUPER && next.contributors > 0 && next.stats.count > 0;
            boolean intensity = mode == Mode.Y14 || (next.stats.count == 0 && !scaleRange.absolute);
            for (int i = 0; i < COUNT; i++) {
                int level = intensity ? next.luminance[i] : scaleRange.level(next.display[i]);
                levels[i] = level;
                if (!useDetail) pixels[i] = level < 0 ? MISSING : tones[level];
            }
            if (useDetail) {
                for (int i = 0; i < next.detail.length; i++) {
                    int level = scaleRange.level(next.detail[i]);
                    pixels[i] = level < 0 ? MISSING : tones[level];
                }
                enhanced.setPixels(pixels, 0, WIDTH*2, 0, 0, WIDTH*2, HEIGHT*2);
            } else {
                image.setPixels(pixels, 0, WIDTH, 0, 0, WIDTH, HEIGHT);
            }
        }
        changed();
    }

    private int adjust(int level) {
        return Math.min(255, Math.max(0, (level - 128) * contrast / 100 + 128 + brightness));
    }

    Bitmap thumbnail(Palette p) {
        Bitmap bitmap = Bitmap.createBitmap(WIDTH, HEIGHT, Bitmap.Config.ARGB_8888);
        int[] copy = new int[COUNT];
        if (frame != null) {
            for (int i = 0; i < COUNT; i++) copy[i] = levels[i] < 0 ? MISSING : p.colors[adjust(levels[i])];
        } else {
            for (int i = 0; i < COUNT; i++) copy[i] = p.colors[255 - i / WIDTH];
        }
        bitmap.setPixels(copy, 0, WIDTH, 0, 0, WIDTH, HEIGHT);
        return bitmap;
    }

    void orient(int turns) {
        if (rotation == turns) return;
        // Rotate the normalized pan offset with the detector. Mark coordinates
        // stay in the original grid, including on a frozen frame.
        int delta = (turns - rotation + 4) % 4;
        for (int i = 0; i < delta; i++) {
            float oldX = panX;
            panX = flipX == flipY ? -panY : panY;
            panY = flipX == flipY ? oldX : -oldX;
        }
        rotation = turns;
        requestLayout();
        changed();
    }

    void flip(boolean horizontal, boolean vertical) {
        if (flipX != horizontal) panX = -panX;
        if (flipY != vertical) panY = -panY;
        flipX = horizontal;
        flipY = vertical;
        changed();
    }

    private void map(float w, float h) {
        float factor = (rotation % 2 == 0 ? w / WIDTH : w / HEIGHT) * zoom;
        transform.setTranslate(-WIDTH/2f, -HEIGHT/2f);
        transform.postRotate(90 * rotation);
        transform.postScale(flipX ? -factor : factor, flipY ? -factor : factor);
        transform.postTranslate(w * (.5f + panX), h * (.5f + panY));
    }

    private int index(float x, float y) {
        transform.invert(inverse);
        xy[0] = x; xy[1] = y;
        inverse.mapPoints(xy);
        return Math.max(0, Math.min(WIDTH-1, (int)xy[0])) +
                WIDTH * Math.max(0, Math.min(HEIGHT-1, (int)xy[1]));
    }

    private float distanceTo(int pixel, float x, float y) {
        locate(pixel);
        return (float)Math.hypot(xy[0]-x, xy[1]-y);
    }

    private void beginMark(int at, float x, float y) {
        anchor = at;
        downX = x;
        downY = y;
        existing = false;
        moving = false;
        handle = 1;
        for (int i = marks.size()-1; i >= 0; i--) {
            Mark mark = marks.get(i);
            float a = distanceTo(mark.a, x, y), b = distanceTo(mark.b, x, y);
            int mid = ((mark.a / WIDTH + mark.b / WIDTH) / 2) * WIDTH
                    + (mark.a % WIDTH + mark.b % WIDTH) / 2;
            if (Math.min(a, b) < 19*dp) handle = a < b ? 0 : 1;
            else if (mark.range() && distanceTo(mid, x, y) < 22*dp) handle = 2;
            else continue;
            drag = mark;
            initialA = mark.a;
            initialB = mark.b;
            existing = true;
            return;
        }
        drag = new Mark(tool, at, at);
    }

    private void moveMark(int at) {
        if (!drag.range()) {
            drag.a = drag.b = at;
        } else if (handle == 2) {
            int dx = Math.clamp(at % WIDTH - anchor % WIDTH, -Math.min(initialA % WIDTH, initialB % WIDTH),
                    WIDTH - 1 - Math.max(initialA % WIDTH, initialB % WIDTH));
            int dy = Math.clamp(at / WIDTH - anchor / WIDTH, -Math.min(initialA / WIDTH, initialB / WIDTH),
                    HEIGHT - 1 - Math.max(initialA / WIDTH, initialB / WIDTH));
            drag.a = initialA + dy * WIDTH + dx;
            drag.b = initialB + dy * WIDTH + dx;
        } else if (handle == 0) drag.a = at;
        else drag.b = at;
    }

    private boolean sameGroup(Mark mark) {
        return drag.range() ? mark.kind == drag.kind : !mark.range();
    }

    private void commitMark() {
        if (existing) marks.remove(drag);
        if (!existing || moving) {
            if (drag.kind == Tool.SPOT) marks.removeIf(mark -> !mark.range());
            int limit = drag.range() ? 3 : 4;
            int sameKind = 0;
            for (Mark mark : marks) if (sameGroup(mark)) sameKind++;
            if (sameKind >= limit) {
                for (int i = 0; i < marks.size(); i++) {
                    if (sameGroup(marks.get(i))) {
                        marks.remove(i);
                        break;
                    }
                }
            }
            marks.add(drag);
        }
        drag = null;
    }

    private void alignCamera(MotionEvent event) {
        float x = event.getX(), y = event.getY(), span = 0;
        if (event.getPointerCount() > 1) {
            span = (float)Math.hypot(x - event.getX(1), y - event.getY(1));
            x = (x + event.getX(1)) / 2;
            y = (y + event.getY(1)) / 2;
        }
        // Undo display zoom, mirroring and rotation. Calibration stays in phone coordinates.
        map(getWidth(), getHeight());
        transform.invert(inverse);
        inverse.postTranslate(-WIDTH / 2f, -HEIGHT / 2f);
        inverse.postRotate(90 * mountTurns);
        xy[0] = x;
        xy[1] = y;
        inverse.mapPoints(xy);
        if (event.getActionMasked() == MotionEvent.ACTION_MOVE && (span > 0) == (previousSpan > 0)) {
            float factor = previousSpan > 0 ? span / previousSpan : 1;
            alignment.adjust(previousX, previousY, xy[0], xy[1], factor);
            onAlign.run();
            invalidate();
        }
        previousX = xy[0];
        previousY = xy[1];
        previousSpan = span;
    }

    @Override public boolean onTouchEvent(MotionEvent event) {
        if (frame == null) return false;
        if (onAlign != null) {
            alignCamera(event);
            return true;
        }
        int action = event.getActionMasked();
        if (action == MotionEvent.ACTION_DOWN) scaling = false;
        if (event.getPointerCount() > 1 || action == MotionEvent.ACTION_CANCEL) {
            scaling = true;
            if (drag != null && existing) {
                drag.a = initialA;
                drag.b = initialB;
            }
            drag = null;
            changed();
        }
        gestures.onTouchEvent(event);
        scale.onTouchEvent(event);
        if (scaling || !overlays) return true;
        map(getWidth(), getHeight());
        float x = event.getX(), y = event.getY();
        int at = index(x, y);
        if (action == MotionEvent.ACTION_DOWN) beginMark(at, x, y);
        else if (drag != null) {
            if (Math.hypot(x-downX, y-downY) > 4*dp) moving = true;
            if (moving) moveMark(at);
            if (action == MotionEvent.ACTION_UP) {
                commitMark();
                performClick();
            }
        }
        changed();
        return true;
    }

    @Override public boolean performClick() { super.performClick(); return true; }

    @Override protected void onDraw(Canvas canvas) {
        if (getWidth() == 0 || getHeight() == 0) return;
        canvas.scale(dp, dp);
        drawScene(canvas, getWidth()/dp, getHeight()/dp, false);
    }

    void export(Canvas c) {
        c.drawColor(0xff0c0e12);
        float w = rotation % 2 == 0 ? 384 : 512;
        float h = rotation % 2 == 0 ? 512 : 384;
        float s = Math.min(c.getWidth()/w, c.getHeight()/h);
        c.save();
        c.translate((c.getWidth()-w*s)/2, (c.getHeight()-h*s)/2);
        c.scale(s, s);
        c.clipRect(0,0,w,h);
        drawScene(c, w, h, true);
        c.restore();
    }

    private void drawVisible(Canvas c) {
        Bitmap visible = camera.image;
        c.save();
        c.concat(transform);
        c.clipRect(0, 0, WIDTH, HEIGHT);
        c.translate(WIDTH / 2f, HEIGHT / 2f);
        // Manual quarter turns correct the probe mount only. Both layers follow the display.
        c.rotate(-90 * mountTurns);
        c.translate(alignment.x(), alignment.y());
        float ratio = alignment.focal() / camera.focalPixels;
        c.scale(ratio, ratio);
        c.rotate(camera.orientation);
        paint.setAlpha(Math.round(alignment.opacity * 2.55f));
        c.drawBitmap(visible, -visible.getWidth() / 2f, -visible.getHeight() / 2f, paint);
        paint.setAlpha(255);
        c.restore();
    }

    private void drawScene(Canvas c, float w, float h, boolean export) {
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(Color.WHITE);
        paint.setTextAlign(Paint.Align.CENTER);
        paint.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        if (frame == null) {
            standby.draw(c, w, h, status);
            return;
        }
        map(w,h);
        c.save();
        c.concat(transform);
        if (useDetail) c.scale(.5f, .5f);
        c.drawBitmap(useDetail ? enhanced : image, 0, 0, paint);
        c.restore();
        if (camera != null && camera.image != null) drawVisible(c);
        float factor = Math.min(1, Math.min(w/300, h/256));
        c.save();
        c.scale(factor, factor);
        w /= factor;
        h /= factor;
        map(w,h);
        labelCount = 0;
        if (warmupSeconds > 0) {
            String notice = frozen || export ? "预热期间采集，读数可能有偏差"
                    : "预热中 · 还需 " + warmupSeconds + " 秒，读数可能有偏差";
            tag(c, notice, w/2, h-27, w, h, Control.AMBER);
        }
        if (overlays && (onAlign == null || export)) {
            if (showScale && mode != Mode.Y14 && frame.stats.count > 0) {
                drawScale(c, w, h);
                reserve(w-47,h/2-100,w,h/2+100);
            }
            if (frame.stats.count > 0) {
                if (hottest) marker(c, frame.stats.hot, 0xffff6451, w, h);
                if (coldest) marker(c, frame.stats.cold, 0xff62caff, w, h);
            }
            if (center && (tool != Tool.SPOT || (marks.isEmpty() && drag == null))) spot(c, index(w/2, h/2), w, h);
            for (Mark mark : marks) if (mark != drag) drawMark(c, mark, w, h);
            if (drag != null) drawMark(c, drag, w, h);
        }
        if (timestamp && export) {
            tag(c, STAMP.format(LocalDateTime.now()), 0, h-24, w, h, Color.WHITE);
        }
        if (frame.calibrationProgress > 0 && !export) {
            tag(c, "系统校正  " + frame.calibrationProgress + "/" + FlatField.FRAMES + "  ·  保持稳定",
                    w/2, 25, w, h, Control.AMBER);
        } else if (frame.systemCorrected && overlays && (frozen || export)) {
            tag(c, frozen && !export ? "已冻结 · 系统已校正" : "系统已校正", 0, 25, w, h, Control.AMBER);
        } else if (frozen && !export) tag(c, "已冻结", 0, 25, w, h, Color.WHITE);
        if (timer != null && !export) tag(c, "●  " + timer, w-38, 25, w,h,0xffff7979);
        else if (zoom > 1.01f) tag(c, String.format(Locale.ROOT, "%.1f×",zoom), w-32,25,w,h,Color.WHITE);
        if (alarm > 0 && celsius(frame.stats.max) >= alarm)
            tag(c, "高温提醒", w/2, timestamp && export ? h-58 : h-27, w,h, 0xffff755e);
        c.restore();
    }

    String unit() { return temperatureUnit; }

    private void drawMark(Canvas c, Mark mark, float w, float h) {
        if (!mark.range()) {
            spot(c, mark.a, w, h);
            return;
        }
        locate(mark.a);
        float x = xy[0], y = xy[1];
        locate(mark.b);
        float endX = xy[0], endY = xy[1];
        boolean line = mark.kind == Tool.LINE;
        paint.setColor(Color.WHITE);
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(1.5f);
        paint.setShadowLayer(3, 0, 1, 0xcc000000);
        if (line) c.drawLine(x, y, endX, endY, paint);
        else c.drawRect(Math.min(x,endX), Math.min(y,endY), Math.max(x,endX), Math.max(y,endY), paint);
        paint.clearShadowLayer();
        paint.setStyle(Paint.Style.FILL);
        c.drawCircle(x,y,3,paint);
        c.drawCircle(endX,endY,3,paint);
        float labelY = Math.min(y, endY) - 18;
        if (labelY < 55) labelY = Math.min(h - 20, Math.max(y, endY) + 18);
        frame.measure(markStats, mark.a, mark.b, line);
        tag(c, "均值 " + value(markStats.average(), unit()) + unit(),
                (x+endX)/2, Math.max(55, labelY), w, h, Color.WHITE);
    }

    private void locate(int index) {
        xy[0] = index % WIDTH + .5f;
        xy[1] = index / WIDTH + .5f;
        transform.mapPoints(xy);
    }

    private void marker(Canvas c, int i, int color, float w, float h) {
        locate(i);
        paint.setColor(Color.WHITE);
        c.drawCircle(xy[0],xy[1],5,paint);
        paint.setColor(color);
        c.drawCircle(xy[0],xy[1],3.5f,paint);
        if (xy[0] >= 0 && xy[0] < w && xy[1] >= 0 && xy[1] < h) {
            tag(c, value(frame.readings[i], unit()) + unit(), xy[0], xy[1] < 50 ? xy[1]+22 : xy[1]-22, w,h,color);
        }
    }

    private void spot(Canvas c, int i, float w, float h) {
        locate(i);
        float x = xy[0], y = xy[1];
        if (x < 0 || x > w || y < 0 || y > h) return;
        c.save();
        c.translate(x,y);
        paint.setStyle(Paint.Style.STROKE);
        paint.setColor(0x80000000);
        paint.setStrokeWidth(3.4f);
        for (int pass=0; pass<2; pass++) {
            c.drawCircle(0,0,8.2f,paint);
            for (int a=0;a<4;a++) { c.drawLine(5,0,14,0,paint); c.rotate(90); }
            paint.setColor(Color.WHITE);
            paint.setStrokeWidth(1.7f);
        }
        paint.setStyle(Paint.Style.FILL);
        c.drawCircle(0,0,1.4f,paint);
        c.restore();
        float labelY = y < 89 ? Math.max(55, y + 34) : y - 34;
        tag(c, value(frame.readings[i], unit()) + unit(), x, labelY, w, h, Color.WHITE);
    }

    private void reserve(float left, float top, float right, float bottom) {
        if (labelCount == labelBounds.size()) labelBounds.add(new RectF());
        labelBounds.get(labelCount++).set(left,top,right,bottom);
    }

    private boolean available(float x, float y, float half) {
        for (int i = 0; i < labelCount; i++) {
            if (labelBounds.get(i).intersects(x-half-3,y-15,x+half+3,y+15)) return false;
        }
        return true;
    }

    private void tag(Canvas c, String text, float x, float y, float w, float h, int color) {
        paint.setTextSize(13);
        float half = paint.measureText(text)/2 + 10;
        x = Math.max(half+12,Math.min(w-12-half,x));
        y = Math.max(18, Math.min(h-18, y));
        // Keep the scale clear and stagger nearby readings vertically.
        if (overlays && showScale && Math.abs(y-h/2)<115) x = Math.min(x,w-51-half);
        for (int step = 1; step <= 8 && !available(x,y,half); step++) {
            float offset = ((step+1)/2)*30f;
            float candidate = y + (step % 2 == 1 ? -offset : offset);
            if (candidate >= 18 && candidate <= h-18 && available(x,candidate,half)) {
                y = candidate;
                break;
            }
        }
        reserve(x-half,y-12.5f,x+half,y+12.5f);
        paint.setColor(0xc0111118);
        c.drawRoundRect(x-half,y-12.5f,x+half,y+12.5f,9,9,paint);
        paint.setColor(color);
        c.drawText(text,x,y+4.5f,paint);
    }

    private void drawScale(Canvas c, float w, float h) {
        float x = w - 25, half = Math.min(79, h * .19f);
        paint.setTextSize(11);
        paint.setColor(Color.WHITE);
        paint.setShadowLayer(3,0,1,Color.BLACK);
        if (scaleRange.absolute) c.drawText("固定",x,h/2-half-25,paint);
        c.drawText(value(scaleRange.high, unit()),x,h/2-half-9,paint);
        c.drawText(value(scaleRange.low, unit()),x,h/2+half+17,paint);
        paint.clearShadowLayer();
        paint.setColor(0x88ffffff);
        c.drawRoundRect(x-4,h/2-half-1,x+4,h/2+half+1,4,4,paint);
        paint.setColor(Color.WHITE);
        if (spectrum == null) spectrum = new LinearGradient(0,1,0,0,tones,null,Shader.TileMode.CLAMP);
        c.save();
        c.translate(x,h/2-half);
        c.scale(1,half*2);
        paint.setShader(spectrum);
        c.drawRoundRect(-3,0,3,1,3,3/(half*2),paint);
        paint.setShader(null);
        c.restore();
    }

    void palette(Palette next) {
        palette = next;
        spectrum = null;
        update(frame);
    }
}
