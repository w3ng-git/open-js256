package cn.js256.thermal;

import android.graphics.*;
import android.text.TextPaint;
import android.text.TextUtils;

/** Connection state for the viewfinder. All geometry is in density-independent pixels. */
final class Standby {
    private final TextPaint paint = new TextPaint(Paint.ANTI_ALIAS_FLAG);
    private final Path contour = new Path();
    private final Typeface bold = Typeface.create("sans-serif", Typeface.BOLD);
    private final Shader glow = new RadialGradient(0, 0, 105,
            new int[]{0x52fc8435, 0x16ee813e, 0x00fe853a}, null, Shader.TileMode.CLAMP);
    private final Shader gold = new LinearGradient(-14, -33, 18, 32,
            0xffffe398, 0xffff813b, Shader.TileMode.CLAMP);

    void draw(Canvas c, float w, float h, String status) {
        c.drawColor(0xff14161c);
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(0x1baeb7ca);
        for (float y = 15; y < h; y += 15) {
            for (float x = 15; x < w; x += 15) c.drawCircle(x, y, .65f, paint);
        }
        drawContours(c, w, h, 0xff9a65fd);
        c.save();
        c.rotate(180, w/2, h/2);
        drawContours(c, w, h, 0xffff8943);
        c.restore();

        float scale = Math.min(1.12f, Math.min(w / 325, h / 327));
        c.save();
        c.translate(w / 2, h / 2 - 34 * scale);
        c.scale(scale, scale);
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(Color.WHITE);
        paint.setShader(glow);
        c.drawCircle(0, 0, 105, paint);
        paint.setShader(null);
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(1);
        paint.setColor(0x38ffaf67);
        c.drawCircle(0, 0, 66, paint);
        paint.setColor(0x22ff9957);
        c.drawCircle(0, 0, 81, paint);
        paint.setStrokeCap(Paint.Cap.ROUND);
        c.save();
        for (int i = 0; i < 60; i++) {
            boolean cardinal = i % 15 == 0;
            paint.setColor(cardinal ? 0xffffb060 : 0x58ffb461);
            paint.setStrokeWidth(cardinal ? 1.8f : .9f);
            c.drawLine(0, -75, 0, cardinal ? -65 : -72, paint);
            c.rotate(6);
        }
        c.restore();
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(0x35ff963b);
        c.drawCircle(0, 0, 51, paint);
        paint.setStyle(Paint.Style.STROKE);
        paint.setColor(0x77ffaf59);
        c.drawCircle(0, 0, 51, paint);
        // USB-C connector with the cable terminating inside the focus ring.
        paint.setColor(Color.WHITE);
        paint.setShader(gold);
        paint.setStrokeWidth(2.8f);
        c.drawRoundRect(-11, -27, 11, -9, 4, 4, paint);
        c.drawLine(-5, -20, 5, -20, paint);
        c.drawRoundRect(-17, -10, 17, 16, 6, 6, paint);
        c.drawLine(-5, 17, -5, 27, paint);
        c.drawLine(5, 17, 5, 27, paint);
        c.drawLine(-6, 3, 6, 3, paint);
        paint.setShader(null);
        c.restore();

        paint.setTextAlign(Paint.Align.CENTER);
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(Control.INK);
        paint.setTypeface(bold);
        paint.setTextSize(Math.min(21, 16 + 5 * scale));
        String headline = status.isEmpty() ? "等待连接" : status;
        c.drawText(TextUtils.ellipsize(headline, paint, w - 26, TextUtils.TruncateAt.END).toString(),
                w/2, h/2 + 83*scale, paint);
        paint.setTypeface(Typeface.DEFAULT);
        paint.setColor(0xffc0c2ce);
        paint.setTextSize(Math.min(13.5f, w/21));
        String hint = "插入探头后，点击右上角「连接设备」";
        if (status.equals("正在连接 JS256")) hint = "请按系统提示完成授权";
        if (status.startsWith("连接中断")) hint = "请保持探头连接，或点右上角立即重试";
        c.drawText(hint, w/2, h/2 + 83*scale + 26, paint);
    }

    private void drawContours(Canvas c, float w, float h, int color) {
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(.9f);
        for (int i = 0; i < 22; i++) {
            float offset = i * .0125f;
            contour.rewind();
            contour.moveTo(-4, h * (.54f + offset));
            contour.cubicTo(w * (.37f - offset), h * (.66f + offset),
                    -w * .08f, h * (.86f + offset * .6f), w * (.41f - offset), h * (.92f + offset));
            contour.cubicTo(w * .58f, h * (.94f + offset), w * .74f, h * (.87f + offset), w+5, h * (1.07f+offset));
            paint.setColor(color);
            paint.setAlpha(12 + 3*i);
            c.drawPath(contour, paint);
        }
    }
}
