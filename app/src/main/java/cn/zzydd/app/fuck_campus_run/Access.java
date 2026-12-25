package cn.zzydd.app.fuck_campus_run;

import android.Manifest;
import android.app.Activity;
import android.app.AppOpsManager;
import android.content.ActivityNotFoundException;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.location.LocationManager;
import android.net.Uri;
import android.os.Build;
import android.os.PowerManager;
import android.os.Process;
import android.provider.Settings;
import android.widget.Toast;

enum Access {
    LOCATION("精确位置", "用于录入 GPS 轨迹和读取测试位置"),
    DEVICE("系统定位", "开启设备的位置服务"),
    OVERLAY("悬浮窗", "在其他页面上控制回放"),
    MOCK("模拟定位", "在开发者选项中选择本应用"),
    NOTICE("通知", "可选，用于显示进行中的任务"),
    BATTERY("电池优化", "可选，允许本应用在后台不受限制地运行"),
    INSTALL("安装应用", "可选，用于安装本应用下载的更新包");

    final String title, explanation;
    Access(String title, String explanation) { this.title = title; this.explanation = explanation; }

    boolean granted(Context c) {
        return switch (this) {
            case LOCATION -> c.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED;
            case DEVICE -> c.getSystemService(LocationManager.class).isLocationEnabled();
            case OVERLAY -> Settings.canDrawOverlays(c);
            case MOCK -> c.getSystemService(AppOpsManager.class).checkOpNoThrow(
                    AppOpsManager.OPSTR_MOCK_LOCATION, Process.myUid(), c.getPackageName()) == AppOpsManager.MODE_ALLOWED;
            case NOTICE -> c.getSystemService(android.app.NotificationManager.class).areNotificationsEnabled();
            case BATTERY -> c.getSystemService(PowerManager.class).isIgnoringBatteryOptimizations(c.getPackageName());
            case INSTALL -> {
                try {
                    yield c.getPackageManager().canRequestPackageInstalls();
                } catch (SecurityException denied) {
                    yield false;
                }
            }
        };
    }

    static Access firstMissing(Context c, boolean playback) {
        boolean root = playback && ((RunApp)c.getApplicationContext()).rootMode();
        for (Access a : values()) {
            if (a == MOCK && root) continue;
            if ((a == LOCATION || a == DEVICE || playback && (a == OVERLAY || a == MOCK)) && !a.granted(c)) return a;
        }
        return null;
    }

    private int requestCode() { return 40 + ordinal(); }

    static Access fromRequest(int code) {
        for (Access item : values()) if (item.requestCode() == code) return item;
        return null;
    }

    String runtimePermission() {
        return switch (this) {
            case LOCATION -> Manifest.permission.ACCESS_FINE_LOCATION;
            case NOTICE -> Manifest.permission.POST_NOTIFICATIONS;
            default -> null;
        };
    }

    boolean requestRuntime(Activity a) {
        String permission = runtimePermission();
        if (permission == null || a.checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED) return false;
        String[] requested = this == LOCATION
                ? new String[]{Manifest.permission.ACCESS_COARSE_LOCATION, permission}
                : new String[]{permission};
        a.requestPermissions(requested, requestCode());
        return true;
    }

    String settingsTitle() {
        return switch (this) {
            case OVERLAY -> "需要悬浮窗权限";
            case MOCK -> "设置模拟位置应用";
            case BATTERY -> "允许后台活动";
            case INSTALL -> "允许安装应用";
            default -> "开启" + title;
        };
    }

    String settingsInstructions(Context context) {
        return switch (this) {
            case OVERLAY -> "程序需要悬浮窗权限才能运行，点击确定后将转跳对应设置页面，请手动开启本程序的悬浮窗权限";
            case MOCK -> "1：开启手机「开发者选项」\n2：点击「选择模拟位置信息应用」\n3：选中「" + context.getString(R.string.app_name) + "」\n4：返回本APP主界面";
            case DEVICE -> "轨迹录入和回放需要系统定位服务。请在系统设置中打开「使用位置信息」后返回。";
            case LOCATION -> "请在本应用的系统权限设置中允许位置信息，并开启「使用精确位置」后返回。";
            case NOTICE -> "请在本应用的系统通知设置中开启「允许通知」后返回。";
            case INSTALL -> "允许本APP安装应用，以便用于自动更新。\n若系统提示风险，请阅读说明后同意即可。";
            case BATTERY -> "若不开启，切换到其他应用时省电策略可能冻结进程导致模拟和录入中断。"
                    + "转到设置页后请关闭「电池优化」或选择「无限制」";
        };
    }

    static Intent installSettings(Context context) {
        return new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                Uri.fromParts("package", context.getPackageName(), null));
    }

    boolean openSettings(Activity a) {
        String pkg = a.getPackageName();
        Uri uri = Uri.fromParts("package", pkg, null);
        if (this == BATTERY) {
            if ("Xiaomi".equalsIgnoreCase(Build.MANUFACTURER) &&
                    tryOpen(a, new Intent("miui.intent.action.HIDDEN_APPS_CONFIG_ACTIVITY")
                            .setClassName("com.miui.powerkeeper", "com.miui.powerkeeper.ui.HiddenAppsConfigActivity")
                            .putExtra("package_name", pkg).putExtra("package_label", a.getString(R.string.app_name)))) {
                return true;
            }
            // 部分 ROM 没有单应用耗电页，改由系统的电池优化列表或应用详情进入。
            if (tryOpen(a, new Intent("android.settings.VIEW_ADVANCED_POWER_USAGE_DETAIL", uri))
                    || tryOpen(a, new Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))) return true;
        }
        Intent intent = switch (this) {
            case OVERLAY -> new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, uri);
            case INSTALL -> installSettings(a);
            case DEVICE -> new Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS);
            case MOCK -> new Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS);
            case NOTICE -> new Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, pkg);
            case LOCATION, BATTERY -> new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, uri);
        };
        if (tryOpen(a, intent)) return true;
        Toast.makeText(a, "请在系统设置中查看「" + title + "」", Toast.LENGTH_LONG).show();
        return tryOpen(a, new Intent(Settings.ACTION_SETTINGS));
    }

    private static boolean tryOpen(Activity a, Intent intent) {
        try {
            a.startActivity(intent);
            return true;
        } catch (ActivityNotFoundException | SecurityException e) {
            return false;
        }
    }
}
