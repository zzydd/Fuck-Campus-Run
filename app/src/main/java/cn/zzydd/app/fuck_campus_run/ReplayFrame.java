package cn.zzydd.app.fuck_campus_run;

import android.location.Location;
import android.location.LocationManager;
import android.os.Bundle;

// 两端只交换 Android 内置类型，目标应用无需加载本应用的 Parcelable。
record ReplayFrame(Location gps, double mapLat, double mapLon, RunMotion.State motion,
                   Track.Fix origin, ReplayEnvironment environment, RadioLocation.Frame radio) {
    Bundle encode() {
        Bundle data = new Bundle();
        data.putParcelable("gps", gps);
        data.putDouble("mapLat", mapLat);
        data.putDouble("mapLon", mapLon);
        data.putDouble("originLat", origin.lat());
        data.putDouble("originLon", origin.lon());
        data.putInt("wifi", environment.wifi());
        data.putInt("cell", environment.cells());
        data.putInt("visible", environment.visible());
        data.putInt("used", environment.used());
        data.putInt("cn0Min", environment.cn0Min());
        data.putInt("cn0Max", environment.cn0Max());
        data.putDouble("steps", motion.steps());
        data.putInt("stepBase", motion.window().before());
        data.putLongArray("stepTimes", motion.window().times());
        data.putDouble("cadence", motion.cadence());
        data.putDouble("stride", motion.stride());
        putCurve(data, "course", motion.course());
        putCurve(data, "offset", motion.offset());
        putCurve(data, "swing", motion.swing());
        data.putDoubleArray("cadenceChanges", motion.changes());
        return data;
    }

    private static void putCurve(Bundle data, String key, RunMotion.Curve curve) {
        data.putDoubleArray(key, new double[]{curve.value(), curve.velocity(), curve.remaining()});
    }

    private static RunMotion.Curve curve(Bundle data, String key) {
        double[] values = data.getDoubleArray(key);
        return new RunMotion.Curve(values[0], values[1], values[2]);
    }

    static ReplayFrame decode(Bundle data) {
        Location gps = data.getParcelable("gps", Location.class);
        Track.Fix origin = new Track.Fix(0, data.getDouble("originLat"), data.getDouble("originLon"));
        Track.Fix point = new Track.Fix(0, gps.getLatitude(), gps.getLongitude());
        ReplayEnvironment environment = new ReplayEnvironment(data.getInt("visible"), data.getInt("used"),
                data.getInt("cn0Min"), data.getInt("cn0Max"), data.getInt("wifi"), data.getInt("cell"), gps.getAccuracy());
        RadioLocation.Frame radio = RadioLocation.at(origin, point, environment);
        RunMotion.State motion = new RunMotion.State(data.getDouble("steps"), data.getDouble("cadence"),
                data.getDouble("stride"), curve(data, "course"), curve(data, "offset"), curve(data, "swing"),
                data.getDoubleArray("cadenceChanges"),
                new StepPlan.Window(data.getInt("stepBase"), data.getLongArray("stepTimes")));
        return new ReplayFrame(gps, data.getDouble("mapLat"), data.getDouble("mapLon"), motion, origin, environment, radio);
    }

    Location location(String provider) {
        return forProvider(gps, origin, radio, provider);
    }

    // 各通道保留同一帧的时间、海拔、速度和航向，仅无线定位替换水平坐标与精度。
    static Location forProvider(Location gps, Track.Fix origin, RadioLocation.Frame radio, String provider) {
        Location result = new Location(gps);
        if (LocationManager.PASSIVE_PROVIDER.equals(provider)) return result;
        result.setProvider(provider);
        boolean network = LocationManager.NETWORK_PROVIDER.equals(provider);
        if (network) result.setExtras(null);
        if (radio != null && (network || LocationManager.FUSED_PROVIDER.equals(provider))) {
            RadioLocation.apply(result, origin, network ? radio.network() : radio.fused());
        }
        return result;
    }
}
