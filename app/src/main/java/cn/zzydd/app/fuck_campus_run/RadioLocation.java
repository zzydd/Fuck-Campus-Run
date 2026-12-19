package cn.zzydd.app.fuck_campus_run;

import java.io.PrintWriter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;

// 本应用生成的无线定位样本。参考点固定在轨迹起点附近的局部坐标系内。
final class RadioLocation {
    private enum Source {
        WIFI(50, 15, 0.31, 0.67), CELL(500, 150, 0.63, 0.27);

        final double spacing, accuracy, offsetX, offsetY;
        Source(double spacing, double accuracy, double offsetX, double offsetY) {
            this.spacing = spacing; this.accuracy = accuracy;
            this.offsetX = offsetX; this.offsetY = offsetY;
        }
    }

    record Station(int column, int row, double east, double north, double strength) {}
    record Estimate(double east, double north, double accuracy) {
        Estimate combine(Estimate other) {
            double a = 1 / (accuracy * accuracy), b = 1 / (other.accuracy * other.accuracy);
            return new Estimate((a * east + b * other.east) / (a + b),
                    (a * north + b * other.north) / (a + b), Math.sqrt(1 / (a + b)));
        }
    }
    record Reading(Estimate estimate, List<Station> stations) {}
    record Frame(Reading wifi, Reading cell, Estimate network, Estimate fused) {}

    static void apply(android.location.Location location, Track.Fix origin, Estimate estimate) {
        Track.Fix point = Track.shifted(origin, estimate.east(), estimate.north());
        location.setLatitude(point.lat());
        location.setLongitude(point.lon());
        location.setAccuracy((float) estimate.accuracy());
    }

    static Frame at(Track.Fix origin, Track.Fix gps, ReplayEnvironment environment) {
        if (environment.wifi() == 0 && environment.cells() == 0) return null;
        double east = Track.east(origin, gps), north = Track.north(origin, gps);
        Reading wifi = sample(Source.WIFI, east, north, environment.wifi());
        Reading cell = sample(Source.CELL, east, north, environment.cells());
        Estimate network = wifi == null ? cell.estimate() : wifi.estimate();
        if (wifi != null && cell != null) network = network.combine(cell.estimate());
        Estimate fused = new Estimate(east, north, environment.accuracy()).combine(network);
        return new Frame(wifi, cell, network, fused);
    }

    private static Reading sample(Source source, double east, double north, int count) {
        if (count == 0) return null;
        double gx = east / source.spacing + source.offsetX, gy = north / source.spacing + source.offsetY;
        int column = (int) Math.floor(gx), row = (int) Math.floor(gy);
        ArrayList<Station> stations = new ArrayList<>();
        double sum = 0, eastSum = 0, northSum = 0;
        // 定位权重在原有半径内连续衰减，扫描结果取同一网格最近的 N 个站点。
        // 调整可见数量时，不能让 network 坐标跟着站点进出列表而跳变。
        int radius = count > 0 ? 3 : 2;
        for (int x = column - radius + 1; x <= column + radius; x++) {
            for (int y = row - radius + 1; y <= row + radius; y++) {
                double dx = x - gx, dy = y - gy;
                double d2 = dx * dx + dy * dy;
                double weight = Math.max(0, 1 - d2 / 2.25);
                weight *= weight;
                if (count < 0 && weight == 0) continue;
                double strength = count > 0 ? 1 / (1 + 1.6 * d2) : weight;
                double ex = (x - source.offsetX) * source.spacing;
                double ny = (y - source.offsetY) * source.spacing;
                stations.add(new Station(x, y, ex, ny, strength));
                sum += weight; eastSum += weight * ex; northSum += weight * ny;
            }
        }
        if (count > 0) {
            stations.sort(Comparator.comparingDouble(Station::strength).reversed());
            stations.subList(count, stations.size()).clear();
        }
        return new Reading(new Estimate(eastSum / sum, northSum / sum, source.accuracy), List.copyOf(stations));
    }

    static void dumpReading(PrintWriter out, String name, Reading reading) {
        if (reading == null) { out.println(name + "=off"); return; }
        Estimate fix = reading.estimate();
        out.printf(Locale.ROOT, "%s eastM=%.3f northM=%.3f accuracyM=%.2f%n",
                name, fix.east(), fix.north(), fix.accuracy());
        for (Station s : reading.stations()) {
            out.printf(Locale.ROOT, "  %s[%d,%d] eastM=%.2f northM=%.2f strength=%.4f%n",
                    name, s.column(), s.row(), s.east(), s.north(), s.strength());
        }
    }
}
