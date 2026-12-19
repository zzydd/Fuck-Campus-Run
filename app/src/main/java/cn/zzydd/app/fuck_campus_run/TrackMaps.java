package cn.zzydd.app.fuck_campus_run;

import android.content.res.Configuration;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.drawable.Drawable;
import com.amap.api.maps.AMap;
import com.amap.api.maps.AMapOptions;
import com.amap.api.maps.CoordinateConverter;
import com.amap.api.maps.MapsInitializer;
import com.amap.api.maps.model.BitmapDescriptor;
import com.amap.api.maps.model.BitmapDescriptorFactory;
import com.amap.api.maps.model.CameraPosition;
import com.amap.api.maps.model.LatLng;
import com.amap.api.maps.model.Marker;
import com.amap.api.maps.model.MarkerOptions;
import com.amap.api.maps.model.Polyline;
import com.amap.api.maps.model.PolylineOptions;
import com.amap.apis.utils.core.api.AMapUtilCoreApi;
import java.util.List;

final class TrackMaps {
    private static boolean sdkConfigured;

    static LatLng beijing() { return new LatLng(39.9087, 116.3975); }

    static AMapOptions options(MainActivity a) {
        if (!sdkConfigured) {
            MapsInitializer.updatePrivacyShow(a.app, true, true);
            MapsInitializer.updatePrivacyAgree(a.app, a.app.privacyAccepted());
            AMapUtilCoreApi.setCollectInfoEnable(false);
            AMapUtilCoreApi.setCollectIPEnable(false);
            sdkConfigured = true;
        }
        boolean dark = (a.getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK)
                == Configuration.UI_MODE_NIGHT_YES;
        return new AMapOptions().camera(new CameraPosition(beijing(), 11, 0, 0))
                .mapType(dark ? AMap.MAP_TYPE_NIGHT : AMap.MAP_TYPE_NORMAL)
                .scrollGesturesEnabled(true).zoomGesturesEnabled(true).tiltGesturesEnabled(false)
                .rotateGesturesEnabled(false).zoomControlsEnabled(false).compassEnabled(false);
    }

    static CoordinateConverter gpsConverter(android.content.Context a) {
        return new CoordinateConverter(a).from(CoordinateConverter.CoordType.GPS);
    }

    static LatLng convert(CoordinateConverter converter, double lat, double lon) {
        return converter.coord(new LatLng(lat, lon)).convert();
    }

    static Polyline addRoute(MainActivity a, AMap map, List<LatLng> points, int widthDp) {
        return map.addPolyline(new PolylineOptions().addAll(points)
                .width(a.dp(widthDp)).color(a.getColor(R.color.map_route)));
    }

    private static BitmapDescriptor icon(MainActivity a, int resource) {
        Drawable drawable = a.getDrawable(resource);
        Bitmap bitmap = Bitmap.createBitmap(drawable.getIntrinsicWidth(), drawable.getIntrinsicHeight(),
                Bitmap.Config.ARGB_8888);
        drawable.setBounds(0, 0, bitmap.getWidth(), bitmap.getHeight());
        drawable.draw(new Canvas(bitmap));
        return BitmapDescriptorFactory.fromBitmap(bitmap);
    }

    static Marker flag(MainActivity a, AMap map, LatLng point, boolean start) {
        // 旗杆脚落在坐标上，两面旗统一朝右，上下错开以区分重合的起终点。
        Marker flag = map.addMarker(new MarkerOptions().position(point)
                .anchor(3f / 28f, 33f / 36f).zIndex(1).infoWindowEnable(false)
                .icon(icon(a, start ? R.drawable.ic_map_start : R.drawable.ic_map_finish)));
        flag.setClickable(false);
        return flag;
    }

    static Marker updateNavigator(MainActivity a, AMap map, Marker marker, LatLng point, float bearing) {
        // 定位航向从北顺时针计，高德地图标记的正旋转方向为逆时针。
        float angle = Float.isNaN(bearing) ? 0 : (360f - bearing) % 360f;
        if (marker == null) {
            marker = map.addMarker(new MarkerOptions().position(point).anchor(.5f, .5f).setFlat(true)
                    .rotateAngle(angle).zIndex(2).infoWindowEnable(false).icon(icon(a, R.drawable.ic_map_navigation)));
            marker.setClickable(false);
        } else {
            marker.setPosition(point);
            if (!Float.isNaN(bearing)) marker.setRotateAngle(angle);
        }
        return marker;
    }
}
