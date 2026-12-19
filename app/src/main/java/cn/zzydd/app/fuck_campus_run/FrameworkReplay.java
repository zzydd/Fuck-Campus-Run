package cn.zzydd.app.fuck_campus_run;

import android.content.Context;
import android.location.GnssStatus;
import android.location.LocationManager;
import android.os.Bundle;
import android.os.HandlerThread;
import android.util.Log;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import de.robv.android.xposed.XposedBridge;
import static cn.zzydd.app.fuck_campus_run.ReplayModule.TAG;
import static de.robv.android.xposed.XposedHelpers.*;

//【系统服务层】只在 LocationManagerService 完成提供器初始化后接入，启动系统不依赖模拟器。
final class FrameworkReplay {
    private static final String PACKAGE = "com.android.server.location.";
    private final Object service;
    private final Context context;
    private final ClassLoader loader;
    private final List<Provider> owned = new ArrayList<>();
    private final ReplayLink.Subscriber link;
    private SatelliteFeed satellites;
    private boolean failed;

    static void install(ClassLoader loader) {
        findAndHookMethod(PACKAGE + "LocationManagerService", loader, "onSystemThirdPartyAppsCanStart",
                ReplayModule.after(p -> new FrameworkReplay(p.thisObject, loader)));
    }

    private FrameworkReplay(Object service, ClassLoader loader) {
        this.service = service;
        this.loader = loader;
        context = (Context) getObjectField(service, "mContext");
        HandlerThread worker = new HandlerThread("CampusReplay");
        worker.start();
        link = new ReplayLink.Subscriber(context, true, this::update, worker.getLooper());
        Log.i(TAG, "系统定位服务已就绪");
    }

    private record Provider(String name, Object manager, Object wrapper, Object mock, Object lock) {
        boolean isOwner() { return callMethod(wrapper, "getProvider") == mock; }
        void publish(ReplayFrame frame) {
            synchronized (lock) {
                if (!isOwner()) throw new IllegalStateException(name + " 已被其他提供器接管");
                callMethod(manager, "setMockProviderLocation", frame.location(name));
            }
        }
        void release() {
            synchronized (lock) {
                if (isOwner()) callMethod(manager, "setMockProvider", new Class<?>[]{mock.getClass()}, (Object) null);
            }
        }
    }

    private void begin() {
        Class<?> mockClass = findClass(PACKAGE + "provider.MockLocationProvider", loader);
        Class<?> caller = findClass("android.location.util.identity.CallerIdentity", loader);
        Object identity = callStaticMethod(caller, "fromContext", context);
        for (String name : List.of(LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER,
                LocationManager.FUSED_PROVIDER)) {
            Object manager = callMethod(service, "getLocationProviderManager", name);
            if (manager == null) {
                if (LocationManager.GPS_PROVIDER.equals(name)) throw new IllegalStateException("设备没有 GPS 提供器");
                continue;
            }
            Object lock = getObjectField(manager, "mLock");
            synchronized (lock) {
                Object wrapper = getObjectField(manager, "mProvider");
                if ((boolean) callMethod(wrapper, "isMock")) throw new IllegalStateException(name + " 已在测试中");
                Object properties = callMethod(manager, "getProperties");
                Object mock = newInstance(mockClass, properties, identity, Collections.emptySet());
                callMethod(mock, "setProviderAllowed", true);
                owned.add(new Provider(name, manager, wrapper, mock, lock));
                callMethod(manager, "setMockProvider", mock);
            }
        }
        Object gnss = getObjectField(service, "mGnssManagerService");
        if (gnss != null) {
            if (satellites == null) satellites = new SatelliteFeed(getObjectField(gnss, "mGnssStatusProvider"));
            satellites.start();
        }
    }

    private void update(Bundle data) {
        // system_server 中的模块异常只结束这次系统回放，不能影响系统服务线程。
        if (data == null) {
            release();
            failed = false;
            return;
        }
        if (failed) return;
        try {
            ReplayFrame frame = ReplayFrame.decode(data);
            if (owned.isEmpty()) begin();
            for (Provider provider : owned) provider.publish(frame);
            if (satellites != null) satellites.publish(frame);
            link.delivered(ReplayLink.FRAMEWORK);
        } catch (Throwable error) {
            failed = true;
            release();
            Log.e(TAG, "系统定位回放中断", error);
            link.delivered(ReplayLink.FAILURE);
        }
    }

    private void release() {
        if (satellites != null) satellites.stop();
        for (int i = owned.size() - 1; i >= 0; i--) {
            Provider provider = owned.get(i);
            try {
                provider.release();
            } catch (Throwable error) {
                Log.e(TAG, "恢复系统提供器失败 " + provider.name, error);
            }
        }
        owned.clear();
    }

    // 由原 GNSS 服务分发卫星快照，沿用其订阅列表和位置权限检查。
    private static final class SatelliteFeed {
        private final Object provider;
        private final Method session, firstFix, report;
        private volatile boolean active;
        private long lastMs = -1;

        SatelliteFeed(Object provider) {
            this.provider = provider;
            session = intercept("onReportStatus", int.class);
            firstFix = intercept("onReportFirstFix", int.class);
            report = intercept("onReportSvStatus", GnssStatus.class);
        }

        private Method intercept(String name, Class<?> type) {
            Method method = findMethodExact(provider.getClass(), name, type);
            XposedBridge.hookMethod(method, ReplayModule.before(p -> {
                if (active && p.thisObject == provider) p.setResult(null);
            }));
            return method;
        }

        void start() {
            active = true;
            lastMs = -1;
        }

        void publish(ReplayFrame frame) throws Throwable {
            long now = frame.gps().getElapsedRealtimeMillis();
            if (lastMs < 0) {
                XposedBridge.invokeOriginalMethod(session, provider, new Object[]{1});
                XposedBridge.invokeOriginalMethod(firstFix, provider, new Object[]{0});
            } else if (now - lastMs < 1000) return;
            XposedBridge.invokeOriginalMethod(report, provider, new Object[]{GnssCallbacks.sky(now, frame.environment())});
            lastMs = now;
        }

        void stop() {
            if (!active) return;
            active = false;
            try {
                XposedBridge.invokeOriginalMethod(session, provider, new Object[]{2});
            } catch (Throwable error) {
                Log.e(TAG, "结束 GNSS 回放失败", error);
            }
        }
    }
}
