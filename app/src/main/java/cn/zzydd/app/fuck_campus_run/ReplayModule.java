package cn.zzydd.app.fuck_campus_run;

import android.app.Application;
import android.content.Context;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.Process;
import android.util.Log;
import de.robv.android.xposed.IXposedHookLoadPackage;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedHelpers;
import de.robv.android.xposed.callbacks.XC_LoadPackage;

//【LSPosed 入口】系统服务与勾选的应用各自接收回放，不加载模拟器自己的进程。
public final class ReplayModule implements IXposedHookLoadPackage {
    static final String TAG = "CampusReplay";
    static volatile ReplayFrame current;
    private ReplayLink.Subscriber link;
    private AmapCallbacks amap;
    private BaiduCallbacks baidu;
    private LocationCallbacks locations;
    private GnssCallbacks gnss;
    private SensorCallbacks sensors;

    @Override public void handleLoadPackage(XC_LoadPackage.LoadPackageParam pkg) {
        if ("android".equals(pkg.packageName) && Process.myUid() == Process.SYSTEM_UID) {
            install("系统框架", () -> FrameworkReplay.install(pkg.classLoader));
            return;
        }
        if (!pkg.isFirstApplication || BuildConfig.APPLICATION_ID.equals(pkg.packageName)
                || !Process.isApplicationUid(Process.myUid())) return;
        XposedHelpers.findAndHookMethod(Application.class, "attach", Context.class, new XC_MethodHook() {
            @Override protected void afterHookedMethod(MethodHookParam param) {
                Application app = (Application) param.thisObject;
                if (pkg.packageName.equals(app.getPackageName()) && link == null) install(app);
            }
        });
    }

    private void install(Application app) {
        Handler main = new Handler(Looper.getMainLooper());
        link = new ReplayLink.Subscriber(app, false, this::update, Looper.getMainLooper());
        ClassLoader loader = app.getClassLoader();
        amap = new AmapCallbacks(main, () -> link.delivered(ReplayLink.AMAP));
        baidu = new BaiduCallbacks(main, () -> link.delivered(ReplayLink.BAIDU));
        locations = new LocationCallbacks(() -> link.delivered(ReplayLink.ANDROID));
        gnss = new GnssCallbacks();
        sensors = new SensorCallbacks(main);
        install("高德定位", () -> amap.install(loader));
        install("百度定位", () -> baidu.install(loader));
        install("系统定位", locations::install);
        install("卫星状态", gnss::install);
        install("运动传感器", sensors::install);
        install("无线环境", RadioCallbacks::install);
        Log.i(TAG, "已加载到 " + Application.getProcessName());
    }

    private static void install(String name, Runnable hook) {
        try {
            hook.run();
        } catch (LinkageError | RuntimeException e) {
            Log.e(TAG, name + "接口加载失败", e);
        }
    }

    private void update(Bundle data) {
        ReplayFrame frame = data == null ? null : ReplayFrame.decode(data);
        current = frame;
        sensors.update(frame);
        gnss.update(frame);
        locations.update(frame);
        amap.update(frame);
        baidu.update(frame);
    }

    interface Action { void run(XC_MethodHook.MethodHookParam param) throws Throwable; }

    static XC_MethodHook before(Action action) {
        return new XC_MethodHook() {
            @Override protected void beforeHookedMethod(MethodHookParam param) throws Throwable {
                action.run(param);
            }
        };
    }

    static XC_MethodHook after(Action action) {
        return new XC_MethodHook() {
            @Override protected void afterHookedMethod(MethodHookParam param) throws Throwable {
                if (!param.hasThrowable()) action.run(param);
            }
        };
    }
}
