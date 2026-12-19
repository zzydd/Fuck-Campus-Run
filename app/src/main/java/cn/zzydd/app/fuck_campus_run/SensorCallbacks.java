package cn.zzydd.app.fuck_campus_run;

import android.hardware.Sensor;
import android.hardware.SensorAdditionalInfo;
import android.hardware.SensorEvent;
import android.hardware.SensorEventCallback;
import android.hardware.SensorEventListener;
import android.hardware.SensorEventListener2;
import android.hardware.SensorManager;
import android.os.Handler;
import android.os.SystemClock;
import java.lang.reflect.Constructor;
import java.util.Arrays;
import java.util.IdentityHashMap;
import java.util.Map;
import static android.hardware.Sensor.*;
import static cn.zzydd.app.fuck_campus_run.ReplayModule.*;
import static de.robv.android.xposed.XposedHelpers.*;

final class SensorCallbacks {
    private final Handler main;
    private final Map<SensorEventListener, Receiver> listeners = new IdentityHashMap<>();
    private final Runnable tick = this::sample;
    private Constructor<?> eventConstructor;
    private boolean playing;

    SensorCallbacks(Handler main) { this.main = main; }

    // 在统一的注册入口保留每位监听者的 Looper、采样周期和各自登记的传感器。
    void install() {
        eventConstructor = findConstructorExact(SensorEvent.class, Sensor.class, int.class, long.class, float[].class);
        Class<?> manager = findClass("android.hardware.SystemSensorManager", null);
        findAndHookMethod(manager, "registerListenerImpl", SensorEventListener.class, Sensor.class,
                int.class, Handler.class, int.class, int.class, new de.robv.android.xposed.XC_MethodHook() {
                    @Override protected void beforeHookedMethod(MethodHookParam p) {
                        SensorEventListener listener = (SensorEventListener) p.args[0];
                        if (listener == null || p.args[1] == null) return;
                        synchronized (listeners) {
                            Handler handler = p.args[3] == null ? main : (Handler) p.args[3];
                            p.args[0] = listeners.computeIfAbsent(listener, l -> new Receiver(l, handler));
                        }
                    }

                    @Override protected void afterHookedMethod(MethodHookParam p) {
                        if (!(p.args[0] instanceof Receiver r)) return;
                        synchronized (listeners) {
                            if (Boolean.TRUE.equals(p.getResult())) {
                                Sensor sensor = (Sensor) p.args[1];
                                r.sensors.put(sensor, new Channel(sensor, (int) p.args[2]));
                            } else if (r.sensors.isEmpty()) listeners.remove(r.listener);
                        }
                    }
                });
        findAndHookMethod(manager, "unregisterListenerImpl", SensorEventListener.class, Sensor.class, before(p -> {
            synchronized (listeners) {
                Receiver r = listeners.get(p.args[0]);
                if (r == null) return;
                Sensor sensor = (Sensor) p.args[1];
                r.sensors.entrySet().removeIf(entry -> {
                    if (sensor != null && entry.getKey() != sensor) return false;
                    entry.getValue().removed = true;
                    return true;
                });
                if (r.sensors.isEmpty()) listeners.remove(r.listener);
                p.args[0] = r;
            }
        }));
        findAndHookMethod(manager, "flushImpl", SensorEventListener.class, before(p -> {
            synchronized (listeners) {
                Receiver r = listeners.get(p.args[0]);
                if (r != null) p.args[0] = r;
            }
        }));
    }

    private static final class Receiver extends SensorEventCallback {
        final SensorEventListener listener;
        final Handler handler;
        final Map<Sensor, Channel> sensors = new IdentityHashMap<>();
        volatile float counterBase;

        Receiver(SensorEventListener listener, Handler handler) {
            this.listener = listener;
            this.handler = handler;
        }

        @Override public void onSensorChanged(SensorEvent event) {
            int type = event.sensor.getType();
            if (type == TYPE_STEP_COUNTER && current == null) counterBase = event.values[0];
            if (current == null || !simulated(type)) listener.onSensorChanged(event);
        }
        @Override public void onAccuracyChanged(Sensor sensor, int accuracy) {
            listener.onAccuracyChanged(sensor, accuracy);
        }
        @Override public void onFlushCompleted(Sensor sensor) {
            if (listener instanceof SensorEventListener2 l) l.onFlushCompleted(sensor);
        }
        @Override public void onSensorAdditionalInfo(SensorAdditionalInfo info) {
            if (listener instanceof SensorEventCallback l) l.onSensorAdditionalInfo(info);
        }
    }

