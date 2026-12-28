package org.braviavolume;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RadialGradient;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.SweepGradient;
import android.graphics.Typeface;
import android.view.View;

/** Resolution-independent marks and meter. All interactive labels are native TextViews. */
final class Art extends View {
    static final int BACKDROP = 0, LOGO = 1, BT = 2, OPTICAL = 3, BOOT = 4, TUNE = 5,
            INFO = 6, SWITCH = 7, NEXT = 8, CHECK = 9, BACK = 10, DIAL = 11, SLIDER = 12;
    static final int MINT = 0xff74F4D1, TEXT = 0xffF0F6FF, MUTED = 0xffA7B9CB, INK = 0xff0A2331;
    private final Paint pen = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final int item;
    private int color = MINT;
    private int value = -1;
    private boolean focused;
    private String caption = "";
    private Shader gradient, glow;
    private final RectF arc = new RectF();
    private final Path path = new Path();
    private static final Typeface FACE = Typeface.create("sans-serif-light", Typeface.NORMAL);

    public Art(Context context) {
        this(context, LOGO);
    }

    Art(Context context, int item) {
        super(context);
        this.item = item;
        setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
    }

    void display(int color, int value, boolean focused) {
        if (this.color == color && this.value == value && this.focused == focused) return;
        this.color = color;
        this.value = value;
        this.focused = focused;
        invalidate();
    }

    void label(String next) {
        if (!caption.equals(next)) {
            caption = next;
            invalidate();
        }
    }

    @Override protected void onSizeChanged(int w, int h, int oldW, int oldH) {
        if (item == BACKDROP) {
            gradient = new LinearGradient(0, 0, w, h, 0xff101F32, 0xff080F1D, Shader.TileMode.CLAMP);
            glow = new RadialGradient(w * .225f, h * .48f, w * .41f,
                    0x302B839B, Color.TRANSPARENT, Shader.TileMode.CLAMP);
        } else if (item == DIAL) {
            gradient = new SweepGradient(150, 150, new int[]{0xff8196FF, 0xff55CBE7, MINT, MINT},
                    new float[]{0, .37f, .75f, 1f});
            glow = new RadialGradient(150, 150, 147,
                    new int[]{0x001B4A6F, 0x112B839B, 0x002B839B},
                    new float[]{0, .78f, 1}, Shader.TileMode.CLAMP);
        }
    }

    @Override protected void onDraw(Canvas c) {
        int w = getWidth(), h = getHeight();
        pen.setStyle(Paint.Style.FILL);
        pen.setShader(null);
        pen.setColor(color);
        pen.setStrokeCap(Paint.Cap.ROUND);
        pen.setStrokeJoin(Paint.Join.ROUND);
        if (item == BACKDROP) {
            pen.setShader(gradient);
            c.drawRect(0, 0, w, h, pen);
            pen.setShader(glow);
            c.drawRect(0, 0, w, h, pen);
        } else if (item == DIAL) {
            c.scale(w / 300f, h / 300f);
            meter(c);
        } else if (item == SWITCH) {
            c.scale(w / 44f, h / 26f);
            boolean on = value == 1;
            pen.setColor(on ? (focused ? 0xff114A4D : MINT) : (focused ? 0xff91B3B2 : 0xff53677C));
            c.drawRoundRect(0, 0, 44, 26, 13, 13, pen);
            pen.setColor(on && !focused ? INK : Color.WHITE);
            c.drawCircle(on ? 31 : 13, 13, 9, pen);
        } else if (item == SLIDER) {
            pen.setColor(focused ? 0xffB1CECD : 0xff3B5368);
            c.drawRoundRect(0, h * .39f, w, h * .61f, h / 8f, h / 8f, pen);
            float x = h * .4f + (w - h * .8f) * value / 100;
            pen.setColor(color);
            c.drawRoundRect(0, h * .39f, x, h * .61f, h / 8f, h / 8f, pen);
            c.drawCircle(x, h * .5f, h * .38f, pen);
        } else {
            c.scale(w / 28f, h / 28f);
            symbol(c);
        }
    }

