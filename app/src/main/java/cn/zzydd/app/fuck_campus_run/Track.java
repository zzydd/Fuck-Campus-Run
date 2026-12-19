package cn.zzydd.app.fuck_campus_run;

import java.util.Locale;
import java.util.Random;

final class Track {
    // 可选测量使用 NaN 表示该定位点未提供，零值和负高度均有实际含义。
    record Measurements(double altitudeM, float verticalAccuracyM, float speedAccuracyMps,
                        float bearingAccuracyDeg, double mslAltitudeM, float mslAccuracyM) {
        static final Measurements NONE = new Measurements(Double.NaN, Float.NaN, Float.NaN,
                Float.NaN, Double.NaN, Float.NaN);

        private static double mix(double a, double b, double fraction) {
            return a + (b - a) * fraction;
        }

        // 区间内沿用前一实测点的误差估计，任一端缺测则保留缺失。
        private static float recordedAccuracy(float previous, float next) {
            return Float.isNaN(next) ? Float.NaN : previous;
        }

        Measurements interpolate(Measurements b, double fraction) {
            return new Measurements(mix(altitudeM, b.altitudeM, fraction),
                    recordedAccuracy(verticalAccuracyM, b.verticalAccuracyM),
                    recordedAccuracy(speedAccuracyMps, b.speedAccuracyMps),
                    recordedAccuracy(bearingAccuracyDeg, b.bearingAccuracyDeg),
                    mix(mslAltitudeM, b.mslAltitudeM, fraction),
                    recordedAccuracy(mslAccuracyM, b.mslAccuracyM));
        }
    }

    record Fix(long timeMs, double lat, double lon, Measurements measurements) {
        Fix(long timeMs, double lat, double lon) { this(timeMs, lat, lon, Measurements.NONE); }
        Fix atTime(long time) { return new Fix(time, lat, lon, measurements); }
    }
    record Summary(long id, String name, long startedAt, int count, double meters, long durationMs) {
        boolean playable() { return invalidReason(count, meters, durationMs) == null; }
    }

    static String invalidReason(int count, double meters, long durationMs) {
        if (count == 0) return "没有收到 GPS 定位点。";
        if (count < 2) return "只收到一个定位点，至少需要两个。";
        if (durationMs <= 0) return "定位点之间没有采样时长。";
        if (meters <= 0) return "定位点之间没有移动距离。";
        return null;
    }

    static final double METERS_PER_DEGREE = Math.PI * 6371008.8 / 180.0;

    //【局部投影】校园尺度下，用两点的平均纬度换算经向距离。
    static double east(Fix from, Fix to) {
        return (to.lon - from.lon) * METERS_PER_DEGREE * Math.cos(Math.toRadians((from.lat + to.lat) / 2));
    }

    static double north(Fix from, Fix to) {
        return (to.lat - from.lat) * METERS_PER_DEGREE;
    }

    static double distance(Fix from, Fix to) {
        return Math.hypot(east(from, to), north(from, to));
    }

    static float bearing(double east, double north) {
        return (float) ((360 + Math.toDegrees(Math.atan2(east, north))) % 360);
    }

    record Offset(double east, double north) {
        static Offset inSector(double maxMeters, double bearingRadians, double sweepRadians, Random random) {
            double radius = maxMeters * Math.sqrt(random.nextDouble());
            double angle = bearingRadians + (random.nextDouble() - 0.5) * sweepRadians;
            return new Offset(radius * Math.sin(angle), radius * Math.cos(angle));
        }

        static Offset inDisk(double maxMeters, Random random) {
            return inSector(maxMeters, 0, 2 * Math.PI, random);
        }
    }

    static Fix shifted(Fix point, double east, double north) {
        double lat = point.lat() + north / METERS_PER_DEGREE;
        double lonScale = Math.cos(Math.toRadians((point.lat() + lat) / 2));
        return new Fix(point.timeMs(), lat, point.lon() + east / (METERS_PER_DEGREE * lonScale), point.measurements());
    }

    static Fix interpolate(Fix a, Fix b, double fraction, long timeMs) {
        if (fraction == 0) return a.atTime(timeMs);
        if (fraction == 1) return b.atTime(timeMs);
        return interpolateHorizontal(a, b, fraction, timeMs, a.measurements().interpolate(b.measurements(), fraction));
    }

    static Fix interpolateHorizontal(Fix a, Fix b, double fraction, long timeMs, Measurements measurements) {
        return new Fix(timeMs, a.lat() + fraction * (b.lat() - a.lat()),
                a.lon() + fraction * (b.lon() - a.lon()), measurements);
    }

    static String clock(long seconds) {
        return String.format(Locale.ROOT, "%02d:%02d", seconds / 60, seconds % 60);
    }

    static String km(double meters) {
        return String.format(Locale.ROOT, "%.2f", meters / 1000);
    }
}