    private final class Channel {
        final Sensor sensor;
        final long intervalNs;
        long lastNs;
        int steps = -1;
        volatile boolean removed;
        Channel(Sensor sensor, int delayUs) {
            this.sensor = sensor;
            intervalNs = delayUs * 1000L;
        }

        void send(Receiver r, float[] values, long timeNs) {
            lastNs = timeNs;
            r.handler.post(() -> {
                if (removed || current == null) return;
                try {
                    SensorEvent event = (SensorEvent) eventConstructor.newInstance(sensor,
                            SensorManager.SENSOR_STATUS_ACCURACY_HIGH, timeNs, values);
                    r.listener.onSensorChanged(event);
                } catch (ReflectiveOperationException e) {
                    android.util.Log.e(TAG, "创建传感器事件失败", e);
                }
            });
        }
    }

    void update(ReplayFrame frame) {
        if (frame == null) {
            main.removeCallbacks(tick);
            playing = false;
            synchronized (listeners) {
                for (Receiver r : listeners.values()) for (Channel c : r.sensors.values()) c.steps = -1;
            }
        } else if (!playing) {
            playing = true;
            sample();
        } else deliver(frame, true);
    }

    private void sample() {
        ReplayFrame frame = current;
        if (frame == null) return;
        deliver(frame, false);
        main.postDelayed(tick, 20);
    }

    // Binder 可能连续交付多帧，逐帧结算已到时的步伐，波形仍只在传感器时钟上计算。
    private void deliver(ReplayFrame frame, boolean stepsOnly) {
        long now = SystemClock.elapsedRealtimeNanos();
        StepPlan.Window window = frame.motion().window();
        int steps = window.countAt(now);
        MotionWave wave = null;
        synchronized (listeners) {
            for (Receiver r : listeners.values()) {
                for (Channel c : r.sensors.values()) {
                    int type = c.sensor.getType();
                    if (!simulated(type)) continue;
                    if (type == TYPE_STEP_COUNTER || type == TYPE_STEP_DETECTOR) {
                        if (c.steps < 0) {
                            if (type == TYPE_STEP_COUNTER) c.send(r, new float[]{r.counterBase + steps}, now);
                        } else {
                            for (int i = Math.max(c.steps, window.before()) + 1; i <= steps; i++) {
                                float value = type == TYPE_STEP_COUNTER ? r.counterBase + i : 1;
                                c.send(r, new float[]{value}, window.timeOf(i));
                            }
                        }
                        c.steps = Math.max(c.steps, steps);
                    } else if (!stepsOnly && now - c.lastNs >= c.intervalNs) {
                        if (wave == null) wave = new MotionWave(frame.motion(), now - frame.gps().getElapsedRealtimeNanos());
                        c.send(r, values(type, wave), now);
                    }
                }
            }
        }
    }

    @SuppressWarnings("deprecation")
    private static boolean simulated(int type) {
        return switch (type) {
            case TYPE_STEP_COUNTER, TYPE_STEP_DETECTOR, TYPE_ACCELEROMETER, TYPE_ACCELEROMETER_UNCALIBRATED,
                    TYPE_LINEAR_ACCELERATION, TYPE_GRAVITY, TYPE_GYROSCOPE, TYPE_GYROSCOPE_UNCALIBRATED,
                    TYPE_MAGNETIC_FIELD, TYPE_MAGNETIC_FIELD_UNCALIBRATED, TYPE_ROTATION_VECTOR,
                    TYPE_GEOMAGNETIC_ROTATION_VECTOR, TYPE_GAME_ROTATION_VECTOR, TYPE_ORIENTATION -> true;
            default -> false;
        };
    }

    @SuppressWarnings("deprecation")
    private static float[] values(int type, MotionWave w) {
        return switch (type) {
            case TYPE_ACCELEROMETER -> w.acceleration.clone();
            case TYPE_ACCELEROMETER_UNCALIBRATED -> Arrays.copyOf(w.acceleration, 6);
            case TYPE_LINEAR_ACCELERATION -> w.linear.clone();
            case TYPE_GRAVITY -> w.gravity.clone();
            case TYPE_GYROSCOPE -> w.gyro.clone();
            case TYPE_GYROSCOPE_UNCALIBRATED -> Arrays.copyOf(w.gyro, 6);
            case TYPE_MAGNETIC_FIELD -> w.magnetic.clone();
            case TYPE_MAGNETIC_FIELD_UNCALIBRATED -> Arrays.copyOf(w.magnetic, 6);
            case TYPE_GAME_ROTATION_VECTOR -> Arrays.copyOf(w.rotation, 4);
            case TYPE_ORIENTATION -> new float[]{w.azimuth, w.pitch, 0};
            default -> w.rotation.clone();
        };
    }
}
