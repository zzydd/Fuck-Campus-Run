package cn.zzydd.app.fuck_campus_run;

import android.annotation.SuppressLint;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.location.Location;
import android.location.LocationListener;
import android.location.LocationManager;
import android.location.provider.ProviderProperties;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.PowerManager;
import android.os.SystemClock;
import android.view.WindowManager;
import android.widget.Toast;
import com.amap.api.maps.CoordinateConverter;
import com.amap.api.maps.model.LatLng;
import java.io.FileDescriptor;
import java.io.PrintWriter;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

public final class RunService extends Service implements LocationListener {
    static final String RECORD = "record", REPLAY = "replay", STOP = "stop";
    static final String END_RECORDING = "end_recording";
    static final String PREVIEW_KEY = "preview_key";
    static final String PROVIDER = "zzydd_run_replay";
    private static final List<String> TEST_CHANNELS = List.of(LocationManager.GPS_PROVIDER,
            LocationManager.NETWORK_PROVIDER, LocationManager.FUSED_PROVIDER, PROVIDER);
    private static final long START_TIMEOUT_MS = 5000;
    static final long RECORD_GPS_INTERVAL_MS = 0; // 准备页和正式录入都按设备实际输出接收 GPS。
    enum Phase {
        IDLE("空闲"), RECORDING("正在录入"), PREPARING("正在确认起点"), READY("保持起点"),
        RUNNING("模拟中"), PAUSED("已暂停"), AT_END("保持终点");
        final String title;
        Phase(String title) { this.title = title; }
    }

    Phase phase = Phase.IDLE;
    String title = "";
    long trackId;
    ReplayPlan plan;
    Track.Fix observed;
    float mapBearing;
    final ArrayList<Track.Fix> recorded = new ArrayList<>();
    double recordedMeters;
    private long openedAt, openedElapsed, firstFixNs, frozenMs, runningSince;
    private PublishSchedule schedule;
    private ReplayPlan.Position heldPosition;
    private double startOffsetMeters;
    private RadioLocation.Frame lastRadio;
    private ReplayEnvironment.Session environmentSession;
    private ReplayEnvironment environment;
    private ReplayLink.Publisher link;
    private Toast systemNotice;
    private CoordinateConverter converter;
    private RunMotion motion;
    private RunMotion.State lastMotion;
    private long lastPublishedMs;
    private RunApp app;
    private LocationManager locations;
    private final List<String> testProviders = new ArrayList<>();
    private final List<Location> startSamples = new ArrayList<>();
    private long readyElapsed;
    private final Runnable confirmStart = this::checkStart;
    private GoogleReplay google;
    private HuaweiReplay huawei;
    private boolean waitingForHuaweiStop;
    private boolean subscribed;
    private PowerManager.WakeLock screenLock;
    private FloatingControls controls;
    private final Handler clock = new Handler(Looper.getMainLooper());
    private static final String CHANNEL = "run_session";
    private static final int NOTICE_ID = 1;

