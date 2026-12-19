package cn.zzydd.app.fuck_campus_run;

import android.content.Context;
import android.location.Location;
import com.google.android.gms.common.ConnectionResult;
import com.google.android.gms.common.GoogleApiAvailability;
import com.google.android.gms.location.FusedLocationProviderClient;
import com.google.android.gms.location.LocationServices;
import com.google.android.gms.tasks.Task;

final class GoogleReplay extends FusedReplay {
    private FusedLocationProviderClient client;

    GoogleReplay(Context context) { super(context, "Google", "googleFused", "GoogleReplay"); }

    @Override boolean available() {
        return GoogleApiAvailability.getInstance().isGooglePlayServicesAvailable(context) == ConnectionResult.SUCCESS;
    }

    @Override void setMockMode(boolean enable, Completion done) {
        if (client == null) client = LocationServices.getFusedLocationProviderClient(context);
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
