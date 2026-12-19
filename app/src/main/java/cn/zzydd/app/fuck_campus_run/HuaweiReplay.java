package cn.zzydd.app.fuck_campus_run;

import android.content.Context;
import android.location.Location;
import com.huawei.agconnect.AGConnectInstance;
import com.huawei.hmf.tasks.Task;
import com.huawei.hms.api.ConnectionResult;
import com.huawei.hms.api.HuaweiApiAvailability;
import com.huawei.hms.location.FusedLocationProviderClient;
import com.huawei.hms.location.LocationServices;

final class HuaweiReplay extends FusedReplay {
    private FusedLocationProviderClient client;

    HuaweiReplay(Context context) { super(context, "华为", "huaweiFused", "HuaweiReplay"); }

    @Override boolean available() {
        return HuaweiApiAvailability.getInstance().isHuaweiMobileServicesAvailable(context) == ConnectionResult.SUCCESS;
    }

    @Override void setMockMode(boolean enable, Completion done) {
        if (client == null) {
            if (AGConnectInstance.getInstance() == null) AGConnectInstance.initialize(context);
            client = LocationServices.getFusedLocationProviderClient(context);
        }
        observe(client.setMockMode(enable), done);
    }

    @Override void setMockLocation(Location point, Completion done) {
        observe(client.setMockLocation(point), done);
    }

    private void observe(Task<Void> operation, Completion done) {
        operation.addOnCompleteListener(context.getMainExecutor(),
                result -> done.finish(result.isSuccessful(), result.getException()));
    }
}
