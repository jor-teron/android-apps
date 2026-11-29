package com.buttonfix.app;

import android.annotation.SuppressLint;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.app.admin.DevicePolicyManager;
import android.content.BroadcastReceiver;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.hardware.Sensor;
import android.hardware.SensorEvent;
import android.hardware.SensorEventListener;
import android.hardware.SensorManager;
import android.media.AudioManager;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.PowerManager;
import android.os.SystemClock;
import android.telephony.TelephonyManager;
import android.widget.Toast;

/**
 * "Screen wake" foreground service. Hosts:
 *  - shake to wake
 *  - proximity wake (5 modes)
 *  - cover to turn screen off (far->near + hold, screen-on only)
 *  - battery listener for charge alerts
 */
public class ShakeWakeService extends Service implements SensorEventListener {

    public static final String ACTION_START = "com.buttonfix.app.SHAKE_START";
    public static final String ACTION_STOP = "com.buttonfix.app.SHAKE_STOP";
    public static final String ACTION_UPDATE = "com.buttonfix.app.WAKE_UPDATE";

    private static final String CHANNEL_ID = "shake_wake";
    private static final int NOTIF_ID = 42;
    private static final long SHAKE_COOLDOWN_MS = 1500L;
    private static final long PROX_COOLDOWN_MS = 1200L;
    private static final long WAKE_MS = 5000L;
    private static final float FACE_UP_Z_G = 0.7f;
    /** Cover-off ignored this long after the screen turns on / wakes. */
    private static final long COVER_IGNORE_AFTER_ON_MS = 3000L;
    /** First near->far within this window after a cover-off won't wake (that's the hand lifting). */
    private static final long COVER_UNCOVER_SUPPRESS_MS = 8000L;

    private SensorManager sensorManager;
    private Sensor accelerometer;
    private Sensor proximity;
    private PowerManager powerManager;
    private PowerManager.WakeLock wakeLock;
    private final Handler handler = new Handler(Looper.getMainLooper());

    private boolean shakeEnabled;
    private boolean proxEnabled;
    private boolean coverEnabled;
    private float shakeThresholdG = Prefs.DEFAULT_SHAKE_G;
    private int proxMode = Prefs.MODE_NEAR_TO_FAR;
    private long doubleWindowMs = Prefs.DEFAULT_DOUBLE_WINDOW_MS;
    private long coverHoldMs = Prefs.DEFAULT_COVER_HOLD_MS;

    private boolean accelRegistered;
    private boolean proxRegistered;
    private long lastShakeMs = 0L;
    private long lastProxWakeMs = 0L;

    private boolean lastNear = false;
    private boolean haveProxSample = false;
    private float proxMax = 5f;
    private long lastNearToFarMs = 0L;
    private int nearToFarCount = 0;
    private long lastFarToNearMs = 0L;
    private int farToNearCount = 0;
    private float lastZg = 1f;

    private long screenOnAtMs = 0L;
    private long coverLockedAtMs = -1L;
    private boolean coverPending = false;
    private boolean lockHelpShown = false;

    public static boolean isRunning = false;

