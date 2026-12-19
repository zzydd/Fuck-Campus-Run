package cn.zzydd.app.fuck_campus_run;

import android.location.Location;
import android.location.LocationListener;
import android.location.LocationManager;
import android.os.Looper;
import android.os.SystemClock;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.ViewConfiguration;
import android.widget.FrameLayout;
import android.widget.ImageButton;
import android.widget.Toast;
import com.amap.api.maps.AMap;
import com.amap.api.maps.AMapOptions;
import com.amap.api.maps.CameraUpdateFactory;
import com.amap.api.maps.CoordinateConverter;
import com.amap.api.maps.MapView;
import com.amap.api.maps.model.LatLng;
import com.amap.api.maps.model.Marker;
import com.amap.api.maps.model.Polyline;
import java.util.ArrayList;
import java.util.List;

final class RecordingMap extends FrameLayout implements LocationListener {
    private static final long GPS_FRESH_MS = 10_000;
    private final MainActivity activity;
    private final LocationManager locations;
    private RunService session;
    private final ArrayList<LatLng> path = new ArrayList<>();
    private MapView view;
    private AMap map;
    private CoordinateConverter converter;
    private Marker marker;
    private Polyline line;
    private ImageButton center;
    private LatLng position;
    private Location preview;
    private boolean previewing, gpsEnabled;
    private long previewStartedMs, lastLiveGpsMs = -1;
    private boolean active, following = true, loaded;
    private float downX, downY;

    RecordingMap(MainActivity activity) {
        super(activity);
        this.activity = activity;
        locations = activity.getSystemService(LocationManager.class);
        setBackgroundColor(activity.getColor(R.color.plot));
        openMap();
    }

    void bind(RunService recording) {
        session = recording;
        syncPreview();
        updateTrack();
    }

    private void openMap() {
        AMapOptions options = TrackMaps.options(activity);
        view = new MapView(activity, options);
        addView(view, 0, new LayoutParams(Ui.MATCH, Ui.MATCH));
        view.onCreate(null);
        map = view.getMap();
        converter = TrackMaps.gpsConverter(activity);
        int slop = ViewConfiguration.get(activity).getScaledTouchSlop();
        map.setOnMapTouchListener(event -> {
            switch (event.getActionMasked()) {
                case MotionEvent.ACTION_DOWN -> { downX = event.getX(); downY = event.getY(); }
                case MotionEvent.ACTION_POINTER_DOWN -> setFollowing(false);
                case MotionEvent.ACTION_MOVE -> {
                    if (Math.hypot(event.getX() - downX, event.getY() - downY) > slop) setFollowing(false);
                }
            }
        });
        map.setOnMapLoadedListener(() -> { loaded = true; describeMap(); });
        center = new ImageButton(activity);
        center.setImageResource(R.drawable.ic_recenter);
        center.setContentDescription("定位到当前位置");
        center.setPadding(0, 0, 0, 0);
        Ui.clickable(center, R.color.surface, 24);
        center.setElevation(activity.dp(3));
        center.setOnClickListener(v -> recenter());
        LayoutParams corner = new LayoutParams(activity.dp(48), activity.dp(48), Gravity.BOTTOM | Gravity.END);
        corner.setMargins(0, 0, activity.dp(14), activity.dp(16));
        addView(center, corner);
        describeMap();
    }

    private void describeMap() {
        if (view == null) return;
        view.setContentDescription("高德地图，" + (loaded ? "已加载" : "加载中") + "，" +
                (following ? (position == null ? "北京视野" : "跟随位置") : "手动浏览"));
        if (center == null) return;
        center.setSelected(following && position != null);
        center.setImageTintList(activity.getColorStateList(following && position != null ? R.color.accent : R.color.ink));
    }

    private void setFollowing(boolean follow) {
        if (following == follow) return;
        following = follow;
        describeMap();
    }

    private void recenter() {
        setFollowing(true);
        if (session == null) activity.requestRecordingPreviewAccess();
        if (position != null) map.animateCamera(CameraUpdateFactory.newLatLngZoom(position, 17));
        else {
            map.animateCamera(CameraUpdateFactory.newLatLngZoom(TrackMaps.beijing(), 11));
            Toast.makeText(activity, "尚未获得当前位置，先显示北京", Toast.LENGTH_SHORT).show();
        }
    }

