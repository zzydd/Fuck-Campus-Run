package cn.zzydd.app.fuck_campus_run;

import android.os.SystemClock;
import android.view.Gravity;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;
import java.util.List;

final class SimulationPage {
    private final MainActivity a;
    final RunApp.Preview preview;
    private TextView recalculate;
    private TrackView plot;
    private LinearLayout controls;
    private ProgressBar progress;
    private TextView remaining, percent, steps, cadence, yaw;

    SimulationPage(MainActivity activity, RunApp.Preview preview) {
        a = activity;
        this.preview = preview;
    }

    void show() {
        LinearLayout bar = Ui.row(a);
        Ui.weighted(bar, Ui.text(a, "模拟", 31, R.color.ink, true));
        recalculate = Ui.text(a, "重算", 16, R.color.accent, true);
        Ui.clickable(recalculate, R.color.pale, 13);
        Ui.pad(recalculate, 16, 10);
        recalculate.setGravity(Gravity.CENTER);
        recalculate.setMinHeight(a.dp(44));
        recalculate.setOnClickListener(v -> a.recalculatePreview());
        bar.addView(recalculate);
        a.header.addView(bar);

        ReplayPlan plan = preview == null ? null : preview.plan();
        LinearLayout hero = Ui.card(a, R.color.hero);
        a.body.addView(hero);
        hero.addView(Ui.text(a, "模拟预览", 23, R.color.on_hero, true));
        Ui.gap(hero, 14);
        plot = a.previewMap(plan == null ? List.of() : plan.points);
        hero.addView(plot, Ui.MATCH, a.dp(182));
        Ui.gap(hero, 14);
        LinearLayout metrics = Ui.row(a);
        metric(metrics, "距离 / km", plan == null ? "—" : Track.km(plan.meters));
        metric(metrics, "时长", plan == null ? "—" : Track.clock((plan.durationMs + 999)/1000));
        metric(metrics, "平均配速 /km", plan == null || plan.meters == 0 ? "—" :
                Track.clock(Math.round(plan.durationMs / plan.meters)));
        hero.addView(metrics);
        if (plan != null) {
            Ui.gap(hero, 10);
            String stride = plan.steps.count == 0 ? "—" : String.format(java.util.Locale.ROOT,
                    "%.2f 米", plan.steps.movingMeters / plan.steps.count);
            hero.addView(Ui.text(a, "预计 " + plan.steps.count + " 步   ·   平均步幅 " + stride,
                    14, R.color.hero_muted, false));
        }
        Ui.gap(a.body, 14);
        controls = Ui.column(a);
        a.body.addView(controls);
        updateControls();
    }

    // 引擎状态变化只更新按钮和进度，地图继续使用屏幕上这份预览及其视野。
    void updateControls() {
        controls.removeAllViews();
        RunService s = a.app.session;
        boolean active = s != null && s.plan != null;
        boolean editable = a.canRecalculate();
        recalculate.setEnabled(editable && preview != null);
        recalculate.setAlpha(recalculate.isEnabled() ? 1f : .45f);
        if (active) {
            plot.setCursor(s.observed, s.mapBearing);
            controls.addView(statusCard(s));
            Ui.gap(controls, 12);
            a.action(controls, "停止模拟", false, () -> s.finishSession(false));
            return;
        }
        plot.setCursor(null, 0);
        LinearLayout picker = Ui.row(a);
        Ui.clickable(picker, R.color.surface, 16); Ui.pad(picker, 16, 15);
        Ui.weighted(picker, Ui.text(a, "模板选择", 16, R.color.ink, true));
        String name = preview == null ? "随机选择" : preview.templateLabel();
        TextView value = Ui.text(a, name + "  ›", 14, R.color.accent, false);
        value.setMaxWidth(a.dp(170)); value.setMaxLines(2); value.setGravity(Gravity.END);
        picker.addView(value);
        picker.setOnClickListener(v -> a.chooseTemplate());
        picker.setEnabled(editable);
        controls.addView(picker);
        Ui.gap(controls, 12);
        if (s != null) {
            a.action(controls, "查看正在录入的轨迹", false, () -> a.openTab(1));
        } else {
            a.action(controls, "启动模拟", true, () -> a.beginReplay(preview)).setEnabled(editable);
        }
    }

