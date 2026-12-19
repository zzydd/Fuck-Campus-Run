package cn.zzydd.app.fuck_campus_run;

import android.location.Location;
import android.os.Handler;
import android.util.Log;
import java.lang.reflect.Method;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.WeakHashMap;
import de.robv.android.xposed.XposedBridge;
import static cn.zzydd.app.fuck_campus_run.ReplayModule.*;
import static de.robv.android.xposed.XposedHelpers.*;

// 百度同时提供接口和抽象类监听器，保留 SDK 的原始注册关系，只在回放期间替换回调。
final class BaiduCallbacks {
    private final Handler main;
    private final Runnable delivered;
    private final Map<Object, Client> clients = new WeakHashMap<>();
    private final Set<Method> hooked = new HashSet<>();
    private Class<?> clientType, locationType;

    BaiduCallbacks(Handler main, Runnable delivered) {
        this.main = main;
        this.delivered = delivered;
    }

    private static final class Client {
        final Map<Object, Method> listeners = new IdentityHashMap<>();
        String coord = "gcj02";
        boolean active, once, configured;
        long lastMs = -1;

        void options(Object option) {
            if (option == null) return;
            coord = (String) callMethod(option, "getCoorType");
            once = (int) callMethod(option, "getScanSpan") == 0 || (boolean) callMethod(option, "isOnceLocation");
            configured = true;
        }
    }

    private Client client(Object owner) {
        return clients.computeIfAbsent(owner, ignored -> new Client());
    }

    void install(ClassLoader loader) {
        String prefix = "com.baidu.location.";
        clientType = findClassIfExists(prefix + "LocationClient", loader);
        if (clientType == null) return;
        locationType = findClass(prefix + "BDLocation", loader);
        for (String name : new String[]{"BDAbstractLocationListener", "BDLocationListener"}) {
            Class<?> listener = findClassIfExists(prefix + name, loader);
            if (listener == null) continue;
            findAndHookMethod(clientType, "registerLocationListener", listener,
                    after(p -> register(p.thisObject, p.args[0])));
            findAndHookMethod(clientType, "unRegisterLocationListener", listener, after(p -> {
                synchronized (clients) { client(p.thisObject).listeners.remove(p.args[0]); }
            }));
        }
        findAndHookMethod(clientType, "setLocOption", findClass(prefix + "LocationClientOption", loader), after(p -> {
            synchronized (clients) { client(p.thisObject).options(p.args[0]); }
        }));
        for (String name : new String[]{"start", "restart"}) {
            findAndHookMethod(clientType, name, after(p -> begin(p.thisObject)));
        }
        findAndHookMethod(clientType, "requestLocation", after(p -> {
            if (Integer.valueOf(0).equals(p.getResult())) begin(p.thisObject);
        }));
        findAndHookMethod(clientType, "stop", before(p -> {
            synchronized (clients) { client(p.thisObject).active = false; }
        }));
        findAndHookMethod(clientType, "getLastKnownLocation", before(p -> {
            ReplayFrame frame = current;
            if (frame == null) return;
            String coord;
            synchronized (clients) { coord = configured(p.thisObject).coord; }
            p.setResult(location(frame, coord));
            delivered.run();
        }));
    }

    private Client configured(Object owner) {
        Client c = client(owner);
        if (!c.configured) c.options(callMethod(owner, "getLocOption"));
        return c;
    }

    private void begin(Object owner) {
        synchronized (clients) {
            Client c = configured(owner);
            c.active = true;
            c.lastMs = -1;
        }
        if (current != null) main.post(() -> update(current));
    }

    private void register(Object owner, Object listener) throws NoSuchMethodException {
        Method method = listener.getClass().getMethod("onReceiveLocation", locationType);
        method.setAccessible(true);
        synchronized (clients) {
            if (!hooked.contains(method)) {
                XposedBridge.hookMethod(method, before(p -> {
                    if (current == null) return;
                    synchronized (clients) {
                        for (Client c : clients.values()) {
                            if (c.listeners.containsKey(p.thisObject)) {
                                p.setResult(null);
                                return;
                            }
                        }
                    }
                }));
                hooked.add(method);
            }
            client(owner).listeners.put(listener, method);
        }
    }

    private Object location(ReplayFrame frame, String coord) {
        Location gps = frame.gps();
        boolean wgs = "wgs84".equals(coord) ||
                (frame.mapLat() == gps.getLatitude() && frame.mapLon() == gps.getLongitude());
        Object result = newInstance(locationType);
        callMethod(result, "setLatitude", wgs ? gps.getLatitude() : frame.mapLat());
        callMethod(result, "setLongitude", wgs ? gps.getLongitude() : frame.mapLon());
        if (!wgs && ("bd09ll".equals(coord) || "bd09".equals(coord) || "bd09mc".equals(coord))) {
            String conversion = "bd09ll".equals(coord) ? "bd09ll" : "bd09";
            result = callStaticMethod(clientType, "getBDLocationInCoorType", result, conversion);
        }
        callMethod(result, "setCoorType", wgs ? "wgs84" : coord);
        callMethod(result, "setLocType", 61);
        callMethod(result, "setRadius", gps.getAccuracy());
        callMethod(result, "setSpeed", gps.getSpeed() * 3.6f); // 百度使用 km/h
        callMethod(result, "setDirection", gps.getBearing());
        if (gps.hasAltitude()) callMethod(result, "setAltitude", gps.getAltitude());
        callMethod(result, "setTime", new SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.ROOT)
                .format(new Date(gps.getTime())));
        callMethod(result, "setTimeStamp", gps.getTime());
        callMethod(result, "setSatelliteNumber", frame.environment().used());
        callMethod(result, "setGpsAccuracyStatus",
                GnssCallbacks.strongSignal(gps.getElapsedRealtimeMillis(), frame.environment()) ? 1 : 3);
        return result;
    }

    private record Delivery(Object listener, Method method, String coord) {}

    void update(ReplayFrame frame) {
        ArrayList<Delivery> pending = new ArrayList<>();
        synchronized (clients) {
            for (Client c : clients.values()) {
                if (frame == null) { c.lastMs = -1; continue; }
                long time = frame.gps().getElapsedRealtimeMillis();
                if (!c.active || c.listeners.isEmpty() || time <= c.lastMs) continue;
                c.lastMs = time;
                if (c.once) c.active = false;
                c.listeners.forEach((listener, method) -> pending.add(new Delivery(listener, method, c.coord)));
            }
        }
        for (Delivery d : pending) {
            try {
                Object result = location(frame, d.coord());
                XposedBridge.invokeOriginalMethod(d.method(), d.listener(), new Object[]{result});
                delivered.run();
            } catch (ReflectiveOperationException | RuntimeException | LinkageError | InvocationTargetError e) {
                Log.e(TAG, "百度定位回调失败", e);
            }
        }
    }
}
