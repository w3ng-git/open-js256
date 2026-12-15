package cn.js256.thermal;

import android.view.View;
import android.widget.SeekBar;
import android.widget.Switch;
import android.widget.TextView;
import java.util.function.Consumer;

final class ProbeSettings {
    private final MainActivity app;
    private final UsbStream source;
    private final Panel panel;
    private final TextView status;
    private Switch wide, automatic;
    private SeekBar minimum, maximum;
    private int gainMode, autoMode, min, max;
    private boolean busy;

    ProbeSettings(MainActivity app, UsbStream source) {
        this.app = app;
        this.source = source;
        panel = new Panel(app,"探头设置");
        status = panel.note("正在读取探头参数…");
        panel.show();
        source.readControls(this::populate);
    }

    void dismiss() { panel.dismiss(); }

    private void populate(UsbControls.State values) {
        if (source.stopped || !panel.isShowing()) return;
        gainMode = values.wide;
        autoMode = values.autoShutter;
        min = values.minSeconds;
        max = values.maxSeconds;
        wide = panel.toggle("宽温模式",gainMode == 1,enabled -> {
            if (busy) return;
            begin();
            source.setWide(enabled,finish(() -> gainMode = enabled ? 1 : 0,true));
        });
        panel.note("宽温使用低增益。更改后拔下并重新插入探头生效。");
        automatic = panel.toggle("自动快门校正",autoMode == 1,enabled -> {
            if (busy) return;
            begin();
            source.setAutoShutter(enabled,finish(() -> autoMode = enabled ? 1 : 0,false));
        });
        if (min >= 0 && max >= 0) {
            minimum = panel.slider("最短间隔 / 秒",0,100,min,null,v -> interval(true,v));
            maximum = panel.slider("最长间隔 / 秒",0,200,max,null,v -> interval(false,v));
        } else {
            panel.note("快门间隔读取失败，重新打开探头设置可重试。");
        }
        restore();
    }

    private void interval(boolean shorter, int seconds) {
        if (busy || seconds == (shorter ? min : max)) return;
        if (shorter ? seconds > max : seconds < min) {
            minimum.setProgress(min);
            maximum.setProgress(max);
            app.toast("最短间隔应小于或等于最长间隔");
            return;
        }
        begin();
        if (shorter) source.setShutterMin(seconds,finish(() -> min = seconds,false));
        else source.setShutterMax(seconds,finish(() -> max = seconds,false));
    }

    private void begin() {
        busy = true;
        status.setText("正在写入探头…");
        enable(wide,false);
        enable(automatic,false);
        enable(minimum,false);
        enable(maximum,false);
    }

    private static void enable(View control, boolean enabled) {
        if (control == null) return;
        control.setEnabled(enabled);
        control.setAlpha(enabled ? 1 : .42f);
    }

    private Consumer<Boolean> finish(Runnable commit, boolean reconnect) {
        return ok -> {
            if (source.stopped) return;
            if (ok) {
                commit.run();
                if (reconnect) app.toast("请拔下并重新插入探头，以应用宽温设置");
            } else app.toast("探头写入失败，请重新读取设置");
            if (panel.isShowing()) restore();
        };
    }

    private void restore() {
        status.setText(gainMode < 0 || autoMode < 0
                ? "灰色选项读取失败，重新打开可重试。"
                : "更改将直接写入当前探头。");
        wide.setChecked(gainMode == 1);
        automatic.setChecked(autoMode == 1);
        enable(wide,gainMode >= 0);
        enable(automatic,autoMode >= 0);
        if (minimum != null) {
            minimum.setProgress(min);
            maximum.setProgress(max);
            enable(minimum,true);
            enable(maximum,true);
        }
        busy = false;
    }
}
