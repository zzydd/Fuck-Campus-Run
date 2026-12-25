package cn.zzydd.app.fuck_campus_run;

import android.content.Context;
import android.location.Location;
import android.util.Log;
import android.widget.Toast;

// 每个融合定位服务依次处理开启、发布和关闭。服务忙时只缓冲最新的一帧。
abstract class FusedReplay {
    interface Completion { void finish(boolean success, Exception error); }

    final Context context;
    private final String name, statusKey, tag;
    private boolean requested, active, pending, closing;
    private Location latest;
    private Runnable firstResult;
    private boolean firstRejected;
    private Runnable stopFinished;
    private long lastSentMs;
    private String error;

    FusedReplay(Context context, String name, String statusKey, String tag) {
        this.context = context;
        this.name = name;
        this.statusKey = statusKey;
        this.tag = tag;
    }

    abstract boolean available();
    abstract void setMockMode(boolean enable, Completion done);
    abstract void setMockLocation(Location point, Completion done);

    boolean start(Location first, Runnable onFirstResult) {
        lastSentMs = 0;
        error = null;
        firstRejected = false;
        if (!available()) {
            error = "unavailable";
            return false;
        }
        latest = new Location(first);
        firstResult = onFirstResult;
        requested = true;
        dispatch();
        return true;
    }

    boolean awaitingFirstWrite() { return firstResult != null; }
    boolean rejectedFirstWrite() { return firstRejected; }

    void publish(Location point) {
        if (!requested || awaitingFirstWrite()) return;
        latest = new Location(point);
        dispatch();
    }

    void stop() {
        stop(null);
    }

    void stop(Runnable finished) {
        if (finished != null) stopFinished = finished;
        requested = false;
        firstResult = null;
        latest = null;
        closing = active || pending;
        dispatch();
    }

    private void finishStop() {
        Runnable finished = stopFinished;
        stopFinished = null;
        if (finished != null) finished.run();
    }

    private void finishFirst() {
        Runnable callback = firstResult;
        firstResult = null;
        if (callback != null) callback.run();
    }

    // 关闭必须等在途的开启或写入完成。快速重启时也先撤销上一轮测试模式。
    private void dispatch() {
        if (pending) return;
        if (!active) {
            closing = false;
            finishStop();
        }
        boolean enable = requested && !closing;
        if (enable != active) {
            pending = true;
            Completion done = (success, cause) -> {
                pending = false;
                if (!success) {
                    // 旧会话在开启期间已停止，保留刚启动的新会话及其首帧。
                    if (enable && closing) {
                        closing = false;
                        dispatch();
                        return;
                    }
                    closing = !enable;
                    fail(name + (enable ? "测试定位开启失败" : "测试定位关闭失败"), cause);
                    if (!enable) finishStop();
                    return;
                }
                active = enable;
                Log.i(tag, (enable ? "已开启 " : "已关闭 ") + name + " 测试定位");
                dispatch();
            };
            try { setMockMode(enable, done); }
            catch (RuntimeException e) { done.finish(false, e); }
        } else if (active && latest != null) {
            Location point = latest;
            latest = null;
            pending = true;
            Completion done = (success, cause) -> {
                pending = false;
                if (!closing) {
                    if (success) {
                        lastSentMs = point.getElapsedRealtimeMillis();
                        finishFirst();
                    } else fail(name + "测试位置发布失败", cause);
                }
                dispatch();
            };
            try { setMockLocation(point, done); }
            catch (RuntimeException e) { done.finish(false, e); }
        }
    }

    private void fail(String reason, Exception cause) {
        requested = false;
        latest = null;
        if (firstResult != null) {
            firstRejected = true;
            reason += "，已停止模拟";
        }
        error = reason;
        finishFirst();
        Log.w(tag, reason, cause);
        Toast.makeText(context, reason, Toast.LENGTH_LONG).show();
    }

    String status() {
        String state = error != null ? error : closing ? "stopping" : active ? "active" : requested ? "starting" : "off";
        return statusKey + "=" + state + " lastSentMs=" + lastSentMs;
    }
}
