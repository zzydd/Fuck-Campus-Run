package cn.zzydd.app.fuck_campus_run;

import android.location.Location;
import android.os.Handler;
import android.util.Log;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.Map;
import java.util.WeakHashMap;
import static com.amap.api.location.AMapLocation.GPS_ACCURACY_BAD;
import static com.amap.api.location.AMapLocation.GPS_ACCURACY_GOOD;
import static com.amap.api.location.AMapLocationQualityReport.GPS_STATUS_OK;
import static cn.zzydd.app.fuck_campus_run.ReplayModule.*;
import static de.robv.android.xposed.XposedHelpers.*;

final class AmapCallbacks {
    private final Handler main;
    private final Runnable delivered;
    private final Map<Object, Client> clients = new WeakHashMap<>();
    private Class<?> listenerType, locationType, reportType;

    AmapCallbacks(Handler main, Runnable delivered) {
        this.main = main;
        this.delivered = delivered;
    }

    private static final class Client {
        final Map<Object, Object> listeners = new IdentityHashMap<>();
        boolean active, once, offset = true;
        long lastMs = -1;
    }

    private Client client(Object key) {
        return clients.computeIfAbsent(key, ignored -> new Client());
    }

    void install(ClassLoader loader) {
        String prefix = "com.amap.api.location.AMapLocation";
        Class<?> type = findClassIfExists(prefix + "Client", loader);
        if (type == null) return;
        listenerType = findClass(prefix + "Listener", loader);
        locationType = findClass(prefix, loader);
        reportType = findClass(prefix + "QualityReport", loader);
        findAndHookMethod(type, "setLocationListener", listenerType, before(p -> {
            if (p.args[0] == null) return;
            synchronized (clients) {
                Client c = client(p.thisObject);
                p.args[0] = c.listeners.computeIfAbsent(p.args[0], this::wrap);
            }
        }));
        findAndHookMethod(type, "unRegisterLocationListener", listenerType, before(p -> {
            synchronized (clients) {
                Object wrapper = client(p.thisObject).listeners.remove(p.args[0]);
                if (wrapper != null) p.args[0] = wrapper;
            }
        }));
        findAndHookMethod(type, "setLocationOption", findClass(prefix + "ClientOption", loader), after(p -> {
            Object option = p.args[0];
            if (option == null) return;
            synchronized (clients) {
                Client c = client(p.thisObject);
                c.offset = (boolean) callMethod(option, "isOffset");
                c.once = (boolean) callMethod(option, "isOnceLocation")
                        || (boolean) callMethod(option, "isOnceLocationLatest");
            }
        }));
        findAndHookMethod(type, "startLocation", after(p -> {
            synchronized (clients) {
                Client c = client(p.thisObject);
                c.active = true;
                c.lastMs = -1;
            }
            if (current != null) main.post(() -> update(current));
        }));
        findAndHookMethod(type, "stopLocation", before(p -> {
            synchronized (clients) { client(p.thisObject).active = false; }
        }));
        findAndHookMethod(type, "onDestroy", before(p -> {
            synchronized (clients) { clients.remove(p.thisObject); }
        }));
        findAndHookMethod(type, "getLastKnownLocation", before(p -> {
            ReplayFrame frame = current;
            if (frame == null) return;
            synchronized (clients) { p.setResult(location(frame, client(p.thisObject).offset)); }
            delivered.run();
        }));
    }

    // 保留 SDK 的注册和注销关系，停止回放后同一个监听器即可继续接收实际结果。
    private Object wrap(Object listener) {
        return Proxy.newProxyInstance(listenerType.getClassLoader(), new Class<?>[]{listenerType},
                (proxy, method, args) -> {
                    switch (method.getName()) {
                        case "equals": return proxy == args[0];
                        case "hashCode": return System.identityHashCode(proxy);
                        case "onLocationChanged": if (current != null) return null;
                    }
                    try {
                        return method.invoke(listener, args);
                    } catch (InvocationTargetException e) { throw e.getCause(); }
                });
    }

    private Location location(ReplayFrame frame, boolean offset) {
        Location gps = frame.gps();
        Location result = (Location) newInstance(locationType, "gps");
        result.set(gps);
        result.setLatitude(offset ? frame.mapLat() : gps.getLatitude());
        result.setLongitude(offset ? frame.mapLon() : gps.getLongitude());
        result.setAccuracy(gps.getAccuracy());
        result.setSpeed(gps.getSpeed());
        if (gps.hasBearing()) result.setBearing(gps.getBearing());
        if (gps.hasAltitude()) result.setAltitude(gps.getAltitude());
        callMethod(result, "setLocationType", 1);
        // 高德的信号等级、卫星数和质量报告独立于 Location 的水平精度。
        int used = frame.environment().used();
        frame.environment().addGpsExtras(result);
        callMethod(result, "setSatellites", used);
        boolean strong = GnssCallbacks.strongSignal(gps.getElapsedRealtimeMillis(), frame.environment());
        callMethod(result, "setGpsAccuracyStatus", strong ? GPS_ACCURACY_GOOD : GPS_ACCURACY_BAD);
        Object report = newInstance(reportType);
        callMethod(report, "setGpsStatus", GPS_STATUS_OK);
        callMethod(report, "setGPSSatellites", used);
        callMethod(result, "setLocationQualityReport", report);
        callMethod(result, "setCoordType", offset ? "GCJ02" : "WGS84");
        callMethod(result, "setOffset", offset);
        return result;
    }

    private record Delivery(Object listener, boolean offset) {}

    void update(ReplayFrame frame) {
        ArrayList<Delivery> pending = new ArrayList<>();
        synchronized (clients) {
            for (Client c : clients.values()) {
                if (frame == null) { c.lastMs = -1; continue; }
                if (!c.active || c.listeners.isEmpty()) continue;
                long now = frame.gps().getElapsedRealtimeMillis();
                // 定位间隔由模板时间轴决定，启动监听和新帧同时到达时只发一次。
                if (now <= c.lastMs) continue;
                c.lastMs = now;
                if (c.once) c.active = false;
                for (Object listener : c.listeners.keySet()) pending.add(new Delivery(listener, c.offset));
            }
        }
        for (Delivery d : pending) {
            try {
                callMethod(d.listener(), "onLocationChanged", location(frame, d.offset()));
                delivered.run();
            } catch (LinkageError | RuntimeException | InvocationTargetError e) {
                Log.e(TAG, "高德定位回调失败", e);
            }
        }
    }
}
