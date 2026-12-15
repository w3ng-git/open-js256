package cn.js256.thermal;

import android.content.res.ColorStateList;
import android.graphics.Typeface;
import android.view.Gravity;
import android.widget.LinearLayout;
import android.widget.LinearLayout.LayoutParams;
import android.widget.SeekBar;
import android.widget.TextView;

import java.util.Locale;
import java.util.function.IntConsumer;

import static cn.js256.thermal.Control.*;

/** Inline controls keep the full thermal preview visible while matching landmarks. */
final class FusionControls {
    final LinearLayout panel;
    private final ThermalView viewer;
    private final CameraAlignment alignment;
    private final TextView status, distance, opacity;
    private final SeekBar depth, mix;

    FusionControls(MainActivity app, ThermalView viewer) {
        panel = new LinearLayout(app);
        this.viewer = viewer;
        alignment = viewer.alignment;
        panel.setOrientation(LinearLayout.VERTICAL);
        panel.setBackground(rounded(0xff191b21, dp(22)));
        panel.setPadding(dp(12), dp(6), dp(12), dp(8));
        LinearLayout heading = row();
        TextView title = label(alignment.phone.label, 14, INK);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        heading.addView(title, flex());
        status = label("", 13, AMBER);
        heading.addView(status);
        TextView hint = label("拖动可见光画面对齐，双指缩放", 13, MUTED);
        panel.addView(hint, new LayoutParams(-1, 0, .74f));

        LinearLayout depthRow = row();
        distance = label("", 13, INK);
        depth = slider(depthRow, "目标距离", 161, distance, position -> {
            // Fine steps up close, then 5 cm steps out to 5 m and a no-parallax setting.
            int cm = position <= 80 ? 20 + position : 100 + 5 * (position - 80);
            alignment.distanceCm = position == 161 ? 0 : cm;
            updateValues();
        });
        LinearLayout mixRow = row();
        opacity = label("", 13, INK);
        mix = slider(mixRow, "可见光", 80, opacity, position -> {
            alignment.opacity = position + 10;
            updateValues();
        });

        LinearLayout actions = row();
        button(actions, "关闭融合", false, () -> app.finishAlignment(false));
        button(actions, "重置对齐", false, () -> {
            alignment.reset();
            update();
            viewer.invalidate();
        });
        button(actions, "完成", true, () -> app.finishAlignment(true));
    }

    void begin() {
        int cm = alignment.distanceCm;
        int position = cm == 0 ? 161 : cm <= 100 ? cm - 20 : 80 + (cm - 100) / 5;
        depth.setProgress(position);
        mix.setProgress(alignment.opacity - 10);
        updateValues();
        update();
    }

    private void updateValues() {
        int cm = alignment.distanceCm;
        distance.setText(cm == 0 ? "远景" : String.format(Locale.ROOT, "%.2f m", cm / 100f));
        opacity.setText(String.format(Locale.ROOT, "%d%%", alignment.opacity));
    }

    void update() {
        boolean ready = viewer.camera != null && viewer.camera.image != null;
        status.setText(ready ? "主摄缩放  " + Math.round(alignment.scale * 100) + "%" : "等待主摄画面");
    }

    private int dp(int n) { return Math.round(n * panel.getResources().getDisplayMetrics().density); }

    private LayoutParams flex() { return new LayoutParams(0, -1, 1); }

    private LinearLayout row() {
        LinearLayout row = new LinearLayout(panel.getContext());
        row.setGravity(Gravity.CENTER_VERTICAL);
        panel.addView(row, new LayoutParams(-1, 0, 1));
        return row;
    }

    private TextView label(String name, int size, int color) {
        TextView text = new TextView(panel.getContext());
        text.setText(name);
        text.setTextSize(size);
        text.setTextColor(color);
        text.setGravity(Gravity.CENTER_VERTICAL);
        text.setSingleLine(true);
        return text;
    }

    private void button(LinearLayout row, String text, boolean primary, Runnable click) {
        TextView item = label(text, 14, primary ? 0xff291907 : INK);
        item.setGravity(Gravity.CENTER);
        item.setBackground(rounded(primary ? AMBER : 0xff2b2e37, dp(13)));
        item.setOnClickListener(view -> click.run());
        LayoutParams params = flex();
        params.setMargins(dp(2), dp(2), dp(2), dp(2));
        row.addView(item, params);
    }

    private SeekBar slider(LinearLayout row, String name, int max, TextView value, IntConsumer change) {
        row.addView(label(name, 14, INK), dp(60), -1);
        SeekBar bar = new SeekBar(panel.getContext());
        bar.setMax(max);
        bar.setContentDescription(name);
        bar.setProgressTintList(ColorStateList.valueOf(AMBER));
        bar.setThumbTintList(ColorStateList.valueOf(AMBER));
        row.addView(bar, flex());
        value.setGravity(Gravity.CENTER_VERTICAL | Gravity.END);
        row.addView(value, dp(54), -1);
        bar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar seekBar, int progress, boolean user) {
                if (user) change.accept(progress);
                viewer.invalidate();
            }
            @Override public void onStartTrackingTouch(SeekBar seekBar) {}
            @Override public void onStopTrackingTouch(SeekBar seekBar) {}
        });
        return bar;
    }
}