    @Override public void onCreate() {
        super.onCreate();
        app = (RunApp)getApplication();
        locations = getSystemService(LocationManager.class);
        getSystemService(NotificationManager.class).createNotificationChannel(
                new NotificationChannel(CHANNEL, "录入与回放", NotificationManager.IMPORTANCE_LOW));
    }

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        app.startingService = false;
        if (intent == null || STOP.equals(intent.getAction())) {
            if (phase != Phase.RECORDING) finishSession(false);
            return START_NOT_STICKY;
        }
        if (END_RECORDING.equals(intent.getAction())) {
            if (phase == Phase.RECORDING || phase == Phase.IDLE) finishSession(false);
            return START_NOT_STICKY;
        }
        if (phase != Phase.IDLE) return START_NOT_STICKY;
        if (!app.privacyAccepted() || app.updates.required()) {
            stopSelf(startId);
            return START_NOT_STICKY;
        }
        boolean recording = RECORD.equals(intent.getAction());
        trackId = 0;
        recorded.clear();
        recordedMeters = 0;
        frozenMs = 0;
        observed = null;
        mapBearing = Float.NaN;
        plan = null;
        title = intent.getStringExtra("name");
        boolean rootPlayback = !recording && app.rootMode();
        phase = recording ? Phase.RECORDING : Phase.PREPARING;
        app.session = this;
        try {
            if (!recording) {
                RunApp.Preview preview = app.requirePreview(intent.getStringExtra(PREVIEW_KEY));
                plan = preview.plan();
                schedule = new PublishSchedule(plan, app.publishHz());
                title = preview.templateLabel();
                mapBearing = 0;
                for (ReplayPlan.Position sample : plan.samples) {
                    if (sample.speed() > 0) { mapBearing = sample.bearing(); break; }
                }
            }
            startForeground(NOTICE_ID, notification(), ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION);
            if (recording) {
                if (!locations.isProviderEnabled(LocationManager.GPS_PROVIDER))
                    throw new IllegalArgumentException("请先开启 GPS 定位");
                openedElapsed = SystemClock.elapsedRealtime();
                openedAt = System.currentTimeMillis();
                locations.requestLocationUpdates(LocationManager.GPS_PROVIDER, RECORD_GPS_INTERVAL_MS, 0, this, Looper.getMainLooper());
                subscribed = true;
            } else {
                motion = new RunMotion(plan, mapBearing, app.value(RunApp.NumberOption.YAW_LIMIT),
                        (int) app.value(RunApp.NumberOption.YAW_INTERVAL));
                if (rootPlayback) {
                    converter = TrackMaps.gpsConverter(this);
                    link = new ReplayLink.Publisher(this, app.appLayer(), app.systemLayer(), this::onLinkChanged);
                    if (link.startConfirmed()) phase = Phase.READY;
                }
                environmentSession = new ReplayEnvironment.Session();
                openedElapsed = SystemClock.elapsedRealtime();
                readyElapsed = openedElapsed;
                heldPosition = plan.waitingAt(0);
                publish(heldPosition, openedElapsed);
                controls = new FloatingControls(this);
                controls.show();
                if (!rootPlayback) clock.post(confirmStart);
                clock.postDelayed(tick, nextHoldDelayMs());
            }
            keepSessionScreenOn();
            app.changed();
        } catch (SecurityException | IllegalArgumentException | WindowManager.BadTokenException e) {
            message("启动失败：" + e.getMessage());
            closeSession();
        }
        return START_NOT_STICKY;
    }

    // 录入和回放切到其他应用后仍需常亮，停止任务或销毁服务时统一释放。
    @SuppressLint("WakelockTimeout")
    @SuppressWarnings("deprecation")
    private void keepSessionScreenOn() {
        screenLock = getSystemService(PowerManager.class).newWakeLock(
                PowerManager.SCREEN_BRIGHT_WAKE_LOCK, getPackageName() + ":run_session");
        screenLock.acquire();
    }

    private void openTestProviders(Location fix, Track.Fix origin, RadioLocation.Frame radio) {
        List<ProviderProperties> settings = new ArrayList<>();
        for (String name : TEST_CHANNELS) {
            startSamples.add(ReplayFrame.forProvider(fix, origin, radio, name));
            ProviderProperties original = locations.hasProvider(name) ? locations.getProviderProperties(name) : null;
            ProviderProperties.Builder properties = original != null ? new ProviderProperties.Builder(original)
                    : new ProviderProperties.Builder().setAccuracy(ProviderProperties.ACCURACY_FINE)
                    .setPowerUsage(ProviderProperties.POWER_USAGE_LOW)
                    .setHasSatelliteRequirement(LocationManager.GPS_PROVIDER.equals(name))
                    .setHasNetworkRequirement(LocationManager.NETWORK_PROVIDER.equals(name));
            settings.add(properties.setHasAltitudeSupport(true)
                    .setHasSpeedSupport(true).setHasBearingSupport(true).build());
        }
        for (int index = 0; index < startSamples.size(); index++) {
            Location sample = startSamples.get(index);
            String name = sample.getProvider();
            locations.addTestProvider(name, settings.get(index));
            testProviders.add(name);
            locations.setTestProviderEnabled(name, true);
            locations.setTestProviderLocation(name, sample);
        }
        locations.requestLocationUpdates(LocationManager.GPS_PROVIDER, 0, 0, this, Looper.getMainLooper());
        subscribed = true;
        Location fused = startSamples.get(TEST_CHANNELS.indexOf(LocationManager.FUSED_PROVIDER));
        if (app.googleFused()) {
            google = app.googleReplay;
            if (!google.start(fused, () -> clock.post(confirmStart))) message("Google Play 服务不可用");
        }
        if (app.huaweiFused()) {
            huawei = app.huaweiReplay;
            huawei.start(fused, () -> clock.post(confirmStart));
        }
    }

    private String pendingProvider() {
        for (Location sample : startSamples) {
            Location cached = locations.getLastKnownLocation(sample.getProvider());
            if (cached == null || !cached.isMock() || !sample.getProvider().equals(cached.getProvider())
                    || cached.getElapsedRealtimeNanos() != sample.getElapsedRealtimeNanos()
                    || cached.distanceTo(sample) > 0.5f) return sample.getProvider();
        }
        return null;
    }

    private void checkStart() {
        clock.removeCallbacks(confirmStart);
        if (link != null) {
            updateRootStatus();
            return;
        }
        if (phase != Phase.PREPARING) return;
        if ((google != null && google.rejectedFirstWrite()) || (huawei != null && huawei.rejectedFirstWrite())) {
            closeSession();
            return;
        }
        String pending = google != null && google.awaitingFirstWrite() ? "Google" :
                huawei != null && huawei.awaitingFirstWrite() ? "华为" : null;
        boolean awaitingSdk = pending != null;
        try {
            if (!awaitingSdk) pending = pendingProvider();
        } catch (SecurityException | IllegalArgumentException error) {
            message("无法确认系统测试位置，模拟已停止");
            closeSession();
            return;
        }
        if (pending != null) {
            long remaining = START_TIMEOUT_MS - (SystemClock.elapsedRealtime() - openedElapsed);
            if (remaining > 0) {
                clock.postDelayed(confirmStart, awaitingSdk ? remaining : Math.min(remaining, 100));
            } else {
                message(pending + " 未确认模拟起点，已停止模拟");
                closeSession();
            }
            return;
        }
        markReady();
    }

    private void markReady() {
        readyElapsed = SystemClock.elapsedRealtime();
        startSamples.clear();
        phase = Phase.READY;
        observe(heldPosition.fix());
        controls.update();
        app.changed();
    }

    private void writeSample(Location sample) {
        locations.setTestProviderLocation(sample.getProvider(), sample);
        if (LocationManager.FUSED_PROVIDER.equals(sample.getProvider())) {
            if (google != null) google.publish(sample);
            if (huawei != null) huawei.publish(sample);
        }
    }

    private void publish(ReplayPlan.Position position, long sampledAtMs) {
        long wallTime = System.currentTimeMillis() - (SystemClock.elapsedRealtime() - sampledAtMs);
        if (phase == Phase.PREPARING && !startSamples.isEmpty()) {
            for (Location sample : startSamples) {
                sample.setTime(wallTime);
                sample.setElapsedRealtimeNanos(sampledAtMs * 1_000_000L);
                writeSample(sample);
            }
            lastPublishedMs = sampledAtMs;
            return;
        }
        Location fix = new Location(LocationManager.GPS_PROVIDER);
        fix.setLatitude(position.fix().lat());
        fix.setLongitude(position.fix().lon());
        fix.setTime(wallTime);
        fix.setElapsedRealtimeNanos(sampledAtMs * 1_000_000L);
        boolean root = link != null;
        environment = environmentSession.at(app, root, sampledAtMs - openedElapsed);
        long timeMs = atStart() ? 0 : position.fix().timeMs();
        lastMotion = motion.advance(timeMs, sampledAtMs, position.speed(), position.bearing(),
                phase == Phase.RUNNING ? schedule.nextMs : timeMs);
        fix.setAccuracy(environment.accuracy());
        fix.setSpeed(position.speed());
        if (fix.getSpeed() > 0) fix.setBearing((float) lastMotion.heading());
        applyMeasurements(fix, position.fix().measurements());
        environment.addGpsExtras(fix);
        Track.Fix origin = plan.points.get(0);
        RadioLocation.Frame radio = RadioLocation.at(origin, position.fix(), environment);
        if (root) {
            mapBearing = (float) lastMotion.heading();
            observe(position.fix());
            LatLng map = TrackMaps.convert(converter, fix.getLatitude(), fix.getLongitude());
            link.publish(new ReplayFrame(fix, map.latitude, map.longitude, lastMotion, origin, environment, radio));
        } else if (phase == Phase.PREPARING) {
            openTestProviders(fix, origin, radio);
        } else {
            for (String name : testProviders) writeSample(ReplayFrame.forProvider(fix, origin, radio, name));
        }
        lastRadio = radio;
        lastPublishedMs = sampledAtMs;
    }

    RunMotion.State motionPreview() { return link == null ? lastMotion : null; }

    String systemWarning() { return link == null ? null : link.systemWarning(); }

    String startHint() {
        if (phase != Phase.PREPARING || link == null || link.startConfirmed()) return null;
        return link.waitingForSystem() ? "等待系统层确认首次位置发布。" : "等待应用首次定位。请打开需要定位的应用。";
    }

    private void onLinkChanged() {
        clock.removeCallbacks(confirmStart);
        clock.post(confirmStart);
    }

    private void updateRootStatus() {
        String warning = systemWarning();
        if (warning != null && systemNotice == null) {
            systemNotice = Toast.makeText(this, warning, Toast.LENGTH_LONG);
            systemNotice.show();
        } else if (warning == null && systemNotice != null) {
            systemNotice.cancel();
        }
        if (phase == Phase.PREPARING && link.startConfirmed()) {
            markReady();
            return;
        }
        if (phase == Phase.READY && !link.startConfirmed()) {
            phase = Phase.PREPARING;
            heldPosition = plan.waitingAt(0);
            controls.update();
        }
        app.changed();
    }

    @Override protected void dump(FileDescriptor fd, PrintWriter out, String[] args) {
        out.println("phase=" + phase + " rootMode=" + app.rootMode());
        out.println("providers=" + String.join(",", testProviders) + " elapsedRealtimeMs=" + lastPublishedMs);
        if (plan != null) out.println("startConfirmedMs="
                + (phase == Phase.PREPARING ? "pending" : readyElapsed - openedElapsed));
        if (schedule != null) out.println("publishHz=" +
                (schedule.intervalMs == 0 ? "default" : 1000 / schedule.intervalMs));
        if (link != null) {
            link.dump(out);
            out.println("lsposed=" + link.status());
        } else if (plan != null) {
            out.println(google == null ? "googleFused=off" : google.status());
            out.println(huawei == null ? "huaweiFused=off" : huawei.status());
        }
        if (lastMotion != null) out.printf(Locale.ROOT,
                "steps=%.3f cadence=%.2f stride=%.3f heading=%.2f yaw=%.2f yawRate=%.4f%n",
                lastMotion.steps(), lastMotion.cadence(), lastMotion.stride(),
                lastMotion.heading(), lastMotion.yaw(), lastMotion.yawRate());
        if (environment != null) out.println("environment=" + environment);
        if (app.locationAudit != null) app.locationAudit.dump(out);
        if (lastRadio == null) { out.println("radioInputs=off"); return; }
        out.println("radioInputs=app-simulated");
        RadioLocation.dumpReading(out, "wifi", lastRadio.wifi());
        RadioLocation.dumpReading(out, "cell", lastRadio.cell());
        dumpRadioEstimate(out, LocationManager.NETWORK_PROVIDER, lastRadio.network());
        dumpRadioEstimate(out, LocationManager.FUSED_PROVIDER, lastRadio.fused());
    }

    private void dumpRadioEstimate(PrintWriter out, String provider, RadioLocation.Estimate estimate) {
        if (link == null && !testProviders.contains(provider)) { out.println(provider + "=unavailable"); return; }
        Track.Fix point = Track.shifted(plan.points.get(0), estimate.east(), estimate.north());
        out.printf(Locale.ROOT, "%s lat=%.7f lon=%.7f accuracyM=%.2f%n",
                provider, point.lat(), point.lon(), estimate.accuracy());
    }

    private static Track.Measurements readMeasurements(Location fix) {
        double mslAltitude = Double.NaN;
        float mslAccuracy = Float.NaN;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            if (fix.hasMslAltitude()) mslAltitude = fix.getMslAltitudeMeters();
            if (fix.hasMslAltitudeAccuracy()) mslAccuracy = fix.getMslAltitudeAccuracyMeters();
        }
        return new Track.Measurements(fix.hasAltitude() ? fix.getAltitude() : Double.NaN,
                fix.hasVerticalAccuracy() ? fix.getVerticalAccuracyMeters() : Float.NaN,
                fix.hasSpeedAccuracy() ? fix.getSpeedAccuracyMetersPerSecond() : Float.NaN,
                fix.hasBearingAccuracy() ? fix.getBearingAccuracyDegrees() : Float.NaN,
                mslAltitude, mslAccuracy);
    }

    private static void applyMeasurements(Location fix, Track.Measurements m) {
        if (!Double.isNaN(m.altitudeM())) {
            fix.setAltitude(m.altitudeM());
            if (!Float.isNaN(m.verticalAccuracyM())) fix.setVerticalAccuracyMeters(m.verticalAccuracyM());
        }
        if (!Float.isNaN(m.speedAccuracyMps())) fix.setSpeedAccuracyMetersPerSecond(m.speedAccuracyMps());
        if (fix.hasBearing() && !Float.isNaN(m.bearingAccuracyDeg())) fix.setBearingAccuracyDegrees(m.bearingAccuracyDeg());
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE && !Double.isNaN(m.mslAltitudeM())) {
            fix.setMslAltitudeMeters(m.mslAltitudeM());
            if (!Float.isNaN(m.mslAccuracyM())) fix.setMslAltitudeAccuracyMeters(m.mslAccuracyM());
        }
    }

    private void observe(Track.Fix point) {
        observed = point;
        if (app.onReplayPosition != null) app.onReplayPosition.run();
    }

    @Override public void onLocationChanged(Location fix) {
        if (phase == Phase.IDLE) return;
        if (phase != Phase.RECORDING) {
            if (LocationManager.GPS_PROVIDER.equals(fix.getProvider()) && fix.isMock()
                    && fix.getElapsedRealtimeMillis() >= openedElapsed) {
                if (fix.hasBearing()) mapBearing = fix.getBearing();
                observe(new Track.Fix(elapsed(), fix.getLatitude(), fix.getLongitude()));
            }
            return;
        }
        if (!LocationManager.GPS_PROVIDER.equals(fix.getProvider()) || fix.isMock()
                || fix.getElapsedRealtimeMillis() < openedElapsed) return;
        Track.Fix lastRecorded = recorded.isEmpty() ? null : recorded.get(recorded.size() - 1);
        if (lastRecorded == null) firstFixNs = fix.getElapsedRealtimeNanos();
        long time = (fix.getElapsedRealtimeNanos() - firstFixNs) / 1_000_000;
        if (lastRecorded != null && time <= lastRecorded.timeMs()) return;
        Track.Fix point = new Track.Fix(time, fix.getLatitude(), fix.getLongitude(), readMeasurements(fix));
        double meters = recordedMeters + (lastRecorded == null ? 0 : Track.distance(lastRecorded, point));
        if (!fix.hasSpeed() || fix.getSpeed() > 0) {
            if (fix.hasBearing()) mapBearing = fix.getBearing();
            else if (lastRecorded != null && meters > recordedMeters)
                mapBearing = Track.bearing(Track.east(lastRecorded, point), Track.north(lastRecorded, point));
        }
        trackId = app.store.append(trackId, title, openedAt, point, meters);
        recorded.add(point);
        recordedMeters = meters;
    }

    @Override public void onProviderDisabled(String provider) {
        if (phase == Phase.IDLE) return;
        if (phase == Phase.RECORDING) {
            message("GPS 已关闭，重新开启后可继续录入");
            return;
        }
        message("定位提供器已关闭，当前任务已结束");
        closeSession();
    }

    long elapsed() {
        if (phase == Phase.RECORDING) return SystemClock.elapsedRealtime() - openedElapsed;
        if (phase == Phase.RUNNING) return Math.min(plan.durationMs,
                frozenMs + SystemClock.elapsedRealtime() - runningSince);
        return frozenMs;
    }

    void play() {
        if (phase != Phase.READY && phase != Phase.PAUSED) return;
        if (phase == Phase.READY && link != null && !link.startConfirmed()) return;
        if (phase == Phase.READY) startOffsetMeters = heldPosition.meters();
        schedule.nextMs = frozenMs;
        runningSince = SystemClock.elapsedRealtime();
        phase = Phase.RUNNING;
        transition();
    }

    void pause() {
        if (phase != Phase.RUNNING) return;
        frozenMs = elapsed();
        heldPosition = plan.fromStartOffset(plan.at(frozenMs), startOffsetMeters).stopped();
        phase = frozenMs == plan.durationMs ? Phase.AT_END : Phase.PAUSED;
        transition();
    }

    private boolean atStart() { return phase == Phase.READY || phase == Phase.PREPARING; }

    private long nextHoldDelayMs() {
        long interval = schedule.holdInterval(atStart());
        return interval - (SystemClock.elapsedRealtime() - lastPublishedMs) % interval;
    }

    private void transition() {
        clock.removeCallbacks(tick);
        updateReplay(true);
    }

    private final Runnable tick = () -> updateReplay(false);

    private void updateReplay(boolean phaseChanged) {
        long time = elapsed();
        try {
            if (phase == Phase.RUNNING) {
                ReplayPlan.Position point = schedule.poll(time);
                if (point != null) {
                    ReplayPlan.Position sample = plan.fromStartOffset(point, startOffsetMeters);
                    publish(sample, runningSince + (sample.fix().timeMs() - frozenMs));
                }
                if (time == plan.durationMs) {
                    frozenMs = time;
                    heldPosition = point;
                    phase = Phase.AT_END;
                    phaseChanged = true;
                }
            } else {
                long sampledAt = SystemClock.elapsedRealtime();
                // 待命、暂停和终点按上一帧校时，避免发布耗时逐帧累积。
                if (!phaseChanged) sampledAt -= (sampledAt - lastPublishedMs) % schedule.holdInterval(atStart());
                if (phase == Phase.READY) {
                    heldPosition = plan.waitingAt(Math.max(0, sampledAt - readyElapsed));
                }
                publish(heldPosition, sampledAt);
            }
        } catch (SecurityException | IllegalArgumentException e) {
            message("测试定位已中断：" + e.getMessage());
            closeSession();
            return;
        }
        if (phaseChanged || phase == Phase.RUNNING) controls.update();
        if (phase == Phase.RUNNING) {
            clock.postDelayed(tick, Math.min(500, Math.max(0, schedule.nextMs - elapsed())));
        } else {
            clock.postDelayed(tick, nextHoldDelayMs());
        }
        if (phaseChanged) {
            if (phase == Phase.AT_END) app.playFinishSound();
            getSystemService(NotificationManager.class).notify(NOTICE_ID, notification());
            app.changed();
        }
    }

    String recordingProblem() {
        int count = recorded.size();
        long duration = count == 0 ? 0 : recorded.get(count - 1).timeMs();
        return Track.invalidReason(count, recordedMeters, duration);
    }

    void finishSession(boolean returnToApp) {
        if (phase == Phase.RECORDING) {
            if (recordingProblem() == null) message("轨迹已保存");
            else if (trackId != 0) app.store.delete(trackId);
        }
        if (returnToApp) startActivity(mainIntent(0));
        closeSession();
    }

    private void closeSession() {
        HuaweiReplay finishing = huawei;
        huawei = null;
        release();
        if (finishing != null) {
            // HMS 在关闭测试模式时也检查前台定位权限，等异步回执后再结束前台服务。
            waitingForHuaweiStop = true;
            finishing.stop(() -> {
                waitingForHuaweiStop = false;
                stopIfIdle();
            });
        } else stopIfIdle();
    }

    private void stopIfIdle() {
        if (phase != Phase.IDLE || waitingForHuaweiStop) return;
        stopForeground(STOP_FOREGROUND_REMOVE);
        stopSelf();
    }

    private void release() {
        clock.removeCallbacks(tick);
        clock.removeCallbacks(confirmStart);
        startSamples.clear();
        if (systemNotice != null) {
            systemNotice.cancel();
            systemNotice = null;
        }
        if (link != null) {
            link.close();
            link = null;
            converter = null;
        }
        if (google != null) {
            google.stop();
            google = null;
        }
        if (huawei != null) {
            huawei.stop();
            huawei = null;
        }
        motion = null;
        schedule = null;
        lastMotion = null;
        lastRadio = null;
        environmentSession = null;
        environment = null;
        lastPublishedMs = 0;
        if (screenLock != null) {
            if (screenLock.isHeld()) screenLock.release();
            screenLock = null;
        }
        phase = Phase.IDLE;
        if (subscribed) {
            locations.removeUpdates(this);
            subscribed = false;
        }
        for (int i = testProviders.size() - 1; i >= 0; i--) {
            String name = testProviders.get(i);
            try {
                locations.removeTestProvider(name);
            } catch (SecurityException | IllegalArgumentException e) {
                android.util.Log.w("RunService", "无法撤销测试提供器 " + name, e);
            }
        }
        testProviders.clear();
        if (controls != null) {
            controls.dismiss();
            controls = null;
        }
        if (app.session == this) {
            app.session = null;
            app.changed();
        }
    }

    private Intent mainIntent(int tab) {
        return new Intent(this, MainActivity.class).putExtra("tab", tab)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP);
    }

    private Notification notification() {
        boolean recording = phase == Phase.RECORDING;
        int tab = recording ? 1 : 0;
        PendingIntent open = PendingIntent.getActivity(this, tab, mainIntent(tab),
                PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        int flags = PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT;
        PendingIntent stop = recording
                ? PendingIntent.getActivity(this, 11, mainIntent(1).setAction(END_RECORDING), flags)
                : PendingIntent.getService(this, 10, new Intent(this, RunService.class).setAction(STOP), flags);
        return new Notification.Builder(this, CHANNEL)
                .setSmallIcon(R.drawable.ic_app_notification)
                .setColor(getColor(R.color.accent))
                .setContentTitle(recording ? "正在录制轨迹" : "正在模拟并回放轨迹")
                .setContentText(recording ? "点击查看录制进度" : "点击查看当前进度与轨迹")
                .setContentIntent(open).setOngoing(true).setOnlyAlertOnce(true)
                .addAction(new Notification.Action.Builder(null, recording ? "结束录入" : "停止", stop).build())
                .build();
    }

    private void message(String s) { Toast.makeText(this, s, Toast.LENGTH_LONG).show(); }
    @Override public void onConfigurationChanged(android.content.res.Configuration config) {
        super.onConfigurationChanged(config);
        if (controls != null) controls = controls.recreate();
    }

    @Override public void onDestroy() { release(); super.onDestroy(); }
    @Override public IBinder onBind(Intent intent) { return null; }
}
