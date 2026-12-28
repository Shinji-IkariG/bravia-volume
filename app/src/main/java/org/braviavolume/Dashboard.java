package org.braviavolume;

import android.app.Activity;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.TextView;

import static org.braviavolume.Art.*;

/** TV safe area, sized in design units against a 16:9 canvas. */
final class Dashboard {
    private final Activity activity;
    private final FrameLayout root, page;
    private final float scale;
    private final Art dial;
    private final TextView route, memory, hint, status;
    private static final int SURFACE = 0xff192C40;

    Dashboard(Activity activity) {
        this.activity = activity;
        android.util.DisplayMetrics dm = activity.getResources().getDisplayMetrics();
        scale = Math.min(dm.widthPixels / 960f, dm.heightPixels / 540f);
        root = new FrameLayout(activity);
        root.setBackgroundColor(0xff080F1D);
        activity.setContentView(root);
        FrameLayout canvas = new FrameLayout(activity);
        root.addView(canvas, new FrameLayout.LayoutParams(px(960), px(540), Gravity.CENTER));
        add(canvas, new Art(activity, BACKDROP), 0, 0, 960, 540);
        add(canvas, new Art(activity, LOGO), 48, 31, 27, 27);
        text(canvas, 87, 28, 350, 33, 21, TEXT, true).setText(R.string.brand);
        status = text(canvas, 465, 31, 446, 27, 14, MUTED, false);
        status.setGravity(Gravity.END | Gravity.CENTER_VERTICAL);
        route = text(canvas, 42, 94, 366, 31, 19, MINT, true);
        route.setGravity(Gravity.CENTER);
        dial = add(canvas, new Art(activity, DIAL), 79, 130, 292, 292);
        memory = text(canvas, 34, 419, 382, 30, 16, MUTED, false);
        memory.setGravity(Gravity.CENTER);
        page = add(canvas, new FrameLayout(activity), 439, 82, 477, 386);
        View line = add(canvas, new View(activity), 48, 473, 864, 1);
        line.setBackgroundColor(0x333D607E);
        hint = text(canvas, 48, 482, 710, 31, 14, MUTED, false);
        TextView version = text(canvas, 760, 482, 152, 31, 14, MUTED, false);
        version.setGravity(Gravity.END | Gravity.CENTER_VERTICAL);
        version.setText(activity.getString(R.string.version, BuildConfig.VERSION_NAME));
    }

    private int px(int value) { return Math.round(value * scale); }

    private <V extends View> V add(FrameLayout parent, V view, int x, int y, int w, int h) {
        FrameLayout.LayoutParams params = new FrameLayout.LayoutParams(px(w), px(h));
        params.leftMargin = px(x);
        params.topMargin = px(y);
        parent.addView(view, params);
        return view;
    }

    private TextView text(FrameLayout parent, int x, int y, int w, int h, int size, int color, boolean medium) {
        TextView t = add(parent, new TextView(activity), x, y, w, h);
        t.setTextSize(TypedValue.COMPLEX_UNIT_PX, size * scale);
        t.setTextColor(color);
        t.setIncludeFontPadding(false);
        t.setGravity(Gravity.CENTER_VERTICAL);
        t.setMaxLines(1);
        t.setEllipsize(TextUtils.TruncateAt.END);
        if (medium) t.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        return t;
    }

    void meter(int value, String output, int caption, String saved, int state) {
        route.setText(output);
        memory.setText(saved);
        dial.label(activity.getString(caption));
        dial.display(MINT, value, false);
        route.setContentDescription(output + " " + activity.getString(caption) + " "
                + (value < 0 ? "" : Integer.toString(value)));
        status.setText(state);
        status.setTextColor(state == R.string.enabled ? MINT : MUTED);
    }

    void focusNext() {
        View focused = page.findFocus();
        View next = focused == null ? null : focused.focusSearch(View.FOCUS_DOWN);
        if (next != null) next.requestFocus();
    }

    void begin(int prompt) {
        page.removeAllViews();
        hint.setText(prompt);
    }

