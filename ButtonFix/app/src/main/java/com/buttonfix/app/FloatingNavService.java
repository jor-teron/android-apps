package com.buttonfix.app;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.ServiceInfo;
import android.graphics.PixelFormat;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.SystemClock;
import android.util.DisplayMetrics;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.ImageView;

/**
 * Floating circle-dot overlay. Single tap = Back, double tap = Recents.
 * Snaps to screen edge only if released within ~50dp of an edge.
 */
public class FloatingNavService extends Service {

    public static final String ACTION_SHOW = "com.buttonfix.app.FLOAT_SHOW";
    public static final String ACTION_HIDE = "com.buttonfix.app.FLOAT_HIDE";
    public static final String ACTION_UPDATE = "com.buttonfix.app.FLOAT_UPDATE";

    private static final String CHANNEL_ID = "float_nav";
    private static final int NOTIF_ID = 44;
    private static final long DOUBLE_TAP_MS = 280L;
    private static final int SNAP_DP = 50;

    public static volatile boolean isRunning = false;

    private WindowManager windowManager;
    private View overlayView;
    private WindowManager.LayoutParams params;
    private final Handler handler = new Handler(Looper.getMainLooper());

    private int sizePx;
    private float density;
    private int snapPx;
    private int screenW;
    private int screenH;

    private float downRawX, downRawY;
    private int startX, startY;
    private boolean moved;
    private long lastTapMs = 0L;
    private final Runnable singleTapRunnable = () -> {
        ScrollAccessibilityService.performBack();
    };

    @Override
    public void onCreate() {
        super.onCreate();
        windowManager = (WindowManager) getSystemService(WINDOW_SERVICE);
        createChannel();
        density = getResources().getDisplayMetrics().density;
        snapPx = Math.round(SNAP_DP * density);
        updateScreenSize();
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        String action = intent != null ? intent.getAction() : ACTION_SHOW;
        if (ACTION_HIDE.equals(action)) {
            removeOverlay();
            stopForeground(STOP_FOREGROUND_REMOVE);
            isRunning = false;
            stopSelf();
            return START_NOT_STICKY;
        }

        if (!SettingsCanDraw()) {
            stopSelf();
            return START_NOT_STICKY;
        }

        Notification n = buildNotification();
        if (Build.VERSION.SDK_INT >= 34) {
            startForeground(NOTIF_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE);
        } else {
            startForeground(NOTIF_ID, n);
        }
        isRunning = true;

        if (ACTION_UPDATE.equals(action) && overlayView != null) {
            applyStyleFromPrefs();
            try {
                windowManager.updateViewLayout(overlayView, params);
            } catch (Exception ignored) {
            }
        } else {
            showOverlay();
        }
        return START_STICKY;
    }

