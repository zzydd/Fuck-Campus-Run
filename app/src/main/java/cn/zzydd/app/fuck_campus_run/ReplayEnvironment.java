package cn.zzydd.app.fuck_campus_run;

import android.location.Location;
import android.os.Bundle;
import java.util.concurrent.ThreadLocalRandom;
import static cn.zzydd.app.fuck_campus_run.RunApp.NumberOption.*;

// 各通道共用当前帧的卫星和站点数量。无线数量为 0 表示关闭，普通模式按原网格取样。
record ReplayEnvironment(int visible, int used, int cn0Min, int cn0Max, int wifi, int cells, float accuracy) {
    float elevation(int index, double seconds) {
        return (float) ((index < used ? 25 + index * 17 % 55 : 12) + 5 * Math.sin(seconds / 1800 + index));
    }

    float carrierNoise(int index, double seconds, float elevation) {
        double strength = elevation / 90.0 + 0.05 * Math.sin(seconds / 12 + index);
        return (float) (cn0Min + strength * (cn0Max - cn0Min));
    }

    // Android GNSS 定位附加信息。普通模式只发布这些字段，不依赖 LSPosed 的卫星监听器。
    void addGpsExtras(Location fix) {
        double seconds = fix.getElapsedRealtimeMillis() / 1000.0;
        double sum = 0, max = 0;
        for (int i = 0; i < used; i++) {
            float cn0 = carrierNoise(i, seconds, elevation(i, seconds));
            sum += cn0;
            max = Math.max(max, cn0);
        }
        Bundle extras = fix.getExtras();
        if (extras == null) extras = new Bundle();
        extras.putInt("satellites", used);
        extras.putInt("meanCn0", (int) (sum / used));
        extras.putInt("maxCn0", (int) max);
        fix.setExtras(extras);
    }

    // 每次回放各自持有四条曲线。随机节点之间平滑衔接，数值只随经过时间变化。
    static final class Session {
        private final Drift accuracy = new Drift(5, 13);
        private final Drift wifi = new Drift(10, 28);
        private final Drift cells = new Drift(15, 36);
        private final Drift satellites = new Drift(14, 35);

        ReplayEnvironment at(RunApp app, boolean root, long ms) {
            float precision = (float) Math.max(1, app.value(ACCURACY)
                    + app.value(ACCURACY_JITTER) * accuracy.at(ms));
            int wifiCount = 0, cellCount = 0;
            if (app.radioEnabled(RunApp.RadioSource.WIFI, root))
                wifiCount = root ? number(app, WIFI_COUNT, WIFI_JITTER, wifi.at(ms)) : -1;
            if (app.radioEnabled(RunApp.RadioSource.CELL, root))
                cellCount = root ? number(app, CELL_COUNT, CELL_JITTER, cells.at(ms)) : -1;
            int visible = number(app, VISIBLE, SAT_JITTER, satellites.at(ms));
            int used = Math.max(4, visible - (int) (app.value(VISIBLE) - app.value(USED)));
            return new ReplayEnvironment(visible, used, (int) app.value(CN0_MIN), (int) app.value(CN0_MAX),
                    wifiCount, cellCount, precision);
        }

        private static int number(RunApp app, RunApp.NumberOption base, RunApp.NumberOption range, double offset) {
            int count = (int) app.value(base) + (int) Math.round(app.value(range) * offset);
            return Math.min(base.max, Math.max(base.min, count));
        }
    }

    private static final class Drift {
        private final int minMs, maxMs;
        private long start, end;
        private double from, to;

        Drift(int minSeconds, int maxSeconds) {
            minMs = minSeconds * 1000;
            maxMs = maxSeconds * 1000;
            to = ThreadLocalRandom.current().nextDouble(-1, 1);
        }

        double at(long ms) {
            while (ms >= end) {
                start = end;
                from = to;
                end += ThreadLocalRandom.current().nextInt(minMs, maxMs);
                to = ThreadLocalRandom.current().nextDouble(-1, 1);
            }
            double t = (ms - start) / (double) (end - start);
            return from + (to - from) * t * t * (3 - 2 * t);
        }
    }
}
