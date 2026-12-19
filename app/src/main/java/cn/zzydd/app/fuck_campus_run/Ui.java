package cn.zzydd.app.fuck_campus_run;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;

final class Ui {
    static final int MATCH = -1, WRAP = -2;

    static int dp(Context c, float n) { return Math.round(n * c.getResources().getDisplayMetrics().density); }
    static LinearLayout column(Context c) {
        LinearLayout v = new LinearLayout(c);
        v.setOrientation(LinearLayout.VERTICAL);
        return v;
    }
    static LinearLayout row(Context c) {
        LinearLayout v = new LinearLayout(c);
        v.setGravity(Gravity.CENTER_VERTICAL);
        return v;
    }
    static void pad(View v, int x, int y) {
        int dx = dp(v.getContext(), x), dy = dp(v.getContext(), y);
        v.setPadding(dx, dy, dx, dy);
    }
    static GradientDrawable bg(Context c, int color, int radius) {
        GradientDrawable drawable = new GradientDrawable();
        drawable.setColor(c.getColor(color));
        drawable.setCornerRadius(dp(c, radius));
        return drawable;
    }
    static void clickable(View v, int color, int radius) {
        v.setBackground(new RippleDrawable(v.getContext().getColorStateList(R.color.ripple),
                bg(v.getContext(), color, radius), null));
        v.setFocusable(true);
    }
    static LinearLayout card(Context c, int color) {
        LinearLayout v = column(c);
        v.setBackground(bg(c, color, 20));
        pad(v, 18, 17);
        return v;
    }
    static TextView text(Context c, String value, int size, int color, boolean bold) {
        TextView v = new TextView(c);
        v.setText(value);
        v.setTextSize(size);
        v.setTextColor(c.getColor(color));
        v.setIncludeFontPadding(false);
        if (bold) v.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        return v;
    }
    static Button button(Context c, String label, boolean primary) {
        Button b = new Button(c);
        b.setText(label);
        b.setTextSize(16);
        b.setAllCaps(false);
        b.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        b.setTextColor(c.getColor(primary ? R.color.on_accent : R.color.ink));
        b.setStateListAnimator(null);
        b.setMinWidth(0);
        b.setMinimumWidth(0);
        pad(b, 10, 4);
        clickable(b, primary ? R.color.accent : R.color.pale, 15);
        b.setMinHeight(dp(c, 48));
        return b;
    }
    static void gap(LinearLayout group, int size) {
        group.addView(new View(group.getContext()), 1, dp(group.getContext(), size));
    }
    static void rule(LinearLayout group) {
        View line = new View(group.getContext());
        line.setBackgroundColor(group.getContext().getColor(R.color.line));
        group.addView(line, MATCH, 1);
    }
    static void weighted(LinearLayout row, View child) {
        row.addView(child, new LinearLayout.LayoutParams(0, WRAP, 1));
    }

    static final class NavIcon extends View {
        final int tab, color;
        final Paint pen = new Paint(Paint.ANTI_ALIAS_FLAG);
        NavIcon(Context c, int tab, int color) { super(c); this.tab = tab; this.color = c.getColor(color); }
        @Override protected void onDraw(Canvas canvas) {
            canvas.save();
            canvas.scale(getWidth()/24f, getHeight()/24f);
            pen.setColor(color);
            pen.setStyle(Paint.Style.STROKE);
            pen.setStrokeWidth(1.8f);
            pen.setStrokeCap(Paint.Cap.ROUND);
            pen.setStrokeJoin(Paint.Join.ROUND);
            if (tab == 0) {
                Path p = new Path();
                p.moveTo(6,4); p.lineTo(20,12); p.lineTo(6,20); p.close();
                canvas.drawPath(p, pen);
            } else if (tab == 1) {
                canvas.drawRoundRect(4,3,20,21,3,3,pen);
                canvas.drawLine(8,8,16,8,pen);
                canvas.drawLine(8,12,16,12,pen);
                canvas.drawLine(8,16,13,16,pen);
            } else {
                canvas.drawLine(3,7,9,7,pen); canvas.drawCircle(12,7,3,pen);
                canvas.drawLine(15,7,21,7,pen);
                canvas.drawLine(3,17,5,17,pen); canvas.drawCircle(8,17,3,pen);
                canvas.drawLine(11,17,21,17,pen);
            }
            canvas.restore();
        }
    }
}
