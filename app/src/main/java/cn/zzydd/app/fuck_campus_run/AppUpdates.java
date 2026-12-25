package cn.zzydd.app.fuck_campus_run;

import android.app.AlertDialog;
import android.content.Intent;
import android.net.Uri;
import android.view.View;
import android.view.WindowManager;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.TextView;
import java.util.Locale;
import java.util.concurrent.Executor;
import java.util.concurrent.Executors;

final class AppUpdates {
    private static final String SKIPPED = "skipped_update_code";
    private static final String REQUIRED_THROUGH = "required_update_through";
    private enum Phase { IDLE, CHECKING, OFFER, DOWNLOAD, READY, PERMISSION, INSTALLING, RETRY }

    private final RunApp app;
    private final Executor worker = Executors.newSingleThreadExecutor(task -> new Thread(task, "app-updater"));
    private MainActivity owner;
    private Phase phase = Phase.IDLE;
    private boolean started, manual;
    private UpdateClient.Release offer;
    private UpdateClient transfer;
    private Uri verified;
    private long bytes, speed;
    private AlertDialog dialog;
    private ProgressBar progress;
    private TextView details;

    AppUpdates(RunApp app) { this.app = app; }

    boolean required() {
        return app.preferences.getLong(REQUIRED_THROUGH, 0) >= BuildConfig.VERSION_CODE;
    }

    void resume(MainActivity activity, boolean launch) {
        owner = activity;
        if (phase == Phase.INSTALLING) {
            exit(activity);
            return;
        }
        if (phase == Phase.PERMISSION) {
            if (Access.INSTALL.granted(app)) phase = Phase.READY;
            else if (required()) {
                exit(activity);
                return;
            } else reset();
        }
        if ((!started || launch) && phase == Phase.IDLE) check(false);
        started = true;
        present(activity);
    }

    void pause(MainActivity activity) {
        if (owner != activity) return;
        owner = null;
        hide();
    }

    void checkManually() {
        if (phase == Phase.CHECKING) manual = true;
        else if (phase == Phase.IDLE) check(true);
        else if (owner != null && app.session != null) owner.toast("当前任务结束后可更新");
        refreshCheckLabel();
    }

    String checkLabel() {
        return phase == Phase.CHECKING && manual ? "检查中…" : "检查";
    }

    private void refreshCheckLabel() {
        if (owner == null || owner.body == null) return;
        TextView action = owner.body.findViewWithTag(this);
        if (action != null) action.setText(checkLabel() + "  ›");
    }

    private void check(boolean requested) {
        phase = Phase.CHECKING;
        manual = requested;
        UpdateClient current = new UpdateClient();
        transfer = current;
        worker.execute(() -> {
            UpdateClient.Release found = current.latest();
            long cached = app.preferences.getLong(REQUIRED_THROUGH, 0);
            long cutoff = UpdateClient.forceThrough(found, cached);
            long skipped = app.preferences.getLong(SKIPPED, 0);
            app.getMainExecutor().execute(() -> {
                if (transfer != current) return;
                transfer = null;
                if (cutoff != cached) app.preferences.edit().putLong(REQUIRED_THROUGH, cutoff).apply();
                hide();
                phase = Phase.IDLE;
                if (manual) refreshCheckLabel();
                if (required()) {
                    if (app.session != null && app.session.phase != RunService.Phase.RECORDING)
                        app.session.finishSession(false);
                    if (found == null || found.code() <= cutoff) {
                        retryOrReset();
                        return;
                    }
                }
                if (found == null) return;
                if (found.code() <= BuildConfig.VERSION_CODE) {
                    if (manual && owner != null) owner.toast("已是最新版本");
                    return;
                }
                if (!required() && !manual && found.code() == skipped) return;
                offer = found;
                phase = Phase.OFFER;
                if (!required() && manual && owner != null && app.session != null) owner.toast("当前任务结束后可更新");
                if (owner != null) present(owner);
            });
        });
    }

