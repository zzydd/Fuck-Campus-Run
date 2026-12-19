package cn.zzydd.app.fuck_campus_run;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Random;

final class ReplayPlan {
    record Settings(int secondsPerKm, PaceProfile.Settings variation, double noiseStrength, double deformationStrength,
                    EndpointDrift.Sector startDrift, EndpointDrift.Sector endDrift, int cadence, int cadenceJitter) {}
    record Position(Track.Fix fix, double meters, float speed, float bearing) {
        Position stopped() { return new Position(fix, meters, 0, bearing); }
    }

    private static final double MAX_NOISE_METERS = 0.09;
    private static final double MAX_DEFORMATION_METERS = 0.90;
    private static final double BEND_SPACING_METERS = 30;
    private static final double START_EXCURSION_METERS = 0.5;
    private static final long START_LEG_MS = 6_000;

    final List<Track.Fix> points;   // 预览和发布共用的轨迹，时间为本次模拟的经过时间。
    final List<Position> samples;
    final long recordedIntervalMs;
    final long durationMs;
    final double meters;
    final StepPlan steps;
    final Settings settings;

    ReplayPlan(List<Track.Fix> source, Settings settings) {
        if (source.size() < 2) throw new IllegalArgumentException("轨迹至少需要两个定位点");
        this.settings = settings;
        int last = source.size() - 1;
        long sourceDuration = source.get(last).timeMs() - source.get(0).timeMs();
        if (sourceDuration <= 0)
            throw new IllegalArgumentException("轨迹缺少移动距离或时间");
        source = stationaryPoints(source);
        double[] sourceLengths = distances(source);
        recordedIntervalMs = Math.round(sourceDuration / (double) last);

        Random random = new Random();
        if (sourceLengths[last] == 0) {
            // 整条记录只有原地漂移时不按配速压缩，也不对首尾施加随机位移。
            ArrayList<Track.Fix> held = new ArrayList<>(source.size());
            for (Track.Fix fix : source) held.add(fix.atTime(fix.timeMs() - source.get(0).timeMs()));
            points = List.copyOf(held);
        } else points = generate(source, sourceLengths, sourceDuration, settings, random);
        samples = describeSamples(points);
        Position end = samples.get(samples.size() - 1);
        durationMs = end.fix().timeMs();
        meters = end.meters();
        steps = new StepPlan(samples, settings.cadence(), settings.cadenceJitter(), random);
    }

    private static List<Track.Fix> generate(List<Track.Fix> source, double[] sourceLengths, long sourceDuration,
                                             Settings settings, Random random) {
        List<Track.Fix> base = settings.noiseStrength() == 0 && settings.deformationStrength() == 0
                ? source : varyPositions(source, sourceLengths, settings, random);
        EndpointDrift.Path path = EndpointDrift.apply(source, base, sourceLengths,
                settings.startDrift(), settings.endDrift(), random);
        double[] lengths = path.points() == source ? sourceLengths : distances(path.points());
        double limitMs = lengths[lengths.length - 1] * settings.secondsPerKm();
        double duration = Math.min(sourceDuration, limitMs);
        PaceProfile.Settings variation = settings.variation();
        if (variation != null && (variation.segmentSeconds() > 0 || variation.ripplePercent() > 0)) {
            double fastest = duration * 0.94;
            double slowest = Math.min(limitMs, duration * 1.06);
            duration = fastest + random.nextDouble() * (slowest - fastest);
        }
        long requestedMs = Math.max(1, (long) Math.floor(duration));
        PaceProfile motion = new PaceProfile(path, lengths, variation, requestedMs, random);
        requestedMs = Math.max(requestedMs, motion.minimumMs);
        return resample(source, sourceDuration, requestedMs, settings.secondsPerKm(), motion);
    }

    //【输出采样】从实录时间戳恢复采样节奏，末帧收在准确的结束时间。
    private static long[] sampleTimes(List<Track.Fix> source, long sourceDuration, long durationMs) {
        double timeScale = durationMs / (double) sourceDuration;
        int intervals = Math.toIntExact(Math.max(1, Math.round((source.size() - 1) * timeScale)));
        long[] times = new long[intervals + 1];
        int count = 1;
        long first = source.get(0).timeMs();
        for (int i = 1; i < intervals; i++) {
            // 例如加速两倍，每个输出间隔跨过两个实录间隔，半秒和一秒一采的区段各自保留节奏。
            double sourceIndex = i / timeScale;
            int left = (int) sourceIndex;
            long a = source.get(left).timeMs(), b = source.get(left + 1).timeMs();
            double recordedTime = (a - first) + (sourceIndex - left) * (b - a);
            long time = Math.round(recordedTime * timeScale);
            if (time > times[count - 1] && time < durationMs) times[count++] = time;
        }
        times[count++] = durationMs;
        return count == times.length ? times : Arrays.copyOf(times, count);
    }

