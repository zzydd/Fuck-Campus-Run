package cn.zzydd.app.fuck_campus_run;

import java.util.Random;

//【运动状态】步数绑定回放进度，设备朝向独立于路线航向。
final class RunMotion {
    private static final double COURSE_RESPONSE = 3.8;
    private static final double BIAS_RESPONSE = 2.0 / 3;
    private static final double SWING_RESPONSE = 8;

    // 临界阻尼。换目标时继承当前位置和变化率，转角以度计，摆幅取 0–1。
    record Curve(double value, double velocity, double remaining) {
        Curve at(double seconds, double response) {
            double decay = Math.exp(-response * seconds);
            double slope = response * remaining - velocity;
            double left = (remaining + slope * seconds) * decay;
            double rate = (velocity + response * slope * seconds) * decay;
            return new Curve(value + (remaining - left), rate, left);
        }
    }

    record State(double steps, double cadence, double stride, Curve course, Curve offset, Curve swing,
                 double[] changes, StepPlan.Window window) {
        double heading() { return course.value(); }
        double yaw() { return normalize(course.value() + offset.value()); }
        double yawRate() { return Math.toRadians(course.velocity() + offset.velocity()); }

        Curve gaitAt(double seconds) {
            double count = steps, rate = cadence, start = 0;
            for (int i = 0; i < changes.length && changes[i] <= seconds; i += 2) {
                count += (changes[i] - start) * rate / 60;
                rate = changes[i + 1];
                start = changes[i];
            }
            return new Curve(count + (seconds - start) * rate / 60, rate / 60, 0);
        }

        Curve swingAt(double seconds) { return swing.at(seconds, SWING_RESPONSE); }

        Curve directionAt(double seconds) {
            Curve h = course.at(seconds, COURSE_RESPONSE);
            Curve b = offset.at(seconds, BIAS_RESPONSE);
            return new Curve(normalize(h.value() + b.value()), h.velocity() + b.velocity(), 0);
        }
    }

    private final ReplayPlan plan;
    private final Random random = new Random();
    private final double maxBias;
    private final long intervalMs;
    private Curve course, offset, swing = new Curve(0, 0, 0);
    private double targetBias;
    private long lastMs, nextChange;

    RunMotion(ReplayPlan plan, double initialHeading, double maxBias, int intervalSeconds) {
        this.plan = plan;
        this.maxBias = maxBias;
        intervalMs = intervalSeconds * 1000L;
        course = new Curve(initialHeading, 0, 0);
        chooseBias(0);
        offset = new Curve(targetBias, 0, 0);
    }

    private void chooseBias(long ms) {
        targetBias = (random.nextDouble() * 2 - 1) * maxBias;
        nextChange = ms + Math.round(intervalMs * (0.65 + 0.7 * random.nextDouble()));
    }

    State advance(long timeMs, long sampledAtMs, double speed, double bearing, long untilMs) {
        int index = plan.sampleIndexAt(timeMs);
        double steps = plan.steps.at(index, timeMs);
        double dt = (timeMs - lastMs) / 1000.0;
        // 待命偏移会让起跑瞬间的速度为零，整段步频仍应与预先计算的落脚时刻一致。
        double cadence = untilMs > timeMs ? plan.steps.cadence(index) : 0;
        double stride = cadence > 0 ? speed * 60 / cadence : 0;

        // 先走完上一帧的实际时长，再切换目标。传感器在两帧之间也按同一公式取值。
        Curve h = course.at(dt, COURSE_RESPONSE);
        Curve b = offset.at(dt, BIAS_RESPONSE);
        Curve amplitude = swing.at(dt, SWING_RESPONSE);
        double heading = normalize(h.value());
        if (cadence > 0) {
            if (timeMs >= nextChange) chooseBias(timeMs);
            course = new Curve(heading, h.velocity(), normalize(bearing - heading + 180) - 180);
            offset = new Curve(b.value(), b.velocity(), targetBias - b.value());
            swing = new Curve(amplitude.value(), amplitude.velocity(), Math.min(1, cadence / 150) - amplitude.value());
        } else {
            course = new Curve(heading, 0, 0);
            offset = new Curve(b.value(), 0, 0);
            // 暂停时保持落脚瞬间的手持姿态，恢复时从同一个步相接续。
            swing = new Curve(amplitude.value(), 0, 0);
        }

        // 下次发布前可能跨过多个实录点，步频变化和落脚时刻都按原计划保留。
        int toIndex = plan.sampleIndexAt(untilMs);
        StepPlan.Window window = plan.steps.window(plan.sampleIndexAt(lastMs), lastMs,
                toIndex, untilMs, sampledAtMs - timeMs);
        lastMs = timeMs;
        return new State(steps, cadence, stride, course, offset, swing,
                plan.steps.changes(index, timeMs, toIndex), window);
    }

    private static double normalize(double degrees) {
        return (degrees % 360 + 360) % 360;
    }
}
