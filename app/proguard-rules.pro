# 高德地图、定位和搜索共用同一个 JAR，保留 JNI 与反射访问的类和成员。
-keep class com.amap.** { *; }
-keep class com.autonavi.** { *; }

# 当前高德 SDK 引用了这两个未随包提供的可选类。
-dontwarn com.amap.ams.gnss.GnssSoftLocator
-dontwarn net.jafama.FastMath

# LSPosed 按 assets/xposed_init 中的完整类名实例化模块。
-keep class cn.zzydd.app.fuck_campus_run.ReplayModule {
    public <init>();
    public void handleLoadPackage(de.robv.android.xposed.callbacks.XC_LoadPackage$LoadPackageParam);
}

# Xposed API 由框架提供，回调方法必须保留原签名。
-keepclassmembers class * extends de.robv.android.xposed.XC_MethodHook {
    protected void beforeHookedMethod(de.robv.android.xposed.XC_MethodHook$MethodHookParam);
    protected void afterHookedMethod(de.robv.android.xposed.XC_MethodHook$MethodHookParam);
}
