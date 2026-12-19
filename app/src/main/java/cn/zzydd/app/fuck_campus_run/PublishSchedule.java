package cn.zzydd.app.fuck_campus_run;

// 发布时钟只读取已生成的回放计划。改变频率不重新计算轨迹、时长或步伐。
final class PublishSchedule {
    private final ReplayPlan plan;
    final long intervalMs;
    long nextMs;

    PublishSchedule(ReplayPlan plan, int hz) {
        this.plan = plan;
        intervalMs = hz == 0 ? 0 : 1000 / hz;
    }

    long holdInterval(boolean atStart) {
        if (intervalMs != 0) return intervalMs;
        return atStart ? 200 : Math.min(1000, plan.recordedIntervalMs);
    }

    // 延迟时取最近到期的一帧，不突发补发。继续时先发布暂停点，再回到原时间网格。
    ReplayPlan.Position poll(long elapsedMs) {
        if (elapsedMs < nextMs) return null;
        if (elapsedMs >= plan.durationMs) {
            nextMs = plan.durationMs;
            return plan.samples.get(plan.samples.size() - 1);
        }
        if (intervalMs == 0) {
            int i = plan.sampleIndexAt(elapsedMs);
            ReplayPlan.Position point = plan.samples.get(i);
            if (point.fix().timeMs() < nextMs) point = plan.at(nextMs);
            nextMs = plan.samples.get(i + 1).fix().timeMs();
            return point;
        }
        // 每个周期只发一个位置。稀疏段插值，密集段合并，最后一个周期可短于设定间隔。
        long tick = elapsedMs - elapsedMs % intervalMs;
        long time = Math.max(tick, nextMs);
        nextMs = Math.min(tick + intervalMs, plan.durationMs);
        return plan.at(time);
    }
}