    void present(MainActivity activity) {
        if (owner != activity || dialog != null || !activity.canShowUpdate(required())) return;
        switch (phase) {
            case CHECKING -> { if (required()) showRequiredStatus(activity, true); }
            case RETRY -> showRequiredStatus(activity, false);
            case OFFER -> showOffer(activity);
            case DOWNLOAD -> showProgress(activity);
            case READY -> install(activity);
            default -> { }
        }
    }

    private void show(MainActivity activity, String title, View content) {
        dialog = new AlertDialog.Builder(activity).setTitle(title).setView(content)
                .setCancelable(!required()).setOnCancelListener(ignored -> dismissOrExit(activity)).create();
        dialog.getWindow().addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND);
        dialog.getWindow().setDimAmount(0.55f);
        dialog.setCanceledOnTouchOutside(false);
        dialog.show();
    }

    private void exit(MainActivity activity) {
        owner = null;
        reset();
        if (app.session != null) app.session.finishSession(false);
        activity.finishAndRemoveTask();
    }

    private void dismissOrExit(MainActivity activity) {
        if (required()) exit(activity);
        else reset();
    }

    private void retryOrReset() {
        reset();
        if (!required()) return;
        phase = Phase.RETRY;
        if (owner != null) present(owner);
    }

    private void showRequiredStatus(MainActivity activity, boolean checking) {
        LinearLayout body = Ui.column(activity);
        Ui.pad(body, 24, 20);
        body.addView(Ui.text(activity, checking ? "正在检查必要更新…" : "更新未完成，请检查网络后重试。",
                16, R.color.ink, false));
        if (checking) {
            Ui.gap(body, 22);
            View quit = Ui.button(activity, "退出应用", false);
            quit.setOnClickListener(view -> exit(activity));
            body.addView(quit, Ui.MATCH, Ui.WRAP);
        } else addActions(activity, body, "重试", () -> {
            hide();
            check(true);
            present(activity);
        });
        show(activity, "需要更新才能继续使用", body);
    }

    private void showOffer(MainActivity activity) {
        LinearLayout body = Ui.column(activity);
        Ui.pad(body, 24, 20);
        String version = "v" + BuildConfig.VERSION_NAME + "  →  v" + offer.version();
        body.addView(Ui.text(activity, version, 18, R.color.accent, true));
        Ui.gap(body, 6);
        body.addView(Ui.text(activity, "安装包大小  " + size(offer.size()), 14, R.color.muted, false));
        if (required()) {
            Ui.gap(body, 12);
            body.addView(Ui.text(activity, "当前版本已停止支持，请更新后继续使用。", 15, R.color.ink, false));
            if (app.session != null)
                body.addView(Ui.text(activity, "更新或退出将结束录入，并保存符合条件的轨迹。", 14, R.color.muted, false));
        }
        if (!offer.notes().isEmpty()) {
            Ui.gap(body, 18);
            body.addView(Ui.text(activity, "更新内容", 15, R.color.ink, true));
            Ui.gap(body, 7);
            ScrollView scroll = new ScrollView(activity) {
                @Override protected void onMeasure(int widthSpec, int heightSpec) {
                    int limit = activity.getWindowManager().getCurrentWindowMetrics().getBounds().height() / 3;
                    if (MeasureSpec.getMode(heightSpec) != MeasureSpec.UNSPECIFIED)
                        limit = Math.min(limit, MeasureSpec.getSize(heightSpec));
                    super.onMeasure(widthSpec, MeasureSpec.makeMeasureSpec(limit, MeasureSpec.AT_MOST));
                }
            };
            TextView notes = Ui.text(activity, offer.notes(), 15, R.color.ink, false);
            notes.setLineSpacing(activity.dp(4), 1);
            scroll.addView(notes);
            body.addView(scroll);
        }
        addActions(activity, body, "更新", () -> download(activity));
        show(activity, required() ? "需要更新才能继续使用" : "发现新版本", body);
    }

    private void addActions(MainActivity activity, LinearLayout body, String primary, Runnable action) {
        Ui.gap(body, 22);
        LinearLayout actions = Ui.row(activity);
        View decline = Ui.button(activity, required() ? "退出应用" : "跳过", false);
        decline.setOnClickListener(view -> {
            if (!required()) app.preferences.edit().putLong(SKIPPED, offer.code()).apply();
            dismissOrExit(activity);
        });
        Ui.weighted(actions, decline);
        View update = Ui.button(activity, primary, true);
        update.setOnClickListener(view -> action.run());
        actions.addView(new View(activity), activity.dp(12), 1);
        Ui.weighted(actions, update);
        body.addView(actions);
    }

    private void download(MainActivity activity) {
        if (app.session != null) app.session.finishSession(false);
        phase = Phase.DOWNLOAD;
        bytes = speed = 0;
        hide();
        showProgress(activity);
        UpdateClient current = new UpdateClient();
        transfer = current;
        UpdateClient.Release release = offer;
        worker.execute(() -> {
            Uri file = current.download(app, release, (count, rate) -> app.getMainExecutor().execute(() -> {
                if (transfer != current) return;
                bytes = count;
                speed = rate;
                updateProgress();
            }));
            app.getMainExecutor().execute(() -> {
                if (transfer != current) return;
                transfer = null;
                if (file == null) {
                    retryOrReset();
                    return;
                }
                verified = file;
                phase = Phase.READY;
                hide();
                if (owner != null) present(owner);
            });
        });
    }

    private void showProgress(MainActivity activity) {
        LinearLayout body = Ui.column(activity);
        Ui.pad(body, 24, 20);
        progress = new ProgressBar(activity, null, android.R.attr.progressBarStyleHorizontal);
        progress.setProgressTintList(activity.getColorStateList(R.color.accent));
        body.addView(progress, Ui.MATCH, activity.dp(9));
        Ui.gap(body, 12);
        details = Ui.text(activity, "", 14, R.color.muted, false);
        body.addView(details);
        Ui.gap(body, 18);
        View cancel = Ui.button(activity, required() ? "退出应用" : "取消下载", false);
        cancel.setOnClickListener(view -> dismissOrExit(activity));
        body.addView(cancel, Ui.MATCH, Ui.WRAP);
        updateProgress();
        show(activity, "正在下载 v" + offer.version(), body);
    }

    private static String size(long value) {
        return String.format(Locale.ROOT, "%.1f MB", value / 1048576.0);
    }

    private void updateProgress() {
        if (progress == null) return;
        int percent = (int) (bytes * 100 / offer.size());
        progress.setProgress(percent);
        details.setText(percent == 100 ? "正在校验安装包…" :
                percent + "%    " + size(bytes) + " / " + size(offer.size()) + "    " + size(speed) + "/s");
    }

    private void install(MainActivity activity) {
        try {
            if (!Access.INSTALL.granted(app)) {
                phase = Phase.PERMISSION;
                activity.startActivity(Access.installSettings(activity));
                activity.toast("请允许此来源安装应用，返回后继续更新");
                return;
            }
            Intent installer = new Intent(Intent.ACTION_VIEW)
                    .setDataAndType(verified, "application/vnd.android.package-archive")
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            if (required()) phase = Phase.INSTALLING;
            else reset();
            activity.startActivity(installer);
        } catch (android.content.ActivityNotFoundException | SecurityException failure) {
            retryOrReset();
            activity.toast(required() ? "无法打开系统安装器，请检查安装权限" : "无法打开系统安装器，请从程序发布页面下载");
        }
    }

    private void hide() {
        if (dialog != null) dialog.dismiss();
        dialog = null;
        progress = null;
        details = null;
    }

    private void reset() {
        if (transfer != null) transfer.cancel();
        transfer = null;
        phase = Phase.IDLE;
        verified = null;
        offer = null;
        hide();
    }
}