    private static List<Track.Fix> resample(List<Track.Fix> source, long sourceDuration, long duration,
                                            int secondsPerKm, PaceProfile motion) {
        while (true) {
            long[] times = motion.schedule(duration, sampleTimes(source, sourceDuration, duration));
            ArrayList<Track.Fix> fixes = new ArrayList<>(times.length);
            double meters = 0;
            for (long time : times) {
                Track.Fix fix = motion.at(time);
                if (!fixes.isEmpty()) meters += Track.distance(fixes.get(fixes.size() - 1), fix);
                fixes.add(fix);
            }
            // 重采样可能切过拐角。以最终坐标的里程校准配速，同时保留模板的采样节奏。
            long limit = Math.max(motion.minimumMs, Math.max(1, (long) Math.floor(meters * secondsPerKm)));
            if (meters == 0 || duration <= limit) return List.copyOf(fixes);
            duration = limit;
        }
    }

    private static List<Position> describeSamples(List<Track.Fix> fixes) {
        ArrayList<Position> result = new ArrayList<>(fixes.size());
        double meters = 0;
        for (int i = 1; i < fixes.size(); i++) {
            Track.Fix a = fixes.get(i - 1), b = fixes.get(i);
            double east = Track.east(a, b), north = Track.north(a, b);
            double distance = Math.hypot(east, north);
            float speed = (float) (1000 * distance / (b.timeMs() - a.timeMs()));
            float bearing = Track.bearing(east, north);
            result.add(new Position(a, meters, speed, bearing));
            meters += distance;
        }
        result.add(new Position(fixes.get(fixes.size() - 1), meters, 0, 0));
        return List.copyOf(result);
    }

    int sampleIndexAt(long elapsedMs) {
        int low = 0, high = samples.size();
        while (high - low > 1) {
            int mid = (low + high) >>> 1;
            if (samples.get(mid).fix().timeMs() <= elapsedMs) low = mid;
            else high = mid;
        }
        return low;
    }

    //【起点待命】沿预览轨迹往返，每一程从静止加速，再减速到零。
    Position waitingAt(long waitingMs) {
        long cycle = waitingMs % (2 * START_LEG_MS);
        Position origin = samples.get(0);
        if (cycle == 0 || meters == 0) return origin.stopped();
        boolean returning = cycle >= START_LEG_MS;
        double t = (returning ? 2 * START_LEG_MS - cycle : cycle) / (double) START_LEG_MS;
        double range = Math.min(START_EXCURSION_METERS, meters / 2);
        double along = range * t * t * (3 - 2 * t);
        double speed = range * 6 * t * (1 - t) * 1000 / START_LEG_MS;
        return positionAtDistance(along, origin.fix(), (float) (returning ? -speed : speed));
    }

    // 正式回放从最后一次发出的待命位置接入，偏移在首米内平滑归零，采样时刻不变。
    Position fromStartOffset(Position planned, double startMeters) {
        double join = Math.min(2 * START_EXCURSION_METERS, meters);
        if (startMeters == 0 || planned.meters() >= join) return planned;
        double remaining = 1 - planned.meters() / join;
        double along = planned.meters() + startMeters * remaining * remaining;
        double speedScale = 1 - 2 * startMeters * remaining / join;
        return positionAtDistance(along, planned.fix(), (float) (planned.speed() * speedScale));
    }

    // along 大于零。找到第一段到达此里程的线段，略过开头及途中连续重合的坐标。
    private Position positionAtDistance(double along, Track.Fix frame, float signedSpeed) {
        int left = 0, right = samples.size() - 1;
        while (right - left > 1) {
            int mid = (left + right) >>> 1;
            if (samples.get(mid).meters() < along) left = mid;
            else right = mid;
        }
        Position a = samples.get(left), b = samples.get(right);
        double fraction = (along - a.meters()) / (b.meters() - a.meters());
        Track.Fix fix = Track.interpolateHorizontal(a.fix(), b.fix(), fraction, frame.timeMs(), frame.measurements());
        float bearing = signedSpeed < 0 ? (a.bearing() + 180) % 360 : a.bearing();
        return new Position(fix, along, Math.abs(signedSpeed), bearing);
    }