    private LinearLayout statusCard(RunService s) {
        LinearLayout card = Ui.card(a, R.color.surface);
        LinearLayout header = Ui.row(a);
        TextView state = Ui.text(a, s.phase.title, 16, R.color.accent, true);
        state.setBackground(Ui.bg(a, R.color.menu_surface, 10));
        Ui.pad(state, 10, 5);
        header.addView(state);
        TextView label = Ui.text(a, "剩余", 14, R.color.muted, false);
        label.setGravity(Gravity.END);
        Ui.weighted(header, label);
        remaining = Ui.text(a, "", 22, R.color.ink, true);
        remaining.setPaddingRelative(a.dp(8), 0, 0, 0);
        remaining.setFontFeatureSettings("tnum");
        header.addView(remaining);
        card.addView(header);

        Ui.gap(card, 9);
        LinearLayout bar = Ui.row(a);
        progress = new ProgressBar(a, null, android.R.attr.progressBarStyleHorizontal);
        progress.setMax(1000);
        progress.setProgressTintList(a.getColorStateList(R.color.accent));
        progress.setProgressBackgroundTintList(a.getColorStateList(R.color.line));
        bar.addView(progress, new LinearLayout.LayoutParams(0, a.dp(8), 1));
        percent = Ui.text(a, "", 14, R.color.accent, true);
        percent.setMinWidth(a.dp(46));
        percent.setGravity(Gravity.END);
        bar.addView(percent);
        card.addView(bar);

        String warning = s.systemWarning();
        String hint = s.startHint();
        if (warning != null) {
            Ui.gap(card, 10);
            TextView notice = Ui.text(a, warning, 14, R.color.range_error_text, false);
            notice.setBackground(Ui.bg(a, R.color.range_error_surface, 10));
            Ui.pad(notice, 12, 9);
            card.addView(notice, Ui.MATCH, Ui.WRAP);
        } else if (hint != null) {
            Ui.gap(card, 10);
            card.addView(Ui.text(a, hint, 14, R.color.muted, false), Ui.MATCH, Ui.WRAP);
        }

        if (s.motionPreview() != null) {
            Ui.gap(card, 12);
            LinearLayout motion = Ui.row(a);
            steps = metric(motion, "预览步数", "", 20);
            cadence = metric(motion, "步频（步/分）", "", 20);
            yaw = metric(motion, "设备朝向", "", 20);
            card.addView(motion);
        }
        return card;
    }

    void updateLive() {
        RunService s = a.app.session;
        if (s == null || s.plan == null) return;
        long elapsed = s.elapsed(), duration = s.plan.durationMs;
        int value = (int) (1000 * elapsed / duration);
        remaining.setText(Track.clock((duration - elapsed + 999) / 1000));
        progress.setProgress(value);
        percent.setText(value / 10 + "%");
        RunMotion.State motion = s.motionPreview();
        if (motion == null) return;
        steps.setText(Integer.toString(motion.window().countAt(SystemClock.elapsedRealtimeNanos())));
        cadence.setText(Long.toString(Math.round(motion.cadence())));
        yaw.setText(Math.round(motion.yaw()) % 360 + "°");
    }

    private void metric(LinearLayout row, String name, String value) {
        metric(row, name, value, 26);
    }

    private TextView metric(LinearLayout row, String name, String value, int size) {
        LinearLayout column = Ui.column(a);
        TextView number = Ui.text(a, value, size, R.color.on_hero, true);
        column.addView(number);
        Ui.gap(column, 2);
        column.addView(Ui.text(a, name, 12, R.color.hero_muted, false));
        Ui.weighted(row, column);
        return number;
    }
}
