package cn.zzydd.app.fuck_campus_run;

import android.location.Location;
import android.location.LocationListener;
import android.location.LocationManager;
import android.location.LocationRequest;
import android.os.CancellationSignal;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Executor;
import java.util.function.Consumer;
import static cn.zzydd.app.fuck_campus_run.ReplayModule.*;
import static de.robv.android.xposed.XposedHelpers.findAndHookMethod;

final class LocationCallbacks {
    private final Map<LocationListener, Receiver> receivers = new IdentityHashMap<>();
    private final Runnable delivered;

    LocationCallbacks(Runnable delivered) { this.delivered = delivered; }

    private static final class Receiver implements LocationListener {
        final LocationListener original;
        final Map<String, Request> requests = new HashMap<>();

        Receiver(LocationListener listener) { original = listener; }
        @Override public void onLocationChanged(Location fix) {
            if (current == null) original.onLocationChanged(fix);
        }
        @Override public void onLocationChanged(List<Location> fixes) {
            if (current == null) original.onLocationChanged(fixes);
        }
        @Override public void onProviderEnabled(String provider) { original.onProviderEnabled(provider); }
        @Override public void onProviderDisabled(String provider) { original.onProviderDisabled(provider); }
        @Override public void onFlushComplete(int code) { original.onFlushComplete(code); }
    }

    private static final class Request {
        final String provider;
        final Executor executor;
        final LocationListener listener;
        final long interval;
        final float distance;
        final long until;
        int remaining;
        Location previous;
        volatile boolean removed;

        Request(String provider, LocationRequest request, Executor executor, LocationListener listener) {
            this.provider = provider;
            this.executor = executor;
            this.listener = listener;
            interval = request.getIntervalMillis() == LocationRequest.PASSIVE_INTERVAL
                    ? request.getMinUpdateIntervalMillis() : request.getIntervalMillis();
            distance = request.getMinUpdateDistanceMeters();
            remaining = request.getMaxUpdates();
            long duration = request.getDurationMillis();
            until = duration == Long.MAX_VALUE ? duration : android.os.SystemClock.elapsedRealtime() + duration;
        }

        void update(ReplayFrame frame, Runnable delivered) {
            if (frame == null) { previous = null; return; }
            long now = frame.gps().getElapsedRealtimeMillis();
            if (removed || remaining == 0 || now >= until) return;
            if (previous != null && now - previous.getElapsedRealtimeMillis() < Math.max(1, interval)) return;
            Location fix = frame.location(provider);
            if (previous != null && distance > 0 && previous.distanceTo(fix) < distance) return;
            previous = fix;
            remaining--;
            executor.execute(() -> {
                if (!removed && current != null) {
                    listener.onLocationChanged(new Location(fix));
                    delivered.run();
                }
            });
        }
    }

    @SuppressWarnings("unchecked")
    void install() {
        findAndHookMethod(LocationManager.class, "getLastKnownLocation", String.class, before(p -> {
            ReplayFrame frame = current;
            if (frame != null) {
                p.setResult(frame.location((String) p.args[0]));
                delivered.run();
            }
        }));
        findAndHookMethod(LocationManager.class, "getCurrentLocation", String.class, LocationRequest.class,
                CancellationSignal.class, Executor.class, Consumer.class, before(p -> {
                    ReplayFrame frame = current;
                    if (frame == null) return;
                    CancellationSignal cancel = (CancellationSignal) p.args[2];
                    Consumer<Location> consumer = (Consumer<Location>) p.args[4];
                    Location fix = frame.location((String) p.args[0]);
                    ((Executor) p.args[3]).execute(() -> {
                        if (current != null && (cancel == null || !cancel.isCanceled())) {
                            consumer.accept(fix);
                            delivered.run();
                        }
                    });
                    p.setResult(null);
                }));
        // Android 13 的监听器重载最终汇入此方法。一个原始监听器只对应一个系统注册对象。
        findAndHookMethod(LocationManager.class, "requestLocationUpdates", String.class, LocationRequest.class,
                Executor.class, LocationListener.class, new de.robv.android.xposed.XC_MethodHook() {
                    @Override protected void beforeHookedMethod(MethodHookParam p) {
                        LocationListener listener = (LocationListener) p.args[3];
                        if (listener == null) return;
                        synchronized (receivers) {
                            p.args[3] = receivers.computeIfAbsent(listener, Receiver::new);
                        }
                    }

                    @Override protected void afterHookedMethod(MethodHookParam p) {
                        if (!(p.args[3] instanceof Receiver r)) return;
                        synchronized (receivers) {
                            if (p.hasThrowable()) {
                                if (r.requests.isEmpty()) receivers.remove(r.original);
                                return;
                            }
                            String name = (String) p.args[0];
                            Request request = new Request(name, (LocationRequest) p.args[1],
                                    (Executor) p.args[2], r.original);
                            Request old = r.requests.put(name, request);
                            if (old != null) old.removed = true;
                        }
                    }
                });
        findAndHookMethod(LocationManager.class, "removeUpdates", LocationListener.class, before(p -> {
            synchronized (receivers) {
                Receiver r = receivers.remove(p.args[0]);
                if (r == null) return;
                for (Request request : r.requests.values()) request.removed = true;
                p.args[0] = r;
            }
        }));
    }

    void update(ReplayFrame frame) {
        ArrayList<Request> pending = new ArrayList<>();
        synchronized (receivers) {
            for (Receiver r : receivers.values()) pending.addAll(r.requests.values());
        }
        for (Request request : pending) request.update(frame, delivered);
    }
}
