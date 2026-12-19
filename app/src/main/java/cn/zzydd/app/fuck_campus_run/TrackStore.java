package cn.zzydd.app.fuck_campus_run;

import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteOpenHelper;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

final class TrackStore extends SQLiteOpenHelper {
    TrackStore(Context context) { super(context, "tracks_v2.db", null, 2); }

    @Override public void onConfigure(SQLiteDatabase db) { db.setForeignKeyConstraintsEnabled(true); }

    @Override public void onCreate(SQLiteDatabase db) {
        db.execSQL("CREATE TABLE tracks (id INTEGER PRIMARY KEY AUTOINCREMENT, name TEXT NOT NULL, " +
                "started INTEGER NOT NULL, count INTEGER NOT NULL DEFAULT 0, meters REAL NOT NULL DEFAULT 0, " +
                "duration INTEGER NOT NULL DEFAULT 0)");
        db.execSQL("CREATE TABLE fixes (track INTEGER NOT NULL REFERENCES tracks(id) ON DELETE CASCADE, " +
                "time INTEGER NOT NULL, lat REAL NOT NULL, lon REAL NOT NULL, " +
                "altitude_m REAL, vertical_accuracy_m REAL, speed_accuracy_mps REAL, bearing_accuracy_deg REAL, " +
                "msl_altitude_m REAL, msl_accuracy_m REAL, PRIMARY KEY(track,time))");
    }

    @Override public void onUpgrade(SQLiteDatabase db, int oldVersion, int newVersion) {
        throw new IllegalStateException("未知轨迹库版本 " + newVersion);
    }

    private static ContentValues trackValues(String name, long started) {
        ContentValues values = new ContentValues();
        values.put("name", name);
        values.put("started", started);
        return values;
    }

    private static void insertFix(SQLiteDatabase db, long id, Track.Fix point) {
        ContentValues values = new ContentValues();
        values.put("track", id);
        values.put("time", point.timeMs());
        values.put("lat", point.lat());
        values.put("lon", point.lon());
        Track.Measurements m = point.measurements();
        putMeasurement(values, "altitude_m", m.altitudeM());
        putMeasurement(values, "vertical_accuracy_m", m.verticalAccuracyM());
        putMeasurement(values, "speed_accuracy_mps", m.speedAccuracyMps());
        putMeasurement(values, "bearing_accuracy_deg", m.bearingAccuracyDeg());
        putMeasurement(values, "msl_altitude_m", m.mslAltitudeM());
        putMeasurement(values, "msl_accuracy_m", m.mslAccuracyM());
        db.insertOrThrow("fixes", null, values);
    }

    private static void putMeasurement(ContentValues values, String key, double value) {
        if (!Double.isNaN(value)) values.put(key, value);
    }

    private static double measurement(Cursor c, int column) {
        return c.isNull(column) ? Double.NaN : c.getDouble(column);
    }

    //【录入】第一帧同时建档，之后每个定位点和摘要在同一事务落盘。
    long append(long id, String name, long started, Track.Fix point, double meters) {
        SQLiteDatabase db = getWritableDatabase();
        db.beginTransaction();
        try {
            if (id == 0) id = db.insertOrThrow("tracks", null, trackValues(name, started));
            insertFix(db, id, point);
            db.execSQL("UPDATE tracks SET count=count+1, meters=?, duration=? WHERE id=?",
                    new Object[]{meters, point.timeMs(), id});
            db.setTransactionSuccessful();
            return id;
        } finally {
            db.endTransaction();
        }
    }

    private static Track.Summary summary(Cursor c) {
        return new Track.Summary(c.getLong(0), c.getString(1), c.getLong(2),
                c.getInt(3), c.getDouble(4), c.getLong(5));
    }

    List<Track.Summary> all() {
        ArrayList<Track.Summary> rows = new ArrayList<>();
        try (Cursor c = getReadableDatabase().rawQuery(
                "SELECT id,name,started,count,meters,duration FROM tracks ORDER BY started DESC,id DESC", null)) {
            while (c.moveToNext()) {
                Track.Summary row = summary(c);
                if (row.playable()) rows.add(row);
            }
        }
        return rows;
    }

    List<Track.Fix> points(long id) {
        ArrayList<Track.Fix> points = new ArrayList<>();
        try (Cursor c = getReadableDatabase().rawQuery(
                "SELECT time,lat,lon,altitude_m,vertical_accuracy_m,speed_accuracy_mps,bearing_accuracy_deg," +
                        "msl_altitude_m,msl_accuracy_m FROM fixes WHERE track=? ORDER BY time", new String[]{Long.toString(id)})) {
            while (c.moveToNext()) {
                Track.Measurements m = new Track.Measurements(measurement(c, 3), (float) measurement(c, 4),
                        (float) measurement(c, 5), (float) measurement(c, 6), measurement(c, 7), (float) measurement(c, 8));
                points.add(new Track.Fix(c.getLong(0), c.getDouble(1), c.getDouble(2), m));
            }
        }
        return points;
    }

    TrackFile forExport(long id) throws IOException {
        SQLiteDatabase db = getReadableDatabase();
        db.beginTransactionNonExclusive();
        try (Cursor c = db.rawQuery("SELECT id,name,started,count,meters,duration FROM tracks WHERE id=?",
                new String[]{Long.toString(id)})) {
            if (!c.moveToFirst()) throw new IOException("这条轨迹已不存在");
            TrackFile file = new TrackFile(summary(c), points(id));
            db.setTransactionSuccessful();
            return file;
        } finally {
            db.endTransaction();
        }
    }

    void importTrack(TrackFile file) {
        Track.Summary track = file.summary();
        ContentValues header = trackValues(track.name(), track.startedAt());
        header.put("count", track.count());
        header.put("meters", track.meters());
        header.put("duration", track.durationMs());
        SQLiteDatabase db = getWritableDatabase();
        db.beginTransaction();
        try {
            long id = db.insertOrThrow("tracks", null, header);
            for (Track.Fix point : file.points()) insertFix(db, id, point);
            db.setTransactionSuccessful();
        } finally {
            db.endTransaction();
        }
    }

    void rename(long id, String name) {
        ContentValues values = new ContentValues();
        values.put("name", name);
        getWritableDatabase().update("tracks", values, "id=?", new String[]{Long.toString(id)});
    }

    void delete(long id) {
        getWritableDatabase().delete("tracks", "id=?", new String[]{Long.toString(id)});
    }
}