    private void meter(Canvas c) {
        pen.setShader(glow);
        c.drawCircle(150, 150, 149, pen);
        pen.setShader(null);
        c.save();
        c.rotate(135, 150, 150);
        for (int i = 0; i <= 100; i++) {
            boolean major = i % 10 == 0;
            pen.setColor(i <= value ? (major ? 0xffA9EAE8 : 0xff5797A7) : 0xff385168);
            pen.setStrokeWidth(major ? 1.65f : 1);
            c.drawLine(284, 150, major ? 293 : 289, 150, pen);
            c.rotate(2.7f, 150, 150);
        }
        c.restore();
        pen.setStyle(Paint.Style.STROKE);
        pen.setStrokeWidth(8);
        arc.set(30, 30, 270, 270);
        pen.setColor(0xff2B4057);
        c.drawArc(arc, 135, 270, false, pen);
        if (value >= 0) {
            c.save();
            c.rotate(135, 150, 150);
            pen.setShader(gradient);
            c.drawArc(arc, 0, 2.7f * value, false, pen);
            pen.setShader(null);
            c.rotate(2.7f * value, 150, 150);
            pen.setStyle(Paint.Style.FILL);
            pen.setColor(0xffFBFFFF);
            c.drawCircle(270, 150, 5, pen);
            c.restore();
        }
        pen.setStyle(Paint.Style.FILL);
        pen.setTextAlign(Paint.Align.CENTER);
        pen.setTypeface(FACE);
        pen.setColor(TEXT);
        pen.setTextSize(value == 100 ? 88 : 102);
        c.drawText(value < 0 ? "—" : Integer.toString(value), 150, 175, pen);
        pen.setTypeface(Typeface.DEFAULT);
        pen.setTextSize(15);
        pen.setColor(MUTED);
        c.drawText(caption, 150, 205, pen);
        pen.setTextSize(13);
        c.drawText("0", 70, 265, pen);
        c.drawText("100", 230, 265, pen);
    }

    private void line(Canvas c, float... pairs) {
        path.reset();
        path.moveTo(pairs[0], pairs[1]);
        for (int i = 2; i < pairs.length; i += 2) path.lineTo(pairs[i], pairs[i + 1]);
        c.drawPath(path, pen);
    }

    private void symbol(Canvas c) {
        pen.setStyle(Paint.Style.STROKE);
        pen.setStrokeWidth(2);
        switch (item) {
            case LOGO:
                pen.setStrokeWidth(3.1f);
                int[] heights = {2, 7, 12, 6, 2};
                for (int i = 0; i < heights.length; i++)
                    c.drawLine(2 + 6 * i, 14 - heights[i], 2 + 6 * i, 14 + heights[i], pen);
                break;
            case BT:
                line(c, 6, 7, 21, 19, 14, 25, 14, 3, 21, 9, 6, 21);
                break;
            case OPTICAL:
                line(c, 8, 4, 20, 4, 20, 10, 23, 13, 23, 20, 5, 20, 5, 13, 8, 10, 8, 4);
                c.drawCircle(14, 12, 3, pen);
                line(c, 10, 24, 18, 24);
                break;
            case BOOT:
                arc.set(4, 4, 24, 24);
                c.drawArc(arc, -56, 292, false, pen);
                line(c, 14, 2, 14, 13);
                break;
            case TUNE:
                line(c, 3, 9, 7, 9);
                c.drawCircle(10, 9, 3, pen);
                line(c, 13, 9, 25, 9);
                line(c, 3, 19, 15, 19);
                c.drawCircle(18, 19, 3, pen);
                line(c, 21, 19, 25, 19);
                break;
            case INFO:
                c.drawCircle(14, 14, 10, pen);
                line(c, 14, 13, 14, 19);
                c.drawPoint(14, 9, pen);
                break;
            case NEXT:
                line(c, 11, 6, 19, 14, 11, 22);
                break;
            case CHECK:
                line(c, 4, 14, 11, 21, 24, 7);
                break;
            case BACK:
                line(c, 22, 14, 5, 14);
                line(c, 13, 6, 5, 14, 13, 22);
                break;
            default:
                break;
        }
    }
}
