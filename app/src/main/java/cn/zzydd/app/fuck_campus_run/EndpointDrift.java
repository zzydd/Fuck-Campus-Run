package cn.zzydd.app.fuck_campus_run;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Random;

final class EndpointDrift {
    record Sector(double diameterMeters, double angleDegrees) {}
    record Path(List<Track.Fix> points, double[] recordedMeters, double[] recordedMs) {}

    private static final double REACH_METERS = 20;
    private static final int FADE_SEGMENTS = 8;

    static Path apply(List<Track.Fix> recorded, List<Track.Fix> base, double[] distances,
                      Sector start, Sector end, Random random) {
        int last = recorded.size() - 1;
        long firstTime = recorded.get(0).timeMs();
        double[] times = new double[recorded.size()];
        for (int i = 1; i <= last; i++) times[i] = recorded.get(i).timeMs() - firstTime;

        Track.Offset startPull = correction(recorded.get(0), base.get(0), start, 0, random);
        double bearing = end == null ? 0 : endBearing(recorded, distances);
        Track.Offset endPull = correction(recorded.get(last), base.get(last), end, bearing, random);
        if (startPull == null && endPull == null) return new Path(base, distances, times);

        double total = distances[last];
        double reach = Math.min(REACH_METERS, total / 3);
        double snapMeters = reach * 0.00001;
        // 将衰减边界及曲线上的采样点插入长线段，两端之间的原路线保持原样。
        List<Double> cuts = new ArrayList<>(2 * FADE_SEGMENTS);
        if (startPull != null) {
            for (int i = 1; i <= FADE_SEGMENTS; i++) addCut(cuts, distances, reach * i / FADE_SEGMENTS, snapMeters);
        }
        if (endPull != null) {
            for (int i = FADE_SEGMENTS; i >= 1; i--) addCut(cuts, distances, total - reach * i / FADE_SEGMENTS, snapMeters);
        }

        int count = recorded.size() + cuts.size();
        List<Track.Fix> points = new ArrayList<>(count);
        double[] meters = new double[count], elapsed = new double[count];
        int nextOriginal = 0, nextCut = 0;
        for (int i = 0; i < count; i++) {
            Track.Fix point;
            if (nextCut < cuts.size() && cuts.get(nextCut) < distances[nextOriginal]) {
                int prev = nextOriginal - 1;
                meters[i] = cuts.get(nextCut++);
                double along = (meters[i] - distances[prev]) / (distances[nextOriginal] - distances[prev]);
                elapsed[i] = times[prev] + along * (times[nextOriginal] - times[prev]);
                point = Track.interpolate(base.get(prev), base.get(nextOriginal), along, firstTime + Math.round(elapsed[i]));
            } else {
                meters[i] = distances[nextOriginal];
                elapsed[i] = times[nextOriginal];
                point = base.get(nextOriginal++);
            }
            if (startPull != null && meters[i] < reach) point = pull(point, startPull, meters[i] / reach);
            else if (endPull != null && total - meters[i] < reach) point = pull(point, endPull, (total - meters[i]) / reach);
            points.add(point);
        }
        return new Path(points, meters, elapsed);
    }

    private static void addCut(List<Double> cuts, double[] distances, double at, double snapMeters) {
        int index = Arrays.binarySearch(distances, at);
        if (index >= 0) return;
        int right = -index - 1;
        // 与原定位点几乎重合时复用该点，避免生成近零时长的线段。
        if (Math.min(at - distances[right - 1], distances[right] - at) > snapMeters) cuts.add(at);
    }

    // 扇形以实录终点的最后一段移动方向为轴，略过末尾停留的重复坐标。
    private static double endBearing(List<Track.Fix> recorded, double[] distances) {
        int last = recorded.size() - 1, before = last - 1;
        while (before > 0 && distances[before] == distances[last]) before--;
        Track.Fix a = recorded.get(before), b = recorded.get(last);
        return Math.atan2(Track.east(a, b), Track.north(a, b));
    }

    // 先从原始端点选定目标，再从已加噪声、变形的坐标求修正量。
    private static Track.Offset correction(Track.Fix original, Track.Fix base, Sector sector,
                                           double bearing, Random random) {
        if (sector == null) return null;
        Track.Fix target = original;
        if (sector.diameterMeters() > 0) {
            Track.Offset offset = Track.Offset.inSector(sector.diameterMeters() / 2, bearing,
                    Math.toRadians(sector.angleDegrees()), random);
            target = Track.shifted(original, offset.east(), offset.north());
        }
        if (target.lat() == base.lat() && target.lon() == base.lon()) return null;
        return new Track.Offset(Track.east(base, target), Track.north(base, target));
    }

    private static Track.Fix pull(Track.Fix point, Track.Offset offset, double fraction) {
        double weight = 1 - fraction * fraction * (3 - 2 * fraction);
        return Track.shifted(point, offset.east() * weight, offset.north() * weight);
    }
}
