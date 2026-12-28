package cc.worldos.app;

import android.content.Context;
import android.content.pm.PackageManager;
import android.os.Build;
import androidx.core.app.NotificationManagerCompat;
import com.getcapacitor.JSObject;
import com.getcapacitor.Plugin;
import com.getcapacitor.PluginCall;
import com.getcapacitor.PluginMethod;
import com.getcapacitor.annotation.CapacitorPlugin;
import com.google.android.gms.common.ConnectionResult;
import com.google.android.gms.common.GoogleApiAvailabilityLight;

/** Diagnostics only. Do not expose the installer name or a persistent device identifier. */
@CapacitorPlugin(name = "PushEnvironment")
public class PushEnvironmentPlugin extends Plugin {
    @PluginMethod
    public void read(PluginCall call) {
        Context context = getContext();
        JSObject result = new JSObject();
        try {
            PackageManager pm = context.getPackageManager();
            String pkg = context.getPackageName();
            String installer = Build.VERSION.SDK_INT >= 30
                ? pm.getInstallSourceInfo(pkg).getInstallingPackageName()
                : pm.getInstallerPackageName(pkg);
            result.put("installer", installer == null ? "unknown"
                : "com.android.vending".equals(installer) ? "play" : "other");
        } catch (PackageManager.NameNotFoundException | RuntimeException ignored) {
            result.put("installer", "unknown");
        }
        try {
            int status = GoogleApiAvailabilityLight.getInstance().isGooglePlayServicesAvailable(context);
            result.put("gms", status == ConnectionResult.SUCCESS ? "available" : "unavailable");
        } catch (RuntimeException ignored) {
            result.put("gms", "unknown");
        }
        // Before Android 13 a runtime permission check alone misses a system-settings opt-out.
        result.put("notificationsEnabled", NotificationManagerCompat.from(context).areNotificationsEnabled());
        call.resolve(result);
    }
}
