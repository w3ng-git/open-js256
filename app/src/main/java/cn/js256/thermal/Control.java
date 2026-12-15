package cn.js256.thermal;

import android.content.Context;
import android.graphics.*;
import android.graphics.drawable.RippleDrawable;
import android.content.res.ColorStateList;
import android.graphics.drawable.GradientDrawable;
import android.view.View;

/** Consistent 24-unit icon grid for the camera controls. */
final class Control extends View {
    static final int INK = 0xfff8f8fa, AMBER = 0xffffb04b, MUTED = 0xffa8aab4;
    enum Icon { BRAND, USB, CALIBRATION, SLIDERS, PALETTE, METER, FUSION, SR, Y14, PAUSE, PLAY, ROTATE, ALBUM, PHOTO, VIDEO, STOP }
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path path = new Path();
    private final Rect thumbnailCrop = new Rect();
    private final RectF thumbnailBounds = new RectF(-22, -22, 22, 22);
    private final float dp = getResources().getDisplayMetrics().density;
    private final Shader spectrum = new SweepGradient(12, 12, new int[]{
            0xffff5f43, 0xffffd749, 0xff6aeb87, 0xff44cbff, 0xff7e59ff, 0xffff48a1, 0xffff5f43}, null);
    private final Shader amber = new LinearGradient(-47, -14, 48, 20,
            0xffffc261, 0xffff9555, Shader.TileMode.CLAMP);
    Icon icon;
    String label;
    boolean active;
    Bitmap thumbnail;

    Control(Context context, Icon icon, String caption, String description, OnClickListener click) {
        super(context);
        this.icon = icon;
        this.label = caption;
        setContentDescription(description);
        if (click != null) {
            setOnClickListener(click);
            setFocusable(true);
            setBackground(new RippleDrawable(ColorStateList.valueOf(0x35ffffff), null,
                    rounded(0xffffffff, dp * 26)));
        }
    }

    static GradientDrawable rounded(int color, float radius) {
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(color);
        bg.setCornerRadius(radius);
        return bg;
    }

