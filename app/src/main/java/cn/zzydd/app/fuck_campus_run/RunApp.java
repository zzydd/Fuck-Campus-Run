package cn.zzydd.app.fuck_campus_run;

import android.app.Application;
import android.app.AppOpsManager;
import android.app.UiModeManager;
import android.content.SharedPreferences;
import android.database.sqlite.SQLiteException;
import android.media.AudioAttributes;
import android.media.AudioManager;
import android.media.MediaPlayer;
import android.net.Uri;
import android.widget.Toast;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Executor;
import java.util.concurrent.Executors;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

public final class RunApp extends Application {
    public static final class UpdateProvider extends androidx.core.content.FileProvider {}

    static final String SELECTED_TEMPLATE = "selected_template_v2";
    static final String PUBLISH_HZ = "publish_hz";
    private static final String PRIVACY_ACCEPTED = "privacy_accepted";
    private static final String FIRST_GUIDE_DONE = "first_permission_guide_done";
    private static final String PERMISSION_GUIDE_VERSION = "permission_guide_version";
    static final String VARY_SPEED = "vary_speed", POSITION_NOISE = "position_noise", DEFORM_PATH = "deform_path";
    static final String START_DRIFT = "start_drift", END_DRIFT = "end_drift";
    static final String ROOT_MODE = "root_mode";
    static final String GOOGLE_FUSED = "google_fused";
    static final String HUAWEI_FUSED = "huawei_fused";
    static final String APP_LAYER = "app_layer", SYSTEM_LAYER = "system_layer";

    enum RadioSource {
        WIFI("WiFi 定位模拟", "wifi_sim", "root_wifi"),
        CELL("基站定位模拟", "cell_sim", "root_cell");

        final String title;
        private final String normalKey, rootKey;

        RadioSource(String title, String normalKey, String rootKey) {
            this.title = title;
            this.normalKey = normalKey;
            this.rootKey = rootKey;
        }

        String key(boolean root) { return root ? rootKey : normalKey; }
    }

    enum NumberOption {
        NOISE("noise_strength", "位置噪声值", 1, 0.5f),
        DEFORMATION("deformation_strength", "路径变形值", 1, 0.5f),
        START_DIAMETER("start_diameter_m", "起点飘移上限·米", 10, 3),
        END_DIAMETER("end_diameter_m", "终点飘移上限·米", 10, 1),
        END_ANGLE("end_angle_deg", "终点飘移搜索角度", 360, 45),
        SEGMENT("segment_pace", "分段配速波动·±秒/km", 120, 30),
        RIPPLE("speed_ripple", "短时速度波动·±%", 25, 4),
        SPEED_LIMIT("speed_limit", "速度上限·m/s", 1, 20, 6.5f, false),
        CADENCE("cadence", "基准步频·步/分钟", 80, 220, 170, true),
        CADENCE_JITTER("cadence_jitter", "步频波动·±步/分钟", 0, 30, 5, true),
        YAW_LIMIT("yaw_limit", "设备朝向偏移·±°", 0, 180, 60, true),
        YAW_INTERVAL("yaw_interval", "平均换向间隔·秒", 5, 300, 45, true),
        ACCURACY("gps_accuracy", "水平精度·米", 1, 50, 5, false),
        ACCURACY_JITTER("gps_accuracy_jitter", "精度波动·±米", 15, 1),
        VISIBLE("sat_visible", "可见卫星数", 4, 32, 12, true),
        USED("sat_used", "参与定位卫星数", 4, 32, 9, true),
        SAT_JITTER("sat_jitter", "卫星数波动·±颗", 0, 8, 1, true),
        CN0_MIN("cn0_min", "载噪比下限·dB-Hz", 5, 55, 22, true),
        CN0_MAX("cn0_max", "载噪比上限·dB-Hz", 5, 55, 45, true),
        WIFI_COUNT("wifi_count", "WiFi 数量", 1, 16, 6, true),
        WIFI_JITTER("wifi_jitter", "WiFi 数量波动·±个", 0, 8, 1, true),
        CELL_COUNT("cell_count", "基站数量", 1, 8, 4, true),
        CELL_JITTER("cell_jitter", "基站数量波动·±个", 0, 4, 1, true);

        final String key, title;
        final int min, max;
        final boolean integer;
        final float initial;

        NumberOption(String key, String title, int max, float initial) {
            this(key, title, 0, max, initial, false);
        }

