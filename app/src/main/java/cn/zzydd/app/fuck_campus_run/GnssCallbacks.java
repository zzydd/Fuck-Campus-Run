package cn.zzydd.app.fuck_campus_run;

import android.location.GnssStatus;
import android.location.LocationManager;
import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.Map;
import java.util.concurrent.Executor;
import de.robv.android.xposed.XC_MethodHook;
import static cn.zzydd.app.fuck_campus_run.ReplayModule.*;
import static de.robv.android.xposed.XposedHelpers.findAndHookMethod;

final class GnssCallbacks {
    private final Map<GnssStatus.Callback, Receiver> receivers = new IdentityHashMap<>();

    // 信号等级取参与定位的卫星平均载噪比，保持高德与 Android 使用同一组读数。
    static boolean strongSignal(long elapsedMs, ReplayEnvironment environment) {
        GnssStatus status = sky(elapsedMs, environment);
        double sum = 0;
        for (int i = 0; i < environment.used(); i++) sum += status.getCn0DbHz(i);
        return sum / environment.used() >= 25;
    }

    // 构造完整快照，让卫星总数、逐星读数和参与定位的数量始终对应。
    static GnssStatus sky(long elapsedMs, ReplayEnvironment environment) {
        GnssStatus.Builder builder = new GnssStatus.Builder();
        double seconds = elapsedMs / 1000.0;
        for (int i = 0; i < environment.visible(); i++) {
            boolean used = i < environment.used();
            float elevation = environment.elevation(i, seconds);
            float azimuth = (float) ((i * 137.5 + seconds / 120) % 360);
            float cn0 = environment.carrierNoise(i, seconds, elevation);
            builder.addSatellite(GnssStatus.CONSTELLATION_GPS, i + 1, cn0, elevation, azimuth,
                    true, true, used, true, 1575.42e6f, false, 0);
        }
        return builder.build();
    }

    void install() {
        // Android 13 的 Handler 注册入口也会转到 Executor 重载。
        findAndHookMethod(LocationManager.class, "registerGnssStatusCallback",
                Executor.class, GnssStatus.Callback.class, new XC_MethodHook() {
                    @Override protected void beforeHookedMethod(MethodHookParam p) {
                        GnssStatus.Callback callback = (GnssStatus.Callback) p.args[1];
                        synchronized (receivers) {
                            Receiver receiver = receivers.computeIfAbsent(callback, Receiver::new);
                            receiver.executor = (Executor) p.args[0];
                            p.args[1] = receiver;
                        }
                    }

                    @Override protected void afterHookedMethod(MethodHookParam p) {
                        Receiver receiver = (Receiver) p.args[1];
                        synchronized (receivers) {
                            if (Boolean.TRUE.equals(p.getResult())) receiver.registered = true;
                            else if (!receiver.registered) receivers.remove(receiver.callback);
                        }
                    }
                });
        findAndHookMethod(LocationManager.class, "unregisterGnssStatusCallback",
                GnssStatus.Callback.class, before(p -> {
                    synchronized (receivers) {
                        Receiver receiver = receivers.remove(p.args[0]);
                        if (receiver == null) return;
                        receiver.registered = false;
                        p.args[0] = receiver;
                    }
                }));
    }

    void update(ReplayFrame frame) {
        ArrayList<Receiver> pending;
        synchronized (receivers) {
            if (receivers.isEmpty()) return;
            pending = new ArrayList<>(receivers.values());
        }
        long now = frame == null ? -1 : frame.gps().getElapsedRealtimeMillis();
        GnssStatus status = null;
        for (Receiver receiver : pending) {
            if (!receiver.registered) continue;
            if (frame == null) {
                receiver.finish();
            } else if (receiver.lastMs < 0 || now - receiver.lastMs >= 1000) {
                if (status == null) status = sky(now, frame.environment());
                receiver.publish(now, status);
            }
        }
    }

    private static final class Receiver extends GnssStatus.Callback {
        final GnssStatus.Callback callback;
        volatile Executor executor;
        volatile boolean registered;
        private boolean deviceStarted;
        private long lastMs = -1;

        Receiver(GnssStatus.Callback callback) { this.callback = callback; }

        @Override public void onStarted() {
            deviceStarted = true;
            if (current == null) callback.onStarted();
        }

        @Override public void onStopped() {
            deviceStarted = false;
            if (current == null) callback.onStopped();
        }

        @Override public void onFirstFix(int ttffMs) {
            if (current == null) callback.onFirstFix(ttffMs);
        }

        @Override public void onSatelliteStatusChanged(GnssStatus status) {
            if (current == null) callback.onSatelliteStatusChanged(status);
        }

        void publish(long now, GnssStatus status) {
            boolean first = lastMs < 0;
            lastMs = now;
            executor.execute(() -> {
                if (!registered || current == null) return;
                if (first) {
                    if (!deviceStarted) callback.onStarted();
                    callback.onFirstFix(0);
                }
                callback.onSatelliteStatusChanged(status);
            });
        }

        void finish() {
            if (lastMs < 0) return;
            lastMs = -1;
            executor.execute(() -> {
                if (registered && current == null && !deviceStarted) callback.onStopped();
            });
        }
    }
}