    // ---------- Battery (charge alerts) ----------
    private boolean batteryRegistered = false;
    private final BroadcastReceiver batteryReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            ChargeAlerts.checkFromIntent(context, intent);
        }
    };

    // ---------- Screen on/off ----------
    private boolean screenRegistered = false;
    private final BroadcastReceiver screenReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            String a = intent.getAction();
            if (Intent.ACTION_SCREEN_ON.equals(a) || Intent.ACTION_USER_PRESENT.equals(a)) {
                screenOnAtMs = SystemClock.elapsedRealtime();
            } else if (Intent.ACTION_SCREEN_OFF.equals(a)) {
                cancelCover();
            }
            applyListeners(); // cover-only mode drops the proximity sensor while screen is off
        }
    };

    private final Runnable coverRunnable = this::onCoverHoldElapsed;

    @Override
    public void onCreate() {
        super.onCreate();
        sensorManager = (SensorManager) getSystemService(Context.SENSOR_SERVICE);
        if (sensorManager != null) {
            accelerometer = sensorManager.getDefaultSensor(Sensor.TYPE_ACCELEROMETER);
            proximity = sensorManager.getDefaultSensor(Sensor.TYPE_PROXIMITY);
            if (proximity != null) proxMax = Math.max(proximity.getMaximumRange(), 1f);
        }
        powerManager = (PowerManager) getSystemService(Context.POWER_SERVICE);
        if (powerManager != null) {
            int flags = PowerManager.SCREEN_BRIGHT_WAKE_LOCK | PowerManager.ACQUIRE_CAUSES_WAKEUP;
            wakeLock = powerManager.newWakeLock(flags, "ButtonFix:ShakeWake");
            wakeLock.setReferenceCounted(false);
        }
        screenOnAtMs = SystemClock.elapsedRealtime();
        createChannel();
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        String action = intent != null ? intent.getAction() : ACTION_START;
        if (ACTION_STOP.equals(action)) {
            shutdown();
            return START_NOT_STICKY;
        }

        loadPrefs();
        if (!shakeEnabled && !proxEnabled && !coverEnabled) {
            shutdown();
            return START_NOT_STICKY;
        }

        startForeground(NOTIF_ID, buildNotification());
        registerScreen();
        registerBattery();
        applyListeners();
        isRunning = true;
        if (ACTION_UPDATE.equals(action)) {
            NotificationManager nm = getSystemService(NotificationManager.class);
            if (nm != null) nm.notify(NOTIF_ID, buildNotification());
        }
        return START_STICKY;
    }

    private void shutdown() {
        stopAll();
        stopForeground(STOP_FOREGROUND_REMOVE);
        isRunning = false;
        stopSelf();
    }

    private void loadPrefs() {
        SharedPreferences p = Prefs.get(this);
        shakeEnabled = p.getBoolean(Prefs.KEY_SHAKE, false);
        proxEnabled = p.getBoolean(Prefs.KEY_PROX, false);
        coverEnabled = p.getBoolean(Prefs.KEY_COVER_OFF, false);
        shakeThresholdG = Math.max(1f, Math.min(5f, p.getFloat(Prefs.KEY_SHAKE_G, Prefs.DEFAULT_SHAKE_G)));
        int mode = p.getInt(Prefs.KEY_PROX_MODE, Prefs.MODE_NEAR_TO_FAR);
        // Conflict rule enforced here too: far->near wake modes run as their near->far twin
        proxMode = coverEnabled ? Prefs.coverSafeMode(mode) : mode;
        doubleWindowMs = Math.max(600, Math.min(3000,
                p.getInt(Prefs.KEY_DOUBLE_WINDOW_MS, Prefs.DEFAULT_DOUBLE_WINDOW_MS)));
        coverHoldMs = Math.max(500, Math.min(2000,
                p.getInt(Prefs.KEY_COVER_HOLD_MS, Prefs.DEFAULT_COVER_HOLD_MS)));
        if (!coverEnabled) cancelCover();
    }

    private boolean isScreenOn() {
        return powerManager == null || powerManager.isInteractive();
    }

    /** Registers exactly the sensors the enabled features need right now. */
    private void applyListeners() {
        if (sensorManager == null) return;
        boolean needAccel = accelerometer != null && (shakeEnabled
                || (proxEnabled && proxMode == Prefs.MODE_NEAR_TO_FAR_FACE_UP));
        boolean needProx = proximity != null
                && (proxEnabled || (coverEnabled && isScreenOn()));

        if (needAccel == accelRegistered && needProx == proxRegistered) return;

        sensorManager.unregisterListener(this);
        accelRegistered = false;
        proxRegistered = false;
        if (needAccel) {
            sensorManager.registerListener(this, accelerometer, SensorManager.SENSOR_DELAY_GAME);
            accelRegistered = true;
        }
        if (needProx) {
            haveProxSample = false; // first reading after (re)register just sets the baseline
            sensorManager.registerListener(this, proximity, SensorManager.SENSOR_DELAY_FASTEST);
            proxRegistered = true;
        }
    }

    private void registerBattery() {
        if (batteryRegistered) return;
        try {
            registerReceiver(batteryReceiver, new IntentFilter(Intent.ACTION_BATTERY_CHANGED));
            batteryRegistered = true;
        } catch (Exception ignored) {
        }
    }

    private void registerScreen() {
        if (screenRegistered) return;
        IntentFilter f = new IntentFilter();
        f.addAction(Intent.ACTION_SCREEN_ON);
        f.addAction(Intent.ACTION_SCREEN_OFF);
        f.addAction(Intent.ACTION_USER_PRESENT);
        try {
            registerReceiver(screenReceiver, f);
            screenRegistered = true;
        } catch (Exception ignored) {
        }
    }

    private void stopAll() {
        cancelCover();
        if (batteryRegistered) {
            try { unregisterReceiver(batteryReceiver); } catch (Exception ignored) { }
            batteryRegistered = false;
        }
        if (screenRegistered) {
            try { unregisterReceiver(screenReceiver); } catch (Exception ignored) { }
            screenRegistered = false;
        }
        if (sensorManager != null && (accelRegistered || proxRegistered)) {
            sensorManager.unregisterListener(this);
        }
        accelRegistered = false;
        proxRegistered = false;
        if (wakeLock != null && wakeLock.isHeld()) wakeLock.release();
    }

    // ---------- Sensors ----------
    @Override
    public void onSensorChanged(SensorEvent event) {
        int type = event.sensor.getType();
        if (type == Sensor.TYPE_ACCELEROMETER) {
            float gX = event.values[0] / SensorManager.GRAVITY_EARTH;
            float gY = event.values[1] / SensorManager.GRAVITY_EARTH;
            float gZ = event.values[2] / SensorManager.GRAVITY_EARTH;
            lastZg = gZ;
            if (shakeEnabled) {
                float gForce = (float) Math.sqrt(gX * gX + gY * gY + gZ * gZ);
                if (gForce >= shakeThresholdG) {
                    long now = SystemClock.elapsedRealtime();
                    if (now - lastShakeMs >= SHAKE_COOLDOWN_MS) {
                        lastShakeMs = now;
                        wakeScreen();
                    }
                }
            }
        } else if (type == Sensor.TYPE_PROXIMITY) {
            handleProximity(event.values[0]);
        }
    }

    private void handleProximity(float distance) {
        boolean near = distance < proxMax * 0.5f;
        if (!haveProxSample) {
            lastNear = near;
            haveProxSample = true;
            return;
        }
        if (near == lastNear) return;

        boolean wasNear = lastNear;
        lastNear = near;
        long now = SystemClock.elapsedRealtime();
        boolean nearToFar = wasNear && !near;
        boolean farToNear = !wasNear && near;

        // --- Cover to turn screen off ---
        if (coverEnabled) {
            if (farToNear) maybeStartCover(now);
            else cancelCover();
        }

        if (!proxEnabled) return;

        // Lifting the hand right after a cover-off must not wake the screen again
        if (nearToFar && coverLockedAtMs >= 0) {
            boolean recent = now - coverLockedAtMs <= COVER_UNCOVER_SUPPRESS_MS;
            coverLockedAtMs = -1L;
            if (recent) return;
        }

        switch (proxMode) {
            case Prefs.MODE_FAR_TO_NEAR:
                if (farToNear) tryProxWake(now);
                break;
            case Prefs.MODE_DOUBLE_NEAR_TO_FAR:
                if (nearToFar) {
                    if (now - lastNearToFarMs <= doubleWindowMs) nearToFarCount++;
                    else nearToFarCount = 1;
                    lastNearToFarMs = now;
                    if (nearToFarCount >= 2) {
                        nearToFarCount = 0;
                        tryProxWake(now);
                    }
                }
                break;
            case Prefs.MODE_DOUBLE_FAR_TO_NEAR:
                if (farToNear) {
                    if (now - lastFarToNearMs <= doubleWindowMs) farToNearCount++;
                    else farToNearCount = 1;
                    lastFarToNearMs = now;
                    if (farToNearCount >= 2) {
                        farToNearCount = 0;
                        tryProxWake(now);
                    }
                }
                break;
            case Prefs.MODE_NEAR_TO_FAR_FACE_UP:
                if (nearToFar && lastZg >= FACE_UP_Z_G) tryProxWake(now);
                break;
            case Prefs.MODE_NEAR_TO_FAR:
            default:
                if (nearToFar) tryProxWake(now);
                break;
        }
    }

    // ---------- Cover to turn screen off ----------
    private boolean coverBlocked(long now) {
        return !isScreenOn()
                || now - screenOnAtMs < COVER_IGNORE_AFTER_ON_MS
                || inCall();
    }

    private void maybeStartCover(long now) {
        cancelCover();
        if (coverBlocked(now)) return;
        coverPending = true;
        handler.postDelayed(coverRunnable, coverHoldMs);
    }

    private void cancelCover() {
        coverPending = false;
        handler.removeCallbacks(coverRunnable);
    }

    private void onCoverHoldElapsed() {
        if (!coverPending) return;
        coverPending = false;
        long now = SystemClock.elapsedRealtime();
        if (!coverEnabled || !lastNear || coverBlocked(now)) return;
        turnScreenOff();
    }

    private void turnScreenOff() {
        // A held bright wake lock (from shake/prox wake) would keep the screen on
        if (wakeLock != null && wakeLock.isHeld()) {
            try { wakeLock.release(); } catch (Exception ignored) { }
        }
        boolean ok = ScrollAccessibilityService.performLockScreen();   // API 28+, needs a11y on
        if (!ok) {
            DevicePolicyManager dpm = (DevicePolicyManager) getSystemService(DEVICE_POLICY_SERVICE);
            ComponentName admin = new ComponentName(this, LockDeviceAdminReceiver.class);
            if (dpm != null && dpm.isAdminActive(admin)) {
                try {
                    dpm.lockNow();
                    ok = true;
                } catch (Exception ignored) {
                }
            }
        }
        if (ok) {
            coverLockedAtMs = SystemClock.elapsedRealtime();
        } else if (!lockHelpShown) {
            lockHelpShown = true;
            Toast.makeText(this,
                    "Cover to turn off: enable the ButtonFix accessibility service (or Lock Device Admin)",
                    Toast.LENGTH_LONG).show();
        }
    }

    /** True during a call, VoIP call, or while ringing. No phone permission needed. */
    @SuppressLint("MissingPermission")
    private boolean inCall() {
        AudioManager am = (AudioManager) getSystemService(AUDIO_SERVICE);
        if (am != null) {
            int m = am.getMode();
            if (m == AudioManager.MODE_IN_CALL || m == AudioManager.MODE_IN_COMMUNICATION
                    || m == AudioManager.MODE_RINGTONE) {
                return true;
            }
        }
        // getCallState() needs READ_PHONE_STATE on API 31+, so only use it below that
        if (Build.VERSION.SDK_INT < 31) {
            try {
                TelephonyManager tm = (TelephonyManager) getSystemService(TELEPHONY_SERVICE);
                if (tm != null && tm.getCallState() != TelephonyManager.CALL_STATE_IDLE) return true;
            } catch (Exception ignored) {
            }
        }
        return false;
    }

    // ---------- Wake ----------
    private void tryProxWake(long now) {
        if (now - lastProxWakeMs < PROX_COOLDOWN_MS) return;
        lastProxWakeMs = now;
        wakeScreen();
    }

    private void wakeScreen() {
        if (wakeLock == null) return;
        try {
            if (!isScreenOn()) screenOnAtMs = SystemClock.elapsedRealtime();
            if (wakeLock.isHeld()) wakeLock.release();
            wakeLock.acquire(WAKE_MS);
        } catch (Exception ignored) {
        }
    }

    @Override
    public void onAccuracyChanged(Sensor sensor, int accuracy) { }

    // ---------- Notification ----------
    private void createChannel() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return;
        NotificationChannel channel = new NotificationChannel(
                CHANNEL_ID, getString(R.string.shake_notification_title),
                NotificationManager.IMPORTANCE_LOW);
        channel.setShowBadge(false);
        NotificationManager nm = getSystemService(NotificationManager.class);
        if (nm != null) nm.createNotificationChannel(channel);
    }

    private Notification buildNotification() {
        PendingIntent pi = PendingIntent.getActivity(this, 0,
                new Intent(this, MainActivity.class),
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        StringBuilder sb = new StringBuilder();
        if (shakeEnabled) sb.append("Shake");
        if (proxEnabled) sb.append(sb.length() > 0 ? " · " : "").append("Proximity wake");
        if (coverEnabled) sb.append(sb.length() > 0 ? " · " : "").append("Cover to turn off");
        String text = sb.length() > 0 ? sb + " active" : getString(R.string.shake_notification_text);

        Notification.Builder b = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O
                ? new Notification.Builder(this, CHANNEL_ID)
                : new Notification.Builder(this);
        return b.setContentTitle(getString(R.string.shake_notification_title))
                .setContentText(text)
                .setSmallIcon(R.drawable.ic_battery)
                .setContentIntent(pi)
                .setOngoing(true)
                .setPriority(Notification.PRIORITY_LOW)
                .build();
    }

    @Override
    public void onDestroy() {
        stopAll();
        isRunning = false;
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }
}
