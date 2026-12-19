package cn.zzydd.app.fuck_campus_run;

import android.net.wifi.ScanResult;
import android.net.wifi.WifiInfo;
import android.net.wifi.WifiManager;
import android.net.wifi.WifiSsid;
import android.telephony.CellIdentityLte;
import android.telephony.CellInfo;
import android.telephony.CellInfoLte;
import android.telephony.CellSignalStrengthLte;
import android.telephony.TelephonyManager;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.Executor;
import java.util.function.Function;
import static cn.zzydd.app.fuck_campus_run.ReplayModule.*;
import static de.robv.android.xposed.XposedHelpers.*;

final class RadioCallbacks {
    static void install() {
        findAndHookMethod(WifiManager.class, "getScanResults", before(p -> {
            ReplayFrame frame = current;
            if (!wifiOn(frame)) return;
            ArrayList<ScanResult> results = new ArrayList<>();
            for (RadioLocation.Station s : frame.radio().wifi().stations()) {
                ScanResult result = new ScanResult();
                AccessPoint ap = accessPoint(frame, s);
                callMethod(result, "setWifiSsid", WifiSsid.fromBytes(ap.name().getBytes(StandardCharsets.UTF_8)));
                result.BSSID = ap.bssid();
                result.level = ap.level();
                result.frequency = ap.frequency();
                result.capabilities = "[WPA2-PSK-CCMP][ESS]";
                result.timestamp = frame.gps().getElapsedRealtimeNanos() / 1000;
                results.add(result);
            }
            p.setResult(results);
        }));
        wifiInfo("getSSID", ap -> "\"" + ap.name() + "\"");
        wifiInfo("getBSSID", AccessPoint::bssid);
        wifiInfo("getRssi", AccessPoint::level);
        wifiInfo("getFrequency", AccessPoint::frequency);
        findAndHookMethod(TelephonyManager.class, "getAllCellInfo", before(p -> {
            ReplayFrame frame = current;
            if (cellOn(frame)) p.setResult(cells(frame));
        }));
        findAndHookMethod(TelephonyManager.class, "requestCellInfoUpdate", Executor.class,
                TelephonyManager.CellInfoCallback.class, before(p -> {
                    ReplayFrame frame = current;
                    if (!cellOn(frame)) return;
                    List<CellInfo> result = cells(frame);
                    TelephonyManager.CellInfoCallback callback = (TelephonyManager.CellInfoCallback) p.args[1];
                    ((Executor) p.args[0]).execute(() -> callback.onCellInfo(result));
                    p.setResult(null);
                }));
    }

    private static boolean wifiOn(ReplayFrame frame) {
        return frame != null && frame.radio() != null && frame.radio().wifi() != null;
    }

    private static boolean cellOn(ReplayFrame frame) {
        return frame != null && frame.radio() != null && frame.radio().cell() != null;
    }

    // 标识由固定站点的位置决定，移动时仅信号和可见站点集合发生变化。
    private static int stationId(ReplayFrame frame, RadioLocation.Station s) {
        Track.Fix site = Track.shifted(frame.origin(), s.east(), s.north());
        int lat = (int) Math.round(site.lat() * 10000);
        int lon = (int) Math.round(site.lon() * 10000);
        return lat * 73856093 ^ lon * 19349663;
    }

    private record AccessPoint(String name, String bssid, int level, int frequency) {}

    private static AccessPoint accessPoint(ReplayFrame frame, RadioLocation.Station station) {
        int id = stationId(frame, station);
        String bssid = String.format(Locale.ROOT, "02:5A:%02X:%02X:%02X:%02X",
                id >>> 24, id >>> 16 & 255, id >>> 8 & 255, id & 255);
        int frequency = switch (id & 3) {
            case 0 -> 2412;
            case 1 -> 2437;
            case 2 -> 2462;
            default -> 5180;
        };
        return new AccessPoint("Campus-" + Integer.toHexString(id & 65535), bssid,
                -91 + (int) Math.round(48 * station.strength()), frequency);
    }

    private static void wifiInfo(String name, Function<AccessPoint, Object> value) {
        findAndHookMethod(WifiInfo.class, name, before(p -> {
            ReplayFrame frame = current;
            if (wifiOn(frame)) p.setResult(value.apply(accessPoint(frame, frame.radio().wifi().stations().get(0))));
        }));
    }

    private static List<CellInfo> cells(ReplayFrame frame) {
        ArrayList<CellInfo> result = new ArrayList<>();
        for (RadioLocation.Station station : frame.radio().cell().stations()) {
            int id = stationId(frame, station) & 0x0fffffff;
            int rsrp = -119 + (int) Math.round(station.strength() * 43);
            boolean serving = result.isEmpty();
            Object identity = newInstance(CellIdentityLte.class, id, id % 504, 10000 + id % 100,
                    1650, new int[]{3}, 20000, "460", "00", "CMCC", "CMCC", List.of(), null);
            Object signal = newInstance(CellSignalStrengthLte.class, rsrp + 12, rsrp, -10, 14, 10, 1);
            CellInfoLte cell = (CellInfoLte) newInstance(CellInfoLte.class,
                    serving ? CellInfo.CONNECTION_PRIMARY_SERVING : CellInfo.CONNECTION_NONE,
                    serving, frame.gps().getElapsedRealtimeNanos(), identity, signal,
                    newInstance(findClass("android.telephony.CellConfigLte", null)));
            result.add(cell);
        }
        return result;
    }
}
