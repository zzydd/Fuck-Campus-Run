package cn.zzydd.app.fuck_campus_run;

import java.util.List;
import java.util.Random;

//【步伐时间轴】在预览阶段积分步频，按跨过整数步的时刻发送事件。定位采样只负责传递时间窗。
final class StepPlan {
    static final double MIN_SPEED = 0.2;
    private final List<ReplayPlan.Position> samples;
    private final double[] totals;
    final int count;
    final double movingMeters;

    StepPlan(List<ReplayPlan.Position> samples, int base, int jitter, Random random) {
        this.samples = samples;
        totals = new double[samples.size()];
        double distance = 0;
        long movingMs = 0;
        for (int i = 0; i + 1 < samples.size(); i++) {
            ReplayPlan.Position p = samples.get(i), next = samples.get(i + 1);
            if (p.speed() < MIN_SPEED) continue;
            movingMs += next.fix().timeMs() - p.fix().timeMs();
            distance += next.meters() - p.meters();
        }
        movingMeters = distance;
        double meanSpeed = movingMs == 0 ? 0 : 1000 * distance / movingMs;
        double rate = 0, offset = 0;
        long changeAt = 0;
        for (int i = 0; i + 1 < samples.size(); i++) {
            ReplayPlan.Position p = samples.get(i);
            long now = p.fix().timeMs(), dt = samples.get(i + 1).fix().timeMs() - now;
            if (p.speed() < MIN_SPEED) {
                rate = 0;
            } else {
                if (now >= changeAt) {
                    offset = (random.nextDouble() * 2 - 1) * jitter;
                    changeAt = now + 2000 + random.nextInt(3001);
                }
                double target = Math.min(220, Math.max(80, base * p.speed() / meanSpeed + offset));
                rate += (target - rate) * (rate == 0 ? 1 : 1 - Math.exp(-dt / 750.0));
            }
            totals[i + 1] = totals[i] + dt * rate / 60000;
        }
        count = whole(totals[totals.length - 1]);
    }

    private static int whole(double steps) { return (int) Math.floor(steps + 1e-7); }

    double cadence(int i) {
        if (i == samples.size() - 1) return 0;
        long dt = samples.get(i + 1).fix().timeMs() - samples.get(i).fix().timeMs();
        return 60000 * (totals[i + 1] - totals[i]) / dt;
    }

    double at(int i, long ms) {
        return totals[i] + cadence(i) * (ms - samples.get(i).fix().timeMs()) / 60000;
    }

    // 两个定位时刻之间可能跨过实录采样点。只传递其相对时刻和新步频。
    double[] changes(int fromIndex, long fromMs, int toIndex) {
        double[] changes = new double[(toIndex - fromIndex) * 2];
        for (int i = fromIndex + 1; i <= toIndex; i++) {
            int slot = 2 * (i - fromIndex - 1);
            changes[slot] = (samples.get(i).fix().timeMs() - fromMs) / 1000.0;
            changes[slot + 1] = cadence(i);
        }
        return changes;
    }

    // 时间为开机以来的纳秒数。发送上次定位以来的整步，并提前给出下一帧前的落脚时刻。
    record Window(int before, long[] times) {
        int countAt(long nowNs) {
            int n = 0;
            while (n < times.length && times[n] <= nowNs) n++;
            return before + n;
        }
        long timeOf(int step) { return times[step - before - 1]; }
    }

    Window window(int fromIndex, long fromMs, int toIndex, long toMs, long originMs) {
        int before = whole(at(fromIndex, fromMs)), end = whole(at(toIndex, toMs));
        long[] times = new long[end - before];
        int i = fromIndex;
        for (int step = before + 1; step <= end; step++) {
            while (whole(totals[i + 1]) < step) i++;
            double fraction = Math.min(1, (step - totals[i]) / (totals[i + 1] - totals[i]));
            long start = samples.get(i).fix().timeMs();
            long length = samples.get(i + 1).fix().timeMs() - start;
            times[step - before - 1] = (originMs + start) * 1_000_000L + Math.round(length * fraction * 1_000_000);
        }
        return new Window(before, times);
    }
}