    private boolean SettingsCanDraw() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            return android.provider.Settings.canDrawOverlays(this);
        }
        return true;
    }

    private void updateScreenSize() {
        DisplayMetrics dm = new DisplayMetrics();
        windowManager.getDefaultDisplay().getRealMetrics(dm);
        screenW = dm.widthPixels;
        screenH = dm.heightPixels;
    }

    private void showOverlay() {
        if (overlayView != null) {
            applyStyleFromPrefs();
            try {
                windowManager.updateViewLayout(overlayView, params);
            } catch (Exception ignored) {
            }
            return;
        }
        updateScreenSize();
        SharedPreferences p = Prefs.get(this);
        int sizeDp = p.getInt(Prefs.KEY_FLOAT_SIZE_DP, Prefs.DEFAULT_FLOAT_SIZE_DP);
        sizeDp = Math.max(24, Math.min(72, sizeDp));
        sizePx = Math.round(sizeDp * density);
        int alphaPct = p.getInt(Prefs.KEY_FLOAT_ALPHA, Prefs.DEFAULT_FLOAT_ALPHA);
        alphaPct = Math.max(20, Math.min(100, alphaPct));

        FrameLayout root = new FrameLayout(this);
        ImageView dot = new ImageView(this);
        dot.setImageResource(R.drawable.bg_nav_dot);
        dot.setAlpha(alphaPct / 100f);
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(sizePx, sizePx);
        root.addView(dot, lp);
        root.setContentDescription("ButtonFix nav: tap Back, double-tap Recents");

        int type = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O
                ? WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
                : WindowManager.LayoutParams.TYPE_PHONE;

        params = new WindowManager.LayoutParams(
                sizePx, sizePx,
                type,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                        | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                        | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                PixelFormat.TRANSLUCENT
        );
        params.gravity = Gravity.TOP | Gravity.START;

        if (p.getBoolean(Prefs.KEY_FLOAT_POS_SET, false)) {
            params.x = p.getInt(Prefs.KEY_FLOAT_X, screenW - sizePx - 24);
            params.y = p.getInt(Prefs.KEY_FLOAT_Y, screenH / 3);
        } else {
            params.x = screenW - sizePx - Math.round(16 * density);
            params.y = screenH / 3;
        }
        clampPosition();

        root.setOnTouchListener(this::onTouch);
        overlayView = root;
        try {
            windowManager.addView(overlayView, params);
        } catch (Exception e) {
            overlayView = null;
            stopSelf();
        }
    }

    private void applyStyleFromPrefs() {
        if (overlayView == null || params == null) return;
        SharedPreferences p = Prefs.get(this);
        int sizeDp = Math.max(24, Math.min(72,
                p.getInt(Prefs.KEY_FLOAT_SIZE_DP, Prefs.DEFAULT_FLOAT_SIZE_DP)));
        sizePx = Math.round(sizeDp * density);
        int alphaPct = Math.max(20, Math.min(100,
                p.getInt(Prefs.KEY_FLOAT_ALPHA, Prefs.DEFAULT_FLOAT_ALPHA)));
        params.width = sizePx;
        params.height = sizePx;
        if (overlayView instanceof FrameLayout) {
            FrameLayout fl = (FrameLayout) overlayView;
            if (fl.getChildCount() > 0) {
                View child = fl.getChildAt(0);
                FrameLayout.LayoutParams clp = (FrameLayout.LayoutParams) child.getLayoutParams();
                clp.width = sizePx;
                clp.height = sizePx;
                child.setLayoutParams(clp);
                child.setAlpha(alphaPct / 100f);
            }
        }
        clampPosition();
    }

    private boolean onTouch(View v, MotionEvent event) {
        switch (event.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                downRawX = event.getRawX();
                downRawY = event.getRawY();
                startX = params.x;
                startY = params.y;
                moved = false;
                handler.removeCallbacks(singleTapRunnable);
                return true;
            case MotionEvent.ACTION_MOVE: {
                float dx = event.getRawX() - downRawX;
                float dy = event.getRawY() - downRawY;
                if (Math.hypot(dx, dy) > Math.round(6 * density)) moved = true;
                params.x = startX + Math.round(dx);
                params.y = startY + Math.round(dy);
                clampPosition();
                try {
                    windowManager.updateViewLayout(overlayView, params);
                } catch (Exception ignored) {
                }
                return true;
            }
            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_CANCEL:
                if (moved) {
                    maybeSnapToEdge();
                    savePosition();
                } else {
                    handleTap();
                }
                return true;
        }
        return false;
    }

    private void handleTap() {
        long now = SystemClock.elapsedRealtime();
        if (now - lastTapMs <= DOUBLE_TAP_MS) {
            handler.removeCallbacks(singleTapRunnable);
            lastTapMs = 0L;
            ScrollAccessibilityService.performRecents();
        } else {
            lastTapMs = now;
            handler.postDelayed(singleTapRunnable, DOUBLE_TAP_MS + 20);
        }
    }

    /** Snap only if within snapPx of left/right/top/bottom edge. */
    private void maybeSnapToEdge() {
        updateScreenSize();
        int x = params.x;
        int y = params.y;
        int rightGap = screenW - (x + sizePx);
        int bottomGap = screenH - (y + sizePx);

        boolean nearLeft = x <= snapPx;
        boolean nearRight = rightGap <= snapPx;
        boolean nearTop = y <= snapPx;
        boolean nearBottom = bottomGap <= snapPx;

        if (!nearLeft && !nearRight && !nearTop && !nearBottom) {
            // free-float — no snap
            return;
        }

        // Prefer horizontal snap if closer to left/right than vertical, else vertical
        int distH = Math.min(nearLeft ? x : Integer.MAX_VALUE,
                nearRight ? rightGap : Integer.MAX_VALUE);
        int distV = Math.min(nearTop ? y : Integer.MAX_VALUE,
                nearBottom ? bottomGap : Integer.MAX_VALUE);

        if (distH <= distV) {
            if (nearLeft && (!nearRight || x <= rightGap)) params.x = 0;
            else if (nearRight) params.x = screenW - sizePx;
        } else {
            if (nearTop && (!nearBottom || y <= bottomGap)) params.y = 0;
            else if (nearBottom) params.y = screenH - sizePx;
        }
        clampPosition();
        try {
            windowManager.updateViewLayout(overlayView, params);
        } catch (Exception ignored) {
        }
    }

    private void clampPosition() {
        updateScreenSize();
        if (params.x < 0) params.x = 0;
        if (params.y < 0) params.y = 0;
        if (params.x > screenW - sizePx) params.x = Math.max(0, screenW - sizePx);
        if (params.y > screenH - sizePx) params.y = Math.max(0, screenH - sizePx);
    }

    private void savePosition() {
        Prefs.get(this).edit()
                .putBoolean(Prefs.KEY_FLOAT_POS_SET, true)
                .putInt(Prefs.KEY_FLOAT_X, params.x)
                .putInt(Prefs.KEY_FLOAT_Y, params.y)
                .apply();
    }

    private void removeOverlay() {
        handler.removeCallbacks(singleTapRunnable);
        if (overlayView != null && windowManager != null) {
            try {
                windowManager.removeView(overlayView);
            } catch (Exception ignored) {
            }
        }
        overlayView = null;
    }

    private void createChannel() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return;
        NotificationChannel ch = new NotificationChannel(
                CHANNEL_ID,
                getString(R.string.float_nav_notif_title),
                NotificationManager.IMPORTANCE_LOW);
        ch.setShowBadge(false);
        NotificationManager nm = getSystemService(NotificationManager.class);
        if (nm != null) nm.createNotificationChannel(ch);
    }

    private Notification buildNotification() {
        Intent open = new Intent(this, MainActivity.class);
        PendingIntent pi = PendingIntent.getActivity(
                this, 0, open,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        Notification.Builder b = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O
                ? new Notification.Builder(this, CHANNEL_ID)
                : new Notification.Builder(this);
        return b.setContentTitle(getString(R.string.float_nav_notif_title))
                .setContentText(getString(R.string.float_nav_notif_text))
                .setSmallIcon(R.drawable.ic_battery)
                .setContentIntent(pi)
                .setOngoing(true)
                .setPriority(Notification.PRIORITY_LOW)
                .build();
    }

    @Override
    public void onDestroy() {
        removeOverlay();
        isRunning = false;
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    public static void sync(Context ctx) {
        boolean on = Prefs.get(ctx).getBoolean(Prefs.KEY_FLOAT_NAV, false);
        Intent i = new Intent(ctx, FloatingNavService.class);
        if (on) {
            boolean canDraw = Build.VERSION.SDK_INT < Build.VERSION_CODES.M
                    || android.provider.Settings.canDrawOverlays(ctx);
            if (!canDraw) return;
            i.setAction(isRunning ? ACTION_UPDATE : ACTION_SHOW);
            try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    ctx.startForegroundService(i);
                } else {
                    ctx.startService(i);
                }
            } catch (Exception ignored) {
            }
        } else if (isRunning) {
            i.setAction(ACTION_HIDE);
            try {
                ctx.startService(i);
                ctx.stopService(i);
            } catch (Exception ignored) {
            }
        }
    }
}