        NumberOption(String key, String title, int min, int max, float initial, boolean integer) {
            this.key = key;
            this.title = title;
            this.min = min;
            this.max = max;
            this.initial = initial;
            this.integer = integer;
        }
    }
    TrackStore store;
    SharedPreferences preferences;
    RunService session;
    boolean startingService;
    Runnable onSessionChanged;
    Runnable onReplayPosition;
    Runnable onTracksChanged;
    private final Executor fileIo = Executors.newSingleThreadExecutor();
    final AppUpdates updates = new AppUpdates(this);
    final GoogleReplay googleReplay = new GoogleReplay(this);
    final HuaweiReplay huaweiReplay = new HuaweiReplay(this);
    boolean checkingRoot;
    private boolean openingFrameworkScope;
    final LocationAudit locationAudit = BuildConfig.DEBUG ? new LocationAudit() : null;
    record Preview(String key, String sourceName, boolean randomTemplate, ReplayPlan plan) {
        String templateLabel() { return randomTemplate ? "随机选择" : sourceName; }
    }
    private Preview preview;
    private MediaPlayer finishSound;

    // 由应用持有播放器，抵达终点后立即收起悬浮窗也能听完尾音。
    void playFinishSound() {
        releaseFinishSound();
        AudioAttributes audio = new AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_NOTIFICATION)
                .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                .build();
        try {
            finishSound = MediaPlayer.create(this, R.raw.replay_finish, audio, AudioManager.AUDIO_SESSION_ID_GENERATE);
            if (finishSound == null) {
                android.util.Log.w("RunApp", "无法加载终点提示音");
                return;
            }
            finishSound.setOnCompletionListener(player -> {
                if (player == finishSound) releaseFinishSound();
            });
            finishSound.start();
        } catch (RuntimeException e) {
            releaseFinishSound();
            android.util.Log.w("RunApp", "终点提示音播放失败", e);
        }
    }

    private void releaseFinishSound() {
        if (finishSound != null) {
            finishSound.release();
            finishSound = null;
        }
    }

    @Override public void onCreate() {
        super.onCreate();
        store = new TrackStore(this);
        preferences = getSharedPreferences("run_settings", MODE_PRIVATE);
        if (locationAudit != null) {
            getSystemService(AppOpsManager.class).setOnOpNotedCallback(getMainExecutor(), locationAudit);
        }
    }

    boolean privacyAccepted() { return preferences.getBoolean(PRIVACY_ACCEPTED, false); }

    void acceptPrivacy() { preferences.edit().putBoolean(PRIVACY_ACCEPTED, true).apply(); }

    boolean firstGuideDone() { return preferences.getBoolean(FIRST_GUIDE_DONE, false); }

    boolean needsPermissionGuide() {
        return !firstGuideDone() || preferences.getInt(PERMISSION_GUIDE_VERSION, 0) < BuildConfig.VERSION_CODE;
    }

    void completePermissionGuide() {
        preferences.edit().putBoolean(FIRST_GUIDE_DONE, true)
                .putInt(PERMISSION_GUIDE_VERSION, BuildConfig.VERSION_CODE).apply();
    }

    private static final int[] APPEARANCE_MODES = {
            UiModeManager.MODE_NIGHT_AUTO,
            UiModeManager.MODE_NIGHT_NO,
            UiModeManager.MODE_NIGHT_YES
    };

    int appearance() { return preferences.getInt("appearance", 0); }

    void setAppearance(int choice) {
        preferences.edit().putInt("appearance", choice).apply();
        getSystemService(UiModeManager.class).setApplicationNightMode(APPEARANCE_MODES[choice]);
    }

    int pace() { return preferences.getInt("pace", 360); }
    int publishHz() { return preferences.getInt(PUBLISH_HZ, 0); }
    boolean enabled(String option) { return preferences.getBoolean(option, true); }
    boolean rootMode() { return preferences.getBoolean(ROOT_MODE, false); }
    boolean googleFused() { return preferences.getBoolean(GOOGLE_FUSED, true); }
    boolean huaweiFused() { return preferences.getBoolean(HUAWEI_FUSED, true); }
    boolean appLayer() { return preferences.getBoolean(APP_LAYER, true); }
    boolean systemLayer() { return preferences.getBoolean(SYSTEM_LAYER, false); }
    boolean radioEnabled(RadioSource source, boolean root) {
        return preferences.getBoolean(source.key(root), true);
    }
    float value(NumberOption option) { return preferences.getFloat(option.key, option.initial); }

    boolean canChangeRootMode() {
        return !startingService && (session == null || session.phase == RunService.Phase.RECORDING);
    }

    void checkRootAccess(boolean enableMode) {
        if (checkingRoot) return;
        checkingRoot = true;
        changed();
        new Thread(() -> {
            String problem = rootAccessProblem();
            getMainExecutor().execute(() -> {
                checkingRoot = false;
                if (canChangeRootMode() && (enableMode || problem != null)) {
                    preferences.edit().putBoolean(ROOT_MODE, problem == null).apply();
                }
                changed();
                if (problem != null || !enableMode) {
                    Toast.makeText(this, problem == null ? "本应用已获得 Root 权限" : problem, Toast.LENGTH_LONG).show();
                }
            });
        }, "root-status").start();
    }

    void openFrameworkScope(Consumer<FrameworkScope.Problem> onProblem) {
        if (openingFrameworkScope) return;
        openingFrameworkScope = true;
        new Thread(() -> {
            FrameworkScope.Problem problem = FrameworkScope.open(BuildConfig.APPLICATION_ID, android.os.Process.myUid());
            getMainExecutor().execute(() -> {
                openingFrameworkScope = false;
                if (problem != null) onProblem.accept(problem);
            });
        }, "framework-scope").start();
    }

    // 开启模式和手动检测都以本应用实际取得的 UID 为准。
    private String rootAccessProblem() {
        if (android.os.Process.myUid() == 0) return null;
        Process command = null;
        try {
            command = new ProcessBuilder("su", "-c", "/system/bin/id -u").redirectErrorStream(true).start();
            if (!command.waitFor(30, TimeUnit.SECONDS)) return "Root 授权请求超时";
            try (BufferedReader output = new BufferedReader(new InputStreamReader(command.getInputStream()))) {
                if (command.exitValue() == 0 && output.lines().anyMatch(line -> line.trim().equals("0")))
                    return null;
            }
            return "未获得 Root 权限，请在 Root 管理器中授权后重试";
        } catch (IOException e) {
            return "无法获取ROOT权限";
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return "Root 权限检测已中断";
        } finally {
            if (command != null && command.isAlive()) command.destroyForcibly();
        }
    }

    ReplayPlan.Settings simulationSettings() {
        PaceProfile.Settings speed = enabled(VARY_SPEED) ? new PaceProfile.Settings(
                value(NumberOption.SEGMENT), value(NumberOption.RIPPLE), value(NumberOption.SPEED_LIMIT)) : null;
        return new ReplayPlan.Settings(pace(), speed,
                enabled(POSITION_NOISE) ? value(NumberOption.NOISE) : 0,
                enabled(DEFORM_PATH) ? value(NumberOption.DEFORMATION) : 0,
                enabled(START_DRIFT) ? new EndpointDrift.Sector(value(NumberOption.START_DIAMETER), 360) : null,
                enabled(END_DRIFT) ? new EndpointDrift.Sector(value(NumberOption.END_DIAMETER),
                        value(NumberOption.END_ANGLE)) : null,
                (int) value(NumberOption.CADENCE), (int) value(NumberOption.CADENCE_JITTER));
    }

    List<Track.Summary> templates() {
        List<Track.Summary> available = store.all();
        if (session != null && session.phase == RunService.Phase.RECORDING) {
            long recordingId = session.trackId;
            available.removeIf(track -> track.id() == recordingId);
        }
        return available;
    }

    Preview preview() { return preview; }

    void recalculatePreview() {
        if (startingService || (session != null && session.phase != RunService.Phase.RECORDING)) return;
        List<Track.Summary> available = templates();
        if (available.isEmpty()) { preview = null; return; }
        long selectedId = preferences.getLong(SELECTED_TEMPLATE, 0);
        Track.Summary source = null;
        for (Track.Summary track : available) {
            if (track.id() == selectedId) { source = track; break; }
        }
        boolean random = source == null;
        if (random) source = available.get(ThreadLocalRandom.current().nextInt(available.size()));
        ReplayPlan plan = new ReplayPlan(store.points(source.id()), simulationSettings());
        preview = new Preview(UUID.randomUUID().toString(), source.name(), random, plan);
    }

    Preview requirePreview(String key) {
        if (preview == null || !preview.key().equals(key))
            throw new IllegalArgumentException("模拟预览已更新，请确认当前路径后再启动");
        return preview;
    }

    void importTrack(Uri uri) {
        transfer(true, () -> {
            TrackFile file;
            try (InputStream in = getContentResolver().openInputStream(uri)) {
                if (in == null) throw new IOException("无法打开所选文件");
                file = TrackFile.read(in);
            }
            store.importTrack(file);
            return file.summary().name();
        });
    }

    void exportTrack(long id, Uri uri) {
        transfer(false, () -> {
            TrackFile file = store.forExport(id);
            try (OutputStream out = getContentResolver().openOutputStream(uri, "wt")) {
                if (out == null) throw new IOException("无法写入所选文件");
                file.write(out);
            }
            return file.summary().name();
        });
    }

    private interface FileAction { String run() throws IOException; }

    private void transfer(boolean importing, FileAction work) {
        String action = importing ? "导入" : "导出";
        fileIo.execute(() -> {
            try {
                String name = work.run();
                getMainExecutor().execute(() -> {
                    if (importing && preview == null) recalculatePreview();
                    if (importing && onTracksChanged != null) onTracksChanged.run();
                    Toast.makeText(this, "已" + action + "「" + name + "」", Toast.LENGTH_SHORT).show();
                });
            } catch (IOException | SQLiteException | SecurityException | IllegalArgumentException e) {
                getMainExecutor().execute(() ->
                        Toast.makeText(this, action + "失败：" + e.getMessage(), Toast.LENGTH_LONG).show());
            }
        });
    }

    void changed() { if (onSessionChanged != null) onSessionChanged.run(); }
}
