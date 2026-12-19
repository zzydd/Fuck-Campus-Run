package cn.zzydd.app.fuck_campus_run;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Random;

//【回放时间轴】保留实录节奏，停留占用原时长，变速只改变各移动段用时的相对权重。
final class PaceProfile {
    record Settings(double segmentSeconds, double ripplePercent, double maxSpeed) {}
    private record Knot(Track.Fix fix, double meters, double recordedMs) {}

    private final List<Knot> geometry;
    private final double[] weight, floorMs, time;
    private final double totalWeight, stoppedMs;
    final long minimumMs;

    PaceProfile(EndpointDrift.Path path, double[] lengths, Settings variation, double desiredMs, Random random) {
        geometry = controlPoints(path, lengths, variation != null);
        int n = geometry.size();
        time = new double[n];
        weight = new double[n];
        floorMs = new double[n];
        double meters = lengths[lengths.length - 1];
        double minPace = variation == null ? 0 : 1000 / variation.maxSpeed();
        double stopped = 0;
        for (int i = 1; i < n; i++) {
            Knot a = geometry.get(i - 1), b = geometry.get(i);
            double dt = b.recordedMs - a.recordedMs;
            if (b.meters == a.meters) {
                stopped += dt;
                floorMs[i] = dt;
            } else {
                weight[i] = dt;
                floorMs[i] = (b.meters - a.meters) * minPace;
            }
        }
        stoppedMs = stopped;
        minimumMs = variation == null && desiredMs <= stopped
                ? Math.round(geometry.get(n - 1).recordedMs)
                : (long) Math.ceil(stopped + meters * minPace);
        if (variation != null) {
            double pace = Math.max(minPace, (desiredMs - stopped) / meters);
            vary(variation, pace, minPace, random);
        }
        double sum = 0;
        for (double w : weight) sum += w;
        totalWeight = sum;
    }

    // 起终点变形和 5 米控制点均使用插值前的精确时间，避免很近的点被舍入到同一毫秒。
    private static List<Knot> controlPoints(EndpointDrift.Path path, double[] lengths, boolean vary) {
        ArrayList<Knot> points = new ArrayList<>();
        points.add(new Knot(path.points().get(0), 0, 0));
        double next = 5;
        for (int i = 1; i < lengths.length; i++) {
            Track.Fix a = path.points().get(i - 1), b = path.points().get(i);
            double start = path.recordedMs()[i - 1], end = path.recordedMs()[i];
            while (vary && next < lengths[i]) {
                if (next > lengths[i - 1] + 0.001 && lengths[i] - next > 0.001) {
                    double f = (next - lengths[i - 1]) / (lengths[i] - lengths[i - 1]);
                    double at = start + f * (end - start);
                    points.add(new Knot(Track.interpolate(a, b, f, Math.round(at)), next, at));
                }
                next += 5;
            }
            points.add(new Knot(b, lengths[i], end));
        }
        return points;
    }

    private void vary(Settings settings, double pace, double minPace, Random random) {
        double segment = 0, target = 0, ripple = 0;
        int lastBlock = -1, lastSection = -1;
        for (int i = 1; i < weight.length; i++) {
            if (weight[i] == 0) continue;
            int block = (int) ((geometry.get(i).meters + geometry.get(i - 1).meters) / 10);
            if (block != lastBlock) {
                int section = block / 20;
                if (section != lastSection) {
                    // 偏移在零附近更常见，避免连续多个百米段的极值盖过原有快慢变化。
                    target = (random.nextDouble() - random.nextDouble()) * settings.segmentSeconds();
                    lastSection = section;
                }
                segment += (target - segment) * 0.08;
                ripple = Math.max(-1, Math.min(1, 0.7 * ripple + 0.4 * random.nextGaussian()));
                lastBlock = block;
            }
            weight[i] *= Math.max(minPace, pace + segment) / pace / (1 + ripple * settings.ripplePercent() / 100);
        }
    }

    // 超过上限的段先固定到最短用时。每轮只从尚未限速的移动段中扣除时间。
    long[] schedule(long duration, long[] samples) {
        int last = time.length - 1;
        Arrays.fill(time, 0);
        double available = duration - stoppedMs, freeWeight = totalWeight;
        double scale;
        boolean limited;
        do {
            scale = freeWeight > 0 ? available / freeWeight : 0;
            limited = false;
            for (int i = 1; i <= last; i++) {
                if (time[i] != 0 || weight[i] == 0 || weight[i] * scale >= floorMs[i]) continue;
                time[i] = floorMs[i];
                available -= floorMs[i];
                freeWeight -= weight[i];
                limited = true;
            }
        } while (limited && freeWeight > 0);
        for (int i = 1; i < last; i++) {
            double dt = weight[i] == 0 || time[i] != 0 ? floorMs[i] : weight[i] * scale;
            time[i] = time[i - 1] + dt;
        }
        time[last] = duration;
        if (stoppedMs == 0) return samples;
        // 将每次停留的首尾合入采样网格，保留整段静止时间。
        long[] merged = Arrays.copyOf(samples, samples.length + time.length);
        int count = samples.length;
        for (int i = 1; i <= last; i++) {
            if (weight[i] != 0) continue;
            if (i == 1 || weight[i - 1] != 0) merged[count++] = Math.round(time[i - 1]);
            if (i == last || weight[i + 1] != 0) merged[count++] = Math.round(time[i]);
        }
        Arrays.sort(merged, 0, count);
        int size = 1;
        for (int i = 1; i < count; i++) if (merged[i] > merged[size - 1]) merged[size++] = merged[i];
        return Arrays.copyOf(merged, size);
    }

    Track.Fix at(long ms) {
        int low = 0, high = time.length - 1;
        if (ms == 0 || ms == time[high]) return geometry.get(ms == 0 ? 0 : high).fix.atTime(ms);
        while (high - low > 1) {
            int mid = (low + high) >>> 1;
            if (time[mid] <= ms) low = mid;
            else high = mid;
        }
        double f = (ms - time[low]) / (time[high] - time[low]);
        return Track.interpolate(geometry.get(low).fix, geometry.get(high).fix, f, ms);
    }
}
