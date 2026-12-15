package cn.js256.thermal;

import android.app.Dialog;
import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.*;
import android.text.InputType;
import android.graphics.drawable.ColorDrawable;
import android.view.*;
import android.widget.*;
import java.util.function.IntConsumer;

final class Panel extends Dialog {
    private final float density;
    private final LinearLayout body;
    private final Context context;
    private final TextView done;

    Panel(Context context, String title) {
        super(context, android.R.style.Theme_Material_NoActionBar);
        this.context = context;
        density = context.getResources().getDisplayMetrics().density;
        Window window = getWindow();
        window.setGravity(Gravity.BOTTOM);
        window.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
        window.addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND);
        window.setDimAmount(.43f);
        window.setWindowAnimations(android.R.style.Animation_InputMethod);
        setCanceledOnTouchOutside(true);
        ScrollView scroll = new ScrollView(context);
        scroll.setBackground(Control.rounded(0xff1c1e25,dp(26)));
        scroll.setClipToOutline(true);
        body = new LinearLayout(context);
        body.setOrientation(LinearLayout.VERTICAL);
        body.setPadding(dp(20),dp(10),dp(20),dp(22));
        scroll.addView(body);
        View handle = new View(context);
        handle.setBackground(Control.rounded(0xff55565d,dp(3)));
        LinearLayout.LayoutParams grip = new LinearLayout.LayoutParams(dp(32),dp(4));
        grip.gravity = Gravity.CENTER;
        body.addView(handle,grip);
        LinearLayout top = row(58);
        TextView heading = text(title,19,Control.INK);
        heading.setTypeface(Typeface.DEFAULT_BOLD);
        top.addView(heading,flex());
        done = text("完成",15,Control.AMBER);
        done.setGravity(Gravity.CENTER);
        done.setOnClickListener(v -> dismiss());
        top.addView(done,dp(52),-1);
        setContentView(scroll);
        scroll.setOnApplyWindowInsetsListener((v, insets) -> {
            Insets safe = insets.getInsets(WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout()
                    | WindowInsets.Type.ime());
            body.setPadding(dp(20)+safe.left,dp(10)+safe.top,dp(20)+safe.right,dp(20)+safe.bottom);
            return insets;
        });
    }

    @Override public void show() {
        super.show();
        getWindow().setLayout(Math.min(context.getResources().getDisplayMetrics().widthPixels,dp(560)), -2);
    }

    int dp(int n) { return Math.round(density*n); }

    void dismissLabel(String label) { done.setText(label); }

    TextView text(String label, int size, int color) {
        TextView text = new TextView(context);
        text.setText(label);
        text.setTextColor(color);
        text.setTextSize(size);
        text.setGravity(Gravity.CENTER_VERTICAL);
        return text;
    }

    LinearLayout row(int height) {
        LinearLayout row = new LinearLayout(context);
        row.setGravity(Gravity.CENTER_VERTICAL);
        body.addView(row,-1,dp(height));
        return row;
    }

    LinearLayout.LayoutParams flex() {
        return new LinearLayout.LayoutParams(0,-1,1);
    }

    void section(String title) {
        TextView item = text(title,13,Control.AMBER);
        item.setPadding(0,dp(16),0,dp(6));
        item.setTypeface(Typeface.DEFAULT_BOLD);
        body.addView(item);
    }

    void segments(String[] labels, int selected, IntConsumer change) {
        LinearLayout strip = row(46);
        strip.setBackground(Control.rounded(0xff111319,dp(14)));
        strip.setPadding(dp(4),dp(4),dp(4),dp(4));
        for (int i = 0; i < labels.length; i++) {
            int index = i;
            TextView item = text(labels[i],14,Control.INK);
            item.setGravity(Gravity.CENTER);
            item.setOnClickListener(v -> {
                select(strip,index);
                change.accept(index);
            });
            strip.addView(item,flex());
        }
        select(strip,selected);
    }

    private void select(LinearLayout strip, int selected) {
        for (int i = 0; i < strip.getChildCount(); i++) {
            TextView item = (TextView)strip.getChildAt(i);
            item.setSelected(i == selected);
            item.setTextColor(i == selected ? Control.AMBER : Control.MUTED);
            item.setBackground(i == selected ? Control.rounded(0xff403328,dp(11)) : null);
        }
    }

    TextView note(String label) {
        TextView text = text(label,13,Control.MUTED);
        text.setPadding(0,dp(8),0,dp(14));
        text.setLineSpacing(dp(4),1);
        body.addView(text);
        return text;
    }

    EditText number(LinearLayout row, String label, String initial) {
        done.setText("关闭");
        EditText field = new EditText(context);
        field.setContentDescription(label);
        field.setHint(label);
        field.setHintTextColor(Control.MUTED);
        field.setTextColor(Control.INK);
        field.setTextSize(18);
        field.setGravity(Gravity.CENTER);
        field.setSingleLine();
        field.setInputType(InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_FLAG_DECIMAL
                | InputType.TYPE_NUMBER_FLAG_SIGNED);
        field.setSelectAllOnFocus(true);
        field.setText(initial);
        field.setBackground(Control.rounded(0xff101218,dp(12)));
        LinearLayout.LayoutParams lp = flex();
        lp.setMarginEnd(dp(5));
        lp.setMarginStart(dp(5));
        row.addView(field,lp);
        return field;
    }

    void choice(String name, boolean selected, Runnable action) {
        button(name,selected,() -> { dismiss(); action.run(); });
    }

    void button(String name, boolean selected, Runnable action) {
        TextView item = text(name,16,selected ? Control.AMBER : Control.INK);
        item.setPadding(dp(14),0,dp(12),0);
        item.setBackground(Control.rounded(selected ? 0xff3c3228 : 0xff282a32,dp(14)));
        item.setOnClickListener(v -> action.run());
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1,dp(50));
        lp.bottomMargin = dp(7);
        body.addView(item,lp);
    }

    Switch toggle(String name, boolean initial, java.util.function.Consumer<Boolean> change) {
        Switch item = new Switch(context);
        item.setText(name);
        item.setTextColor(Control.INK);
        item.setTextSize(15);
        int[][] states = {{android.R.attr.state_checked}, {}};
        item.setThumbTintList(new ColorStateList(states, new int[]{Control.AMBER, 0xffafb1ba}));
        item.setTrackTintList(new ColorStateList(states, new int[]{0x70ffab52, 0xff42454e}));
        item.setChecked(initial);
        item.setOnCheckedChangeListener((button,checked) -> change.accept(checked));
        body.addView(item,-1,dp(48));
        return item;
    }

    void slider(String name, int from, int to, int initial, IntConsumer change) {
        slider(name, from, to, initial, change, null);
    }

    SeekBar slider(String name, int from, int to, int initial, IntConsumer change, IntConsumer submit) {
        LinearLayout row = row(48);
        row.addView(text(name,14,Control.INK),dp(83),-1);
        SeekBar slider = new SeekBar(context);
        slider.setProgressTintList(ColorStateList.valueOf(Control.AMBER));
        slider.setThumbTintList(ColorStateList.valueOf(Control.AMBER));
        slider.setMax(to-from);
        slider.setProgress(initial-from);
        slider.setContentDescription(name);
        row.addView(slider,flex());
        TextView value = text(String.valueOf(initial),14,Control.MUTED);
        value.setGravity(Gravity.CENTER);
        row.addView(value,dp(38),-1);
        slider.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            private boolean tracking;
            public void onProgressChanged(SeekBar bar,int pos,boolean user) {
                value.setText(String.valueOf(pos+from));
                if (change != null) change.accept(pos+from);
                if (submit != null && user && !tracking) submit.accept(pos+from);
            }
            public void onStartTrackingTouch(SeekBar bar) { tracking = true; }
            public void onStopTrackingTouch(SeekBar bar) {
                tracking = false;
                if (submit != null) submit.accept(bar.getProgress()+from);
            }
        });
        return slider;
    }

    void tile(LinearLayout row, Bitmap bitmap, String title, boolean selected, Runnable action) {
        LinearLayout box = new LinearLayout(context);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(4),dp(4),dp(4),dp(6));
        box.setOnClickListener(v -> { dismiss(); action.run(); });
        ImageView preview = new ImageView(context);
        preview.setScaleType(ImageView.ScaleType.CENTER_CROP);
        preview.setBackground(Control.rounded(0xff282a33,dp(13)));
        preview.setClipToOutline(true);
        preview.setImageBitmap(bitmap);
        box.addView(preview,new LinearLayout.LayoutParams(-1,0,1));
        TextView label = text(title,13,selected ? Control.AMBER : Control.INK);
        label.setGravity(Gravity.CENTER);
        box.addView(label,-1,dp(30));
        if (selected) box.setBackground(Control.rounded(0xff433426,dp(16)));
        row.addView(box,flex());
    }
}