    // 准备页只更新地图。服务订阅到正式录入的 GPS 后，页面交还定位订阅。
    private void syncPreview() {
        if (!active || session != null || !Access.LOCATION.granted(activity)) {
            stopPreview();
            return;
        }
        if (previewing) return;
        previewing = true;
        previewStartedMs = SystemClock.elapsedRealtime();
        gpsEnabled = locations.isProviderEnabled(LocationManager.GPS_PROVIDER);
        for (String provider : List.of(LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER)) {
            if (!locations.hasProvider(provider)) continue;
            long intervalMs = LocationManager.GPS_PROVIDER.equals(provider) ? RunService.RECORD_GPS_INTERVAL_MS : 1000;
            locations.requestLocationUpdates(provider, intervalMs, 0, this, Looper.getMainLooper());
            if (locations.isProviderEnabled(provider)) usePreview(locations.getLastKnownLocation(provider), false);
        }
    }

    private boolean gpsReady() {
        return lastLiveGpsMs >= 0 && SystemClock.elapsedRealtime() - lastLiveGpsMs <= GPS_FRESH_MS;
    }

    String previewStatus() {
        if (active && !previewing) return "需要精确位置权限";
        if (previewing && !gpsEnabled) return "GPS 未开启";
        return gpsReady() ? "GPS 已就绪" : "正在定位";
    }

    @Override public void onLocationChanged(Location fix) { usePreview(fix, true); }

    @Override public void onProviderEnabled(String provider) {
        if (LocationManager.GPS_PROVIDER.equals(provider)) gpsEnabled = true;
    }

    @Override public void onProviderDisabled(String provider) {
        if (LocationManager.GPS_PROVIDER.equals(provider)) {
            gpsEnabled = false;
            lastLiveGpsMs = -1;
        }
    }

    private void usePreview(Location fix, boolean live) {
        if (!previewing || fix == null || fix.isMock()) return;
        long time = fix.getElapsedRealtimeMillis();
        long age = SystemClock.elapsedRealtime() - time;
        if (age > 120_000) return;
        if (live && gpsEnabled && LocationManager.GPS_PROVIDER.equals(fix.getProvider())
                && time >= previewStartedMs && age <= GPS_FRESH_MS) {
            if (time <= lastLiveGpsMs) return;
            lastLiveGpsMs = time;
        } else if (gpsReady() || (preview != null && time <= preview.getElapsedRealtimeMillis())) {
            return;
        }
        preview = fix;
        showPosition(convert(fix.getLatitude(), fix.getLongitude()),
                fix.hasBearing() ? fix.getBearing() : Float.NaN);
    }

    private LatLng convert(double lat, double lon) {
        return TrackMaps.convert(converter, lat, lon);
    }

    void updateTrack() {
        if (map == null || session == null || session.recorded.size() == path.size()) return;
        boolean first = path.isEmpty();
        for (int i = path.size(); i < session.recorded.size(); i++) {
            Track.Fix fix = session.recorded.get(i);
            path.add(convert(fix.lat(), fix.lon()));
        }
        if (first) TrackMaps.flag(activity, map, path.get(0), true);
        LatLng latest = path.get(path.size() - 1);
        if (path.size() >= 2) {
            if (line == null) line = TrackMaps.addRoute(activity, map, path, 4);
            else line.setPoints(path);
        }
        showPosition(latest, session.mapBearing);
    }

    private void showPosition(LatLng point, float bearing) {
        boolean first = position == null;
        position = point;
        marker = TrackMaps.updateNavigator(activity, map, marker, point, bearing);
        if (following) map.moveCamera(first ? CameraUpdateFactory.newLatLngZoom(point, 17) :
                CameraUpdateFactory.newLatLng(point));
        describeMap();
    }

    private void stopPreview() {
        if (!previewing) return;
        previewing = false;
        locations.removeUpdates(this);
        lastLiveGpsMs = -1;
    }

    void resume() {
        if (!active) { active = true; view.onResume(); }
        syncPreview();
    }

    void pause() {
        if (!active) return;
        active = false;
        stopPreview();
        view.onPause();
    }

    @Override protected void onDetachedFromWindow() {
        pause();
        if (view != null) { view.onDestroy(); view = null; map = null; }
        super.onDetachedFromWindow();
    }
}