    private static double[] distances(List<Track.Fix> points) {
        double[] lengths = new double[points.size()];
        for (int i = 1; i < lengths.length; i++)
            lengths[i] = lengths[i - 1] + Track.distance(points.get(i - 1), points.get(i));
        return lengths;
    }

    //【水平位置变化】变形按沿途里程平滑过渡，经纬度噪声逐点取样。
    private static List<Track.Fix> varyPositions(List<Track.Fix> source, double[] lengths,
                                                Settings settings, Random random) {
        double total = lengths[lengths.length - 1];
        double noiseRadius = MAX_NOISE_METERS * settings.noiseStrength();
        double bendRadius = MAX_DEFORMATION_METERS * settings.deformationStrength();
        Track.Offset[] bends = null;
        if (bendRadius > 0) {
            int spans = (int) Math.ceil(total / BEND_SPACING_METERS);
            bends = new Track.Offset[spans + 1];
            for (int i = 0; i < bends.length; i++) bends[i] = Track.Offset.inDisk(bendRadius, random);
        }
        ArrayList<Track.Fix> result = new ArrayList<>(source.size());
        for (int i = 0; i < source.size(); i++) {
            Track.Fix point = source.get(i);
            if (i > 0 && lengths[i] == lengths[i - 1]) {
                Track.Fix held = result.get(i - 1);
                result.add(new Track.Fix(point.timeMs(), held.lat(), held.lon(), point.measurements()));
                continue;
            }
            double east = 0, north = 0;
            if (bends != null) {
                double index = lengths[i] / total * (bends.length - 1);
                int left = Math.min((int) index, bends.length - 2);
                double t = index - left;
                t = t * t * (3 - 2 * t);
                Track.Offset a = bends[left], b = bends[left + 1];
                east = a.east() + t * (b.east() - a.east());
                north = a.north() + t * (b.north() - a.north());
            }
            if (noiseRadius > 0) {
                Track.Offset noise = Track.Offset.inDisk(noiseRadius, random);
                east += noise.east();
                north += noise.north();
            }
            result.add(Track.shifted(point, east, north));
        }
        return List.copyOf(result);
    }

    //【实录停留】先识别在小范围内持续漂移的 GPS 点，再做路径变形；模板库仍保留原始数据。
    private static List<Track.Fix> stationaryPoints(List<Track.Fix> source) {
        ArrayList<Track.Fix> fixed = new ArrayList<>(source);
        for (int i = 0; i < source.size() - 1; i++) {
            Track.Fix start = source.get(i);
            int end = i;
            while (end + 1 < source.size() && Track.distance(start, source.get(end + 1)) <= 0.6) end++;
            if (end - i < 2 || source.get(end).timeMs() - start.timeMs() < 3000) continue;
            // 剔除驶入和离开停留区的移动点，避免把相邻的半步并入停留时间。
            Track.Fix center = source.get((i + end) / 2);
            int first = i;
            while (first < end && Track.distance(center, source.get(first)) > 0.2) first++;
            while (end > first && Track.distance(center, source.get(end)) > 0.2) end--;
            if (source.get(end).timeMs() - source.get(first).timeMs() < 3000) continue;
            Track.Fix anchor = end == source.size() - 1 ? source.get(end) : source.get(first);
            for (int k = first; k <= end; k++) {
                Track.Fix point = source.get(k);
                fixed.set(k, new Track.Fix(point.timeMs(), anchor.lat(), anchor.lon(), point.measurements()));
            }
            i = end;
        }
        return fixed;
    }

    Position at(long time) {
        int index = sampleIndexAt(time);
        Position a = samples.get(index);
        if (time <= a.fix().timeMs() || index == samples.size() - 1) return a;
        Position b = samples.get(index + 1);
        double along = (time - a.fix().timeMs()) / (double) (b.fix().timeMs() - a.fix().timeMs());
        return new Position(Track.interpolate(a.fix(), b.fix(), along, time),
                a.meters() + along * (b.meters() - a.meters()), a.speed(), a.bearing());
    }
}
