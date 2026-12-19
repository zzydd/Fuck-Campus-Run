package cn.zzydd.app.fuck_campus_run;

import android.app.AppOpsManager;
import android.app.AsyncNotedAppOp;
import android.app.SyncNotedAppOp;
import android.os.SystemClock;
import java.io.PrintWriter;

// 调试版只统计本应用的定位访问。异步通知的调用栈属于投递线程，不能据此归因。
final class LocationAudit extends AppOpsManager.OnOpNotedCallback {
    private long fine, coarse, async, amapInSyncStack, lastAccessMs;

    @Override public void onNoted(SyncNotedAppOp op) { note(op.getOp(), false); }
    @Override public void onSelfNoted(SyncNotedAppOp op) { note(op.getOp(), false); }
    @Override public void onAsyncNoted(AsyncNotedAppOp op) { note(op.getOp(), true); }

    private synchronized void note(String operation, boolean asynchronous) {
        if (AppOpsManager.OPSTR_FINE_LOCATION.equals(operation)) fine++;
        else if (AppOpsManager.OPSTR_COARSE_LOCATION.equals(operation)) coarse++;
        else return;
        lastAccessMs = SystemClock.elapsedRealtime();
        if (asynchronous) {
            async++;
            return;
        }
        for (StackTraceElement frame : Thread.currentThread().getStackTrace()) {
            String name = frame.getClassName();
            if (name.startsWith("com.amap.") || name.startsWith("com.autonavi.")) {
                amapInSyncStack++;
                break;
            }
        }
    }

    synchronized void dump(PrintWriter out) {
        out.println("locationAccess scope=appProcess fine=" + fine + " coarse=" + coarse
                + " async=" + async + " amapInSyncStack=" + amapInSyncStack
                + " lastElapsedRealtimeMs=" + lastAccessMs);
    }
}
