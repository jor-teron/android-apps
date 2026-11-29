package com.buttonfix.app;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.os.BatteryManager;
import android.os.Build;
import android.os.VibrationEffect;
import android.os.Vibrator;

/**
 * Fires the 80% "stop charging" alert and the >80% longevity warning
 * once per charging session. Called from MainActivity and ShakeWakeService;
 * session flags live in prefs so the two callers never double-fire.
 */
public final class ChargeAlerts {

    private static final String CHANNEL_ID = "charge_alerts";
    private static final String K_80 = "alert80_fired";
    private static final String K_81 = "alert81_fired";
    private static final int NOTIF_80 = 45;
    private static final int NOTIF_81 = 46;

    private ChargeAlerts() {}

    public static void checkFromIntent(Context c, Intent battery) {
        if (battery == null) return;
        int level = battery.getIntExtra(BatteryManager.EXTRA_LEVEL, -1);
        int scale = battery.getIntExtra(BatteryManager.EXTRA_SCALE, 100);
        int status = battery.getIntExtra(BatteryManager.EXTRA_STATUS, -1);
        int plugged = battery.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0);
        int pct = (level >= 0 && scale > 0) ? Math.round(level * 100f / scale) : -1;
        boolean charging = status == BatteryManager.BATTERY_STATUS_CHARGING || plugged != 0;
        check(c, pct, charging);
    }

    public static synchronized void check(Context c, int pct, boolean charging) {
        if (pct < 0) return;
        SharedPreferences p = Prefs.get(c);
        boolean f80 = p.getBoolean(K_80, false);
        boolean f81 = p.getBoolean(K_81, false);

        // New session: unplugged, or level dropped well below threshold (must have discharged)
        if (!charging || pct < 78) {
            if (f80 || f81) p.edit().putBoolean(K_80, false).putBoolean(K_81, false).apply();
            return;
        }

        if (pct >= 81 && !f81) {
            // Plugged in above 80 or crossed 80: one warning covers both thresholds
            p.edit().putBoolean(K_81, true).putBoolean(K_80, true).apply();
            post(c, NOTIF_81, "Battery above 80% while charging",
                    "At " + pct + "%. Keeping it charging past 80% can reduce battery longevity. Unplug when you can.");
            vibrate(c, new long[]{0, 350, 200, 350, 200, 350});
        } else if (pct >= 80 && !f80) {
            p.edit().putBoolean(K_80, true).apply();
            post(c, NOTIF_80, "Battery at 80% — stop charging",
                    "Unplug now to protect battery health.");
            vibrate(c, new long[]{0, 400, 200, 400});
        }
    }

    private static void ensureChannel(Context c) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return;
        NotificationManager nm = c.getSystemService(NotificationManager.class);
        if (nm == null || nm.getNotificationChannel(CHANNEL_ID) != null) return;
        NotificationChannel ch = new NotificationChannel(CHANNEL_ID, "Charge alerts",
                NotificationManager.IMPORTANCE_HIGH);
        ch.setDescription("80% stop-charging alert and over-80% warning");
        ch.enableVibration(false); // vibration is done explicitly, once
        nm.createNotificationChannel(ch);
    }

    @SuppressWarnings("deprecation")
    private static void post(Context c, int id, String title, String text) {
        try {
            ensureChannel(c);
            PendingIntent pi = PendingIntent.getActivity(c, 0,
                    new Intent(c, MainActivity.class),
                    PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
            Notification.Builder b = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O
                    ? new Notification.Builder(c, CHANNEL_ID)
                    : new Notification.Builder(c)
                        .setPriority(Notification.PRIORITY_HIGH)
                        .setDefaults(Notification.DEFAULT_SOUND);
            Notification n = b.setContentTitle(title)
                    .setContentText(text)
                    .setStyle(new Notification.BigTextStyle().bigText(text))
                    .setSmallIcon(R.drawable.ic_battery)
                    .setContentIntent(pi)
                    .setAutoCancel(true)
                    .build();
            NotificationManager nm = (NotificationManager) c.getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm != null) nm.notify(id, n);
        } catch (Exception ignored) {
        }
    }

    @SuppressWarnings("deprecation")
    private static void vibrate(Context c, long[] pattern) {
        try {
            Vibrator v = (Vibrator) c.getSystemService(Context.VIBRATOR_SERVICE);
            if (v == null || !v.hasVibrator()) return;
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                v.vibrate(VibrationEffect.createWaveform(pattern, -1));
            } else {
                v.vibrate(pattern, -1);
            }
        } catch (Exception ignored) {
        }
    }
}