    @Override protected void onDraw(Canvas c) {
        float w = getWidth() / dp, h = getHeight() / dp;
        c.scale(dp, dp);
        paint.reset();
        paint.setAntiAlias(true);
        paint.setStrokeCap(Paint.Cap.ROUND);
        paint.setStrokeJoin(Paint.Join.ROUND);
        paint.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        paint.setColor(active ? AMBER : INK);
        if (icon == Icon.BRAND) {
            c.translate(3, h / 2 - 12);
            if (w >= 77 && w < 105) c.scale(w/105, w/105, 0, 12);
            paint.setStrokeWidth(3.3f);
            c.save();
            c.rotate(19, 12, 12);
            int[] colors = {0xffae66ff, 0xfffd537b, 0xffff843c, 0xffffbe4c, 0xffffe996};
            for (int i = 0; i < 5; i++) {
                paint.setColor(colors[i]);
                float top = 1 + Math.abs(i - 2) * 3 - (i - 2);
                c.drawLine(2 + 5*i, top, 2 + 5*i, top + 22 - 6*Math.abs(i - 2), paint);
            }
            c.restore();
            if (w < 77) return;
            paint.setColor(INK);
            paint.setTypeface(Typeface.create("sans-serif", Typeface.BOLD));
            paint.setTextSize(21);
            paint.setLetterSpacing(0.015f);
            c.drawText("JS256", 35, 19.5f, paint);
            return;
        }
        c.translate(w / 2, h / 2);
        if (icon == Icon.CALIBRATION) {
            paint.setColor(active ? 0xff403328 : 0xff202228);
            c.drawRoundRect(2-w/2,-18,w/2-2,18,18,18,paint);
            paint.setColor(active ? AMBER : INK);
            paint.setTextAlign(Paint.Align.CENTER);
            paint.setTextSize(13.5f);
            c.drawText(label,0,4.6f,paint);
            return;
        }
        if (icon == Icon.USB) {
            paint.setColor(0xff17332d);
            if (!active) paint.setShader(amber);
            paint.setAlpha(isPressed() ? 195 : 255);
            c.drawRoundRect(2-w/2, -18, w/2-2, 18, 19, 19, paint);
            paint.setShader(null);
            paint.setColor(active ? 0xff74e5bd : 0xff291907);
            paint.setTextSize(13.5f);
            paint.setFakeBoldText(true);
            float start = -(paint.measureText(label) + 19) / 2;
            if (active) c.drawCircle(start+6, 0, 3.8f, paint);
            else {
                paint.setStrokeWidth(2);
                c.drawLine(start, 0, start+11, 0, paint);
                c.drawLine(start+5.5f, -5.5f, start+5.5f, 5.5f, paint);
            }
            c.drawText(label, start+19, 4.6f, paint);
            return;
        }
        if (icon == Icon.SLIDERS) {
            paint.setColor(0xff202228);
            c.drawCircle(0,0,18,paint);
            paint.setColor(INK);
            c.scale(.88f, .88f);
        }
        if ((icon == Icon.SR || icon == Icon.FUSION) && active) {
            paint.setColor(0x22ffae53);
            c.drawRoundRect(-w/2+3, -h/2+6, w/2-3, h/2-6, 16, 16, paint);
            paint.setColor(AMBER);
        }
        if (icon == Icon.PHOTO) {
            float r = Math.min(35, h / 2 - 3);
            if (isPressed()) r -= 2;
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth(2.8f);
            paint.setColor(isEnabled() ? AMBER : INK);
            c.drawCircle(0, 0, r, paint);
            paint.setStyle(Paint.Style.FILL);
            paint.setColor(INK);
            c.drawCircle(0, 0, r - 5.4f, paint);
            return;
        }
        if (icon == Icon.ALBUM && thumbnail != null) {
            path.reset();
            path.addRoundRect(thumbnailBounds, 13, 13, Path.Direction.CW);
            c.clipPath(path);
            int side = Math.min(thumbnail.getWidth(), thumbnail.getHeight());
            int left = (thumbnail.getWidth() - side)/2, top = (thumbnail.getHeight() - side)/2;
            thumbnailCrop.set(left, top, left + side, top + side);
            c.drawBitmap(thumbnail, thumbnailCrop, thumbnailBounds, paint);
            return;
        }
        if (icon == Icon.ALBUM || icon == Icon.VIDEO || icon == Icon.STOP) {
            paint.setColor(0xff23262d);
            c.drawCircle(0, 0, 25, paint);
            paint.setColor(INK);
        }
        if (label != null) {
            paint.setTextAlign(Paint.Align.CENTER);
            paint.setTextSize(12);
            c.drawText(label, 0, 21, paint);
            c.translate(0, -9.5f);
        }
        c.translate(-12, -12);
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(1.75f);
        path.reset();
        switch (icon) {
            case SLIDERS -> {
                c.drawLine(3, 7, 7, 7, paint); c.drawLine(13, 7, 21, 7, paint);
                c.drawCircle(10, 7, 2.8f, paint);
                c.drawLine(3, 17, 12, 17, paint); c.drawLine(18, 17, 21, 17, paint);
                c.drawCircle(15, 17, 2.8f, paint);
            }
            case PALETTE -> {
                paint.setShader(spectrum);
                paint.setStrokeWidth(5.6f);
                c.drawCircle(12, 12, 8.1f, paint);
            }
            case FUSION -> {
                path.moveTo(2, 8);
                path.lineTo(12, 2.5f);
                path.lineTo(22, 8);
                path.lineTo(12, 13.5f);
                path.close();
                c.drawPath(path, paint);
                for (int y = 12; y <= 16; y += 4) {
                    c.drawLine(2, y, 12, y + 5.5f, paint);
                    c.drawLine(12, y + 5.5f, 22, y, paint);
                }
            }
            case SR, Y14 -> {
                c.drawRoundRect(0, 3, 24, 21, 5, 5, paint);
                paint.setStyle(Paint.Style.FILL);
                paint.setTextSize(icon == Icon.Y14 ? 10 : 12);
                paint.setFakeBoldText(true);
                c.drawText(icon == Icon.Y14 ? "Y14" : "2×", 12, 16, paint);
            }
            case METER -> {
                for (int i = 0; i < 4; i++) {
                    path.reset();
                    path.moveTo(3, 8); path.lineTo(3, 5); path.quadTo(3, 3, 5, 3); path.lineTo(8, 3);
                    c.drawPath(path, paint);
                    c.rotate(90, 12, 12);
                }
                c.drawCircle(12, 12, 3.4f, paint);
            }
            case PAUSE, PLAY -> {
                c.drawCircle(12, 12, 9.4f, paint);
                if (icon == Icon.PAUSE) {
                    c.drawLine(10, 8.7f, 10, 15.3f, paint);
                    c.drawLine(14, 8.7f, 14, 15.3f, paint);
                } else {
                    path.moveTo(10, 8); path.lineTo(16, 12); path.lineTo(10, 16); path.close();
                    paint.setStyle(Paint.Style.FILL);
                    c.drawPath(path, paint);
                }
            }
            case ROTATE -> {
                c.drawArc(2.8f, 2.8f, 21.2f, 21.2f, -27, 304, false, paint);
                path.moveTo(20.4f, 2.5f); path.lineTo(20.4f, 8); path.lineTo(15, 8);
                c.drawPath(path, paint);
                c.drawRoundRect(9, 8, 14.5f, 16, 1, 1, paint);
            }
            case ALBUM -> {
                c.drawRoundRect(2.8f, 3.5f, 21.2f, 20.5f, 4, 4, paint);
                c.drawCircle(8.5f, 9, 1.3f, paint);
                path.moveTo(4, 18); path.lineTo(9, 13.5f); path.lineTo(12, 16);
                path.lineTo(16, 11.5f); path.lineTo(21, 16);
                c.drawPath(path, paint);
            }
            case VIDEO -> {
                c.drawRoundRect(1.5f, 5, 16, 19, 3.2f, 3.2f, paint);
                path.moveTo(16, 10); path.lineTo(22, 6.5f); path.lineTo(22, 17.5f);
                path.lineTo(16, 14); c.drawPath(path, paint);
                paint.setColor(0xffff6559);
                paint.setStyle(Paint.Style.FILL);
                c.drawCircle(6.5f, 10, 1.85f, paint);
            }
            case STOP -> {
                paint.setStyle(Paint.Style.FILL);
                paint.setColor(0xffff514f);
                c.drawRoundRect(3, 3, 21, 21, 5, 5, paint);
            }
        }
    }
}
