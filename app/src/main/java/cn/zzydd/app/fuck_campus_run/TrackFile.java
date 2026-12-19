package cn.zzydd.app.fuck_campus_run;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

record TrackFile(Track.Summary summary, List<Track.Fix> points) {
    static final String EXTENSION = ".crun";
    private static final int MAGIC = 0x43524E32; // CRN2

    void write(OutputStream stream) throws IOException {
        DataOutputStream out = new DataOutputStream(new BufferedOutputStream(stream));
        byte[] name = summary.name().getBytes(StandardCharsets.UTF_8);
        out.writeInt(MAGIC);
        out.writeInt(name.length);
        out.write(name);
        out.writeLong(summary.startedAt());
        out.writeInt(points.size());
        for (Track.Fix point : points) {
            out.writeLong(point.timeMs());
            out.writeDouble(point.lat());
            out.writeDouble(point.lon());
            Track.Measurements m = point.measurements();
            out.writeDouble(m.altitudeM());
            out.writeFloat(m.verticalAccuracyM());
            out.writeFloat(m.speedAccuracyMps());
            out.writeFloat(m.bearingAccuracyDeg());
            out.writeDouble(m.mslAltitudeM());
            out.writeFloat(m.mslAccuracyM());
        }
        out.flush();
    }

    static TrackFile read(InputStream stream) throws IOException {
        DataInputStream in = new DataInputStream(new BufferedInputStream(stream));
        try {
            if (in.readInt() != MAGIC) throw new IOException("请选择本程序导出的新版 .crun 轨迹文件");
            int nameLength = in.readInt();
            if (nameLength <= 0) throw new IOException("轨迹名称无效");
            byte[] nameBytes = in.readNBytes(nameLength);
            if (nameBytes.length != nameLength) throw new EOFException();
            String name = new String(nameBytes, StandardCharsets.UTF_8);
            if (name.trim().isEmpty()) throw new IOException("轨迹名称为空");
            long started = in.readLong();
            int count = in.readInt();
            if (count < 2) throw new IOException("轨迹至少需要两个定位点");

            ArrayList<Track.Fix> points = new ArrayList<>();
            Track.Fix previous = null;
            double meters = 0;
            for (int i = 0; i < count; i++) {
                long time = in.readLong();
                double lat = in.readDouble(), lon = in.readDouble();
                Track.Measurements m = new Track.Measurements(readAltitude(in), readAccuracy(in), readAccuracy(in),
                        readAccuracy(in), readAltitude(in), readAccuracy(in));
                Track.Fix point = new Track.Fix(time, lat, lon, m);
                if (point.timeMs() < 0 || (previous != null && point.timeMs() <= previous.timeMs()))
                    throw new IOException("定位点的采样时间无效");
                if (!(point.lat() >= -90 && point.lat() <= 90 && point.lon() >= -180 && point.lon() <= 180))
                    throw new IOException("定位点的经纬度无效");
                if (previous != null) meters += Track.distance(previous, point);
                points.add(point);
                previous = point;
            }
            if (in.read() != -1) throw new IOException("文件内容与定位点数不符");
            long duration = points.get(count - 1).timeMs() - points.get(0).timeMs();
            String problem = Track.invalidReason(count, meters, duration);
            if (problem != null) throw new IOException(problem);
            return new TrackFile(new Track.Summary(0, name, started, count, meters, duration), points);
        } catch (EOFException e) {
            throw new IOException("轨迹文件不完整", e);
        }
    }

    private static double readAltitude(DataInputStream in) throws IOException {
        double value = in.readDouble();
        if (Double.isInfinite(value)) throw new IOException("定位点的高度无效");
        return value;
    }

    private static float readAccuracy(DataInputStream in) throws IOException {
        float value = in.readFloat();
        if (value < 0 || Float.isInfinite(value)) throw new IOException("定位点的精度无效");
        return value;
    }
}
