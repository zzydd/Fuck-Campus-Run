package cn.zzydd.app.fuck_campus_run;

import android.content.Context;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.hardware.display.DisplayManager;
import android.view.ContextThemeWrapper;
import android.view.Display;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;

final class FloatingControls {
    private final RunService service;
    private final Context windowContext;
    private final WindowManager manager;
    private final LinearLayout panel;
    private final WindowManager.LayoutParams layout;
    private final TextView state, time;
    private final ProgressBar progress;
    private final Button start, pause;
    private boolean mounted;

    FloatingControls(RunService owner) {
        service = owner;
        Display display = owner.getSystemService(DisplayManager.class).getDisplay(Display.DEFAULT_DISPLAY);
        Context overlayContext = owner.createDisplayContext(display).createWindowContext(
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY, null);
        Context s = new ContextThemeWrapper(overlayContext, R.style.AppTheme);
        windowContext = s;
        manager = s.getSystemService(WindowManager.class);
        int width = Math.min(Ui.dp(s, 306), manager.getCurrentWindowMetrics().getBounds().width() - Ui.dp(s, 12));
        layout = new WindowManager.LayoutParams(width, Ui.WRAP, WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE, PixelFormat.TRANSLUCENT);
        layout.gravity = Gravity.TOP | Gravity.LEFT;
        layout.x = Ui.dp(s, 10);
        layout.y = Ui.dp(s, 76);

        panel = Ui.card(s, R.color.hero);
        panel.setElevation(Ui.dp(s, 6));
        Ui.pad(panel, 14, 12);
        LinearLayout bar = Ui.row(s);
        state = Ui.text(s, "", 16, R.color.highlight, true);
        Ui.weighted(bar, state);
        TextView handle = Ui.text(s, "⠿", 22, R.color.hero_muted, true);
        handle.setContentDescription("拖动悬浮窗");
        bar.addView(handle);
        bar.setOnTouchListener(new Drag());
        panel.addView(bar);
        Ui.gap(panel, 6);
        time = Ui.text(s, "", 14, R.color.on_hero, false);
        panel.addView(time);
        Ui.gap(panel, 5);
        progress = new ProgressBar(s, null, android.R.attr.progressBarStyleHorizontal);
        progress.setMax(1000);
        progress.setProgressTintList(s.getColorStateList(R.color.highlight));
        progress.setProgressBackgroundTintList(s.getColorStateList(R.color.track_rest));
        panel.addView(progress, Ui.MATCH, Ui.dp(s, 8));
        Ui.gap(panel, 8);
        LinearLayout buttons = Ui.row(s);
        start = addButton(buttons, "开始", service::play);
        pause = addButton(buttons, "暂停", service::pause);
        addButton(buttons, "停止", () -> service.finishSession(true));
        panel.addView(buttons);
    }

    private Button addButton(LinearLayout row, String title, Runnable click) {
        Button button = Ui.button(windowContext, title, false);
        if (row.getChildCount() != 0) row.addView(new View(windowContext), Ui.dp(windowContext, 5), 1);
        Ui.weighted(row, button);
        button.setOnClickListener(v -> click.run());
        return button;
    }

    void show() { update(); manager.addView(panel, layout); mounted = true; }
    void dismiss() { if (mounted) manager.removeView(panel); mounted = false; }

    FloatingControls recreate() {
        dismiss();
        FloatingControls next = new FloatingControls(service);
        next.layout.x = layout.x;
        next.layout.y = layout.y;
        next.show();
        return next;
    }

    void update() {
        long elapsed = service.elapsed();
        long duration = service.plan.durationMs;
        int step = (int)(1000 * elapsed / duration);
        state.setText(service.phase.title);
        time.setText((step / 10) + "%   ·   剩余 " + Track.clock((duration - elapsed + 999) / 1000));
        progress.setProgress(step);
        start.setText(service.phase == RunService.Phase.PAUSED ? "继续" : "开始");
        enabled(start, service.phase == RunService.Phase.READY || service.phase == RunService.Phase.PAUSED);
        enabled(pause, service.phase == RunService.Phase.RUNNING);
    }

    private static void enabled(Button b, boolean enabled) {
        b.setEnabled(enabled); b.setAlpha(enabled ? 1f : 0.45f);
    }

    private final class Drag implements View.OnTouchListener {
        int originX, originY;
        float rawX, rawY;
        @Override public boolean onTouch(View v, MotionEvent e) {
            switch (e.getActionMasked()) {
                case MotionEvent.ACTION_DOWN -> {
                    originX = layout.x; originY = layout.y; rawX = e.getRawX(); rawY = e.getRawY();
                    return true;
                }
                case MotionEvent.ACTION_MOVE -> {
                    Rect bounds = manager.getCurrentWindowMetrics().getBounds();
                    layout.x = Math.max(0, Math.min(bounds.width() - panel.getWidth(),
                            originX + Math.round(e.getRawX() - rawX)));
                    layout.y = Math.max(0, Math.min(bounds.height() - panel.getHeight(),
                            originY + Math.round(e.getRawY() - rawY)));
                    manager.updateViewLayout(panel, layout);
                    return true;
                }
                case MotionEvent.ACTION_UP -> { v.performClick(); return true; }
                default -> { return false; }
            }
        }
    }
}
