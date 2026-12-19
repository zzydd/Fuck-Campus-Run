package cn.zzydd.app.fuck_campus_run;

import android.view.Gravity;
import android.view.MotionEvent;
import android.widget.FrameLayout;
import android.widget.TextView;
import com.amap.api.maps.AMap;
import com.amap.api.maps.AMapOptions;
import com.amap.api.maps.CameraUpdateFactory;
import com.amap.api.maps.CoordinateConverter;
import com.amap.api.maps.TextureMapView;
import com.amap.api.maps.model.CameraPosition;
import com.amap.api.maps.model.LatLng;
import com.amap.api.maps.model.LatLngBounds;
import com.amap.api.maps.model.Marker;
import java.util.ArrayList;
import java.util.List;

//【轨迹预览】详情、模拟和后续预览共用同一张高德底图与 GPS 投影。
final class TrackView extends FrameLayout {
    private final MainActivity activity;
    private final List<Track.Fix> points;
    private TextureMapView view;
    private AMap map;
    private CoordinateConverter converter;
    private LatLngBounds bounds;
    private Marker marker;
    private Track.Fix cursor;
    private float cursorBearing;
    private boolean active, loaded, fitted;

    TrackView(MainActivity activity, List<Track.Fix> points) {
        super(activity);
        this.activity = activity;
        this.points = points;
        setBackground(Ui.bg(activity, R.color.plot, 12));
        setClipToOutline(true);
        if (points.isEmpty()) {
            TextView empty = Ui.text(activity, "录入或导入轨迹后可预览", 14, R.color.muted, false);
            empty.setBackground(Ui.bg(activity, R.color.surface, 10));
            Ui.pad(empty, 10, 6);
            addView(empty, new LayoutParams(Ui.WRAP, Ui.WRAP, Gravity.CENTER));
        }
    }

    private void openMap() {
        AMapOptions options = TrackMaps.options(activity);
        converter = TrackMaps.gpsConverter(activity);
        ArrayList<LatLng> route = new ArrayList<>(points.size());
        LatLngBounds.Builder box = new LatLngBounds.Builder();
        for (Track.Fix point : points) {
            LatLng position = TrackMaps.convert(converter, point.lat(), point.lon());
            route.add(position);
            box.include(position);
        }
        if (!route.isEmpty()) {
            bounds = box.build();
            options.camera(new CameraPosition(route.get(0), 17, 0, 0));
        }

        view = new TextureMapView(activity, options);
        addView(view, 0, new LayoutParams(Ui.MATCH, Ui.MATCH));
        view.onCreate(null);
        view.setContentDescription("轨迹地图，可拖动和双指缩放");
        map = view.getMap();
        if (!route.isEmpty()) {
            if (route.size() > 1) TrackMaps.addRoute(activity, map, route, 3);
            TrackMaps.flag(activity, map, route.get(0), true);
            TrackMaps.flag(activity, map, route.get(route.size() - 1), false);
            drawCursor();
        }
        map.setOnMapLoadedListener(() -> { loaded = true; fitRoute(); });
    }

    private void fitRoute() {
        if (fitted || !loaded || map == null || bounds == null || getWidth() == 0 || getHeight() == 0) return;
        if (bounds.southwest.equals(bounds.northeast))
            map.moveCamera(CameraUpdateFactory.newLatLngZoom(bounds.southwest, 17));
        else map.moveCamera(CameraUpdateFactory.newLatLngBounds(bounds, getWidth(), getHeight(), activity.dp(32)));
        fitted = true;
    }

    @Override protected void onSizeChanged(int w, int h, int oldW, int oldH) {
        super.onSizeChanged(w, h, oldW, oldH);
        fitRoute();
    }

    void setCursor(Track.Fix fix, float bearing) {
        if (cursor == fix && Float.compare(cursorBearing, bearing) == 0) return;
        cursor = fix;
        cursorBearing = bearing;
        if (map != null) drawCursor();
    }

    private void drawCursor() {
        if (cursor == null) {
            if (marker != null) { marker.remove(); marker = null; }
            return;
        }
        LatLng position = TrackMaps.convert(converter, cursor.lat(), cursor.lon());
        marker = TrackMaps.updateNavigator(activity, map, marker, position, cursorBearing);
    }

    @Override public boolean dispatchTouchEvent(MotionEvent event) {
        if (map == null) return super.dispatchTouchEvent(event);
        int action = event.getActionMasked();
        if (action == MotionEvent.ACTION_DOWN) getParent().requestDisallowInterceptTouchEvent(true);
        boolean handled = super.dispatchTouchEvent(event);
        if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL)
            getParent().requestDisallowInterceptTouchEvent(false);
        return handled;
    }

    void resume() {
        if (active || !activity.app.privacyAccepted()) return;
        if (view == null) openMap();
        active = true;
        view.onResume();
    }
    void pause() { if (active) { active = false; if (view != null) view.onPause(); } }

    void destroy() {
        pause();
        if (view != null) view.onDestroy();
        view = null;
        map = null;
    }
}