    void heading(int title) {
        text(page, 4, 1, 468, 41, 26, TEXT, true).setText(title);
    }

    TextView paragraph(int y, int height, String content, int size, int color) {
        TextView t = text(page, 5, y, 462, height, size, color, false);
        t.setMaxLines(Math.max(1, Math.round(height / (size * 1.18f))));
        t.setLineSpacing(0, 1.12f);
        t.setText(content);
        return t;
    }

    TextView info(int y, int title) {
        text(page, 5, y, 185, 36, 16, MUTED, false).setText(title);
        TextView value = text(page, 177, y, 290, 36, 16, TEXT, true);
        value.setGravity(Gravity.END | Gravity.CENTER_VERTICAL);
        return value;
    }

    Row row(int y, int icon, int title, int type, Runnable action) {
        return new Row(y, icon, title, type, action);
    }

    final class Row {
        final FrameLayout box;
        private final Art icon, accessory;
        private final TextView title, note;
        private final GradientDrawable background = new GradientDrawable();
        private final int type;
        private int value = -1;

        Row(int y, int mark, int label, int type, Runnable select) {
            this.type = type;
            box = add(page, new FrameLayout(activity), 4, y + 3, 468, 65);
            background.setCornerRadius(px(14));
            box.setBackground(background);
            box.setFocusable(true);
            box.setClickable(true);
            box.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_YES);
            box.setDefaultFocusHighlightEnabled(false);
            icon = add(box, new Art(activity, mark), 17, 19, 26, 26);
            int width = type == SWITCH ? 337 : 361;
            title = text(box, 57, 7, width, 26, 18, TEXT, true);
            title.setText(label);
            note = text(box, 57, 33, width, 23, 13, MUTED, false);
            if (type == SLIDER) {
                accessory = add(box, new Art(activity, SLIDER), 58, 33, 322, 20);
                note.setVisibility(View.GONE);
                box.setOnKeyListener((v, code, event) -> {
                    boolean left = code == android.view.KeyEvent.KEYCODE_DPAD_LEFT;
                    if (!left && code != android.view.KeyEvent.KEYCODE_DPAD_RIGHT) return false;
                    if (event.getAction() == android.view.KeyEvent.ACTION_DOWN) {
                        int step = event.getRepeatCount() >= 14 ? 5 : 1;
                        level(value + (left ? -step : step));
                    }
                    return true;
                });
            } else if (type == SWITCH) {
                accessory = add(box, new Art(activity, SWITCH), 407, 20, 43, 25);
            } else {
                accessory = add(box, new Art(activity, type), 420, 21, 23, 23);
            }
            box.setOnClickListener(v -> select.run());
            box.setOnFocusChangeListener((v, focus) -> paint());
            paint();
        }

        private void paint() {
            boolean focus = box.hasFocus();
            int color = focus ? INK : MINT;
            background.setColor(focus ? MINT : SURFACE);
            title.setTextColor(focus ? INK : TEXT);
            note.setTextColor(focus ? 0xff22534E : MUTED);
            icon.display(color, value, focus);
            accessory.display(color, value, focus);
        }

        void focus() { box.requestFocus(); }
        int level() { return value; }

        void level(int level) {
            value = Math.min(100, Math.max(0, level));
            title.setText(activity.getString(R.string.level, value));
            box.setContentDescription(title.getText());
            paint();
        }

        void details(int message) { details(activity.getString(message)); }

        void details(String message) {
            if (!TextUtils.equals(note.getText(), message)) note.setText(message);
            String toggle = type == SWITCH ? activity.getString(value == 1 ? R.string.on : R.string.off) : "";
            box.setContentDescription(title.getText() + " " + toggle + " " + message);
        }

        void toggle(boolean on, int message) {
            toggle(on, activity.getString(message));
        }

        void toggle(boolean on, String message) {
            int next = on ? 1 : 0;
            if (next != value) {
                value = next;
                paint();
            }
            details(message);
        }
    }
}
