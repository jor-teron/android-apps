package com.buttonfix.app;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.os.Build;

/**
 * Restarts the Screen wake service and nav dot after reboot (or app update)
 * if they were on. BOOT_COMPLETED and MY_PACKAGE_REPLACED are allowed
 * exemptions for starting foreground services from the background (Android 12+);
 * both services use the specialUse type, which is permitted from boot.
 */
public class BootReceiver extends BroadcastReceiver {
    @Override
    public void onReceive(Context ctx, Intent intent) {
        String a = intent != null ? intent.getAction() : null;
        if (!Intent.ACTION_BOOT_COMPLETED.equals(a)
                && !"android.intent.action.QUICKBOOT_POWERON".equals(a)
                && !Intent.ACTION_MY_PACKAGE_REPLACED.equals(a)) {
            return;
        }
        SharedPreferences p = Prefs.get(ctx);

        if (Prefs.wakeServiceWanted(p)) {
            Intent i = new Intent(ctx, ShakeWakeService.class).setAction(ShakeWakeService.ACTION_START);
            try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) ctx.startForegroundService(i);
                else ctx.startService(i);
            } catch (Exception ignored) {
            }
        }

        if (p.getBoolean(Prefs.KEY_FLOAT_NAV, false)) {
            // sync() checks "Display over other apps" permission before starting
            FloatingNavService.sync(ctx);
        }
        // Wave Scroll needs no action: the accessibility service is re-bound by the
        // system after boot and starts its camera itself if the pref is on.
    }
}
