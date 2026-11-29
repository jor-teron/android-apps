package com.buttonfix.app;

import android.accessibilityservice.AccessibilityService;
import android.accessibilityservice.GestureDescription;
import android.content.Intent;
import android.graphics.Path;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.util.DisplayMetrics;
import android.view.accessibility.AccessibilityEvent;
import android.view.accessibility.AccessibilityNodeInfo;

/**
 * Injects vertical scroll gestures when WaveCameraService reports a hand wave.
 * Camera runs only while wave-scroll pref is on and this service is connected.
 */
public class ScrollAccessibilityService extends AccessibilityService {

    public static volatile boolean isConnected = false;
    private static ScrollAccessibilityService instance;

    private final Handler handler = new Handler(Looper.getMainLooper());
    private long lastGestureMs = 0L;

    public static ScrollAccessibilityService getInstance() {
        return instance;
    }

    public static boolean performBack() {
        ScrollAccessibilityService s = instance;
        if (s == null) return false;
        return s.performGlobalAction(GLOBAL_ACTION_BACK);
    }

    /** Turns the screen off like the power key (API 28+). False if service not connected. */
    public static boolean performLockScreen() {
        ScrollAccessibilityService s = instance;
        if (s == null || Build.VERSION.SDK_INT < 28) return false;
        return s.performGlobalAction(GLOBAL_ACTION_LOCK_SCREEN);
    }

    public static boolean performRecents() {
        ScrollAccessibilityService s = instance;
        if (s == null) return false;
        return s.performGlobalAction(GLOBAL_ACTION_RECENTS);
    }


    public static boolean isAccessibilityEnabled(android.content.Context ctx) {
        String expected = ctx.getPackageName() + "/" + ScrollAccessibilityService.class.getCanonicalName();
        try {
            int enabled = android.provider.Settings.Secure.getInt(
                    ctx.getContentResolver(),
                    android.provider.Settings.Secure.ACCESSIBILITY_ENABLED, 0);
            if (enabled != 1) return false;
            String services = android.provider.Settings.Secure.getString(
                    ctx.getContentResolver(),
                    android.provider.Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES);
            if (services == null) return false;
            for (String s : services.split(":")) {
                if (expected.equalsIgnoreCase(s)) return true;
            }
        } catch (Exception ignored) {
        }
        return false;
    }

    @Override
    protected void onServiceConnected() {
        super.onServiceConnected();
        instance = this;
        isConnected = true;
        WaveCameraService.setListener(direction -> handler.post(() -> onWave(direction)));
        syncCamera();
    }

    @Override
    public void onAccessibilityEvent(AccessibilityEvent event) {
        // Not used for filtering; gestures are camera-driven
    }

    @Override
    public void onInterrupt() { }

    @Override
    public boolean onUnbind(Intent intent) {
        isConnected = false;
        instance = null;
        WaveCameraService.setListener(null);
        stopCamera();
        return super.onUnbind(intent);
    }

    @Override
    public void onDestroy() {
        isConnected = false;
        instance = null;
        WaveCameraService.setListener(null);
        stopCamera();
        super.onDestroy();
    }

    /** Called from MainActivity after toggle / permission. */
    public static void requestSync(android.content.Context ctx) {
        ScrollAccessibilityService svc = instance;
        if (svc != null) svc.syncCamera();
        else {
            // If service not connected, ensure camera stopped
            Intent i = new Intent(ctx, WaveCameraService.class);
            i.setAction(WaveCameraService.ACTION_STOP);
            try { ctx.startService(i); } catch (Exception ignored) { }
        }
    }

    private void syncCamera() {
        boolean want = Prefs.get(this).getBoolean(Prefs.KEY_WAVE_SCROLL, false);
        if (want && isConnected) {
            startCamera();
        } else {
            stopCamera();
        }
    }

    private void startCamera() {
        Intent i = new Intent(this, WaveCameraService.class);
        i.setAction(WaveCameraService.ACTION_START);
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                startForegroundService(i);
            } else {
                startService(i);
            }
        } catch (Exception ignored) {
        }
    }

    private void stopCamera() {
        Intent i = new Intent(this, WaveCameraService.class);
        i.setAction(WaveCameraService.ACTION_STOP);
        try {
            startService(i);
            stopService(i);
        } catch (Exception ignored) {
        }
    }

    private void onWave(int direction) {
        if (!Prefs.get(this).getBoolean(Prefs.KEY_WAVE_SCROLL, false)) return;
        long now = android.os.SystemClock.elapsedRealtime();
        if (now - lastGestureMs < 700L) return;
        lastGestureMs = now;

        // Try node ACTION_SCROLL first on focused/scrollable window, else inject swipe
        if (!tryNodeScroll(direction)) {
            injectSwipe(direction);
        }
    }

    private boolean tryNodeScroll(int direction) {
        AccessibilityNodeInfo root = getRootInActiveWindow();
        if (root == null) return false;
        try {
            AccessibilityNodeInfo scrollable = findScrollable(root);
            if (scrollable == null) return false;
            int action = direction > 0
                    ? AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD  // wave up → content up
                    : AccessibilityNodeInfo.ACTION_SCROLL_FORWARD;
            boolean ok = scrollable.performAction(action);
            scrollable.recycle();
            return ok;
        } catch (Exception e) {
            return false;
        } finally {
            try { root.recycle(); } catch (Exception ignored) { }
        }
    }

    private AccessibilityNodeInfo findScrollable(AccessibilityNodeInfo node) {
        if (node == null) return null;
        if (node.isScrollable()) return AccessibilityNodeInfo.obtain(node);
        for (int i = 0; i < node.getChildCount(); i++) {
            AccessibilityNodeInfo child = node.getChild(i);
            if (child == null) continue;
            AccessibilityNodeInfo found = findScrollable(child);
            child.recycle();
            if (found != null) return found;
        }
        return null;
    }

    private void injectSwipe(int direction) {
        DisplayMetrics dm = getResources().getDisplayMetrics();
        float cx = dm.widthPixels * 0.5f;
        float midY = dm.heightPixels * 0.5f;
        float dist = dm.heightPixels * 0.28f;
        // direction +1 (wave up): finger swipe up; -1: finger swipe down
        float yStart = direction > 0 ? midY + dist * 0.5f : midY - dist * 0.5f;
        float yEnd = direction > 0 ? midY - dist * 0.5f : midY + dist * 0.5f;

        Path path = new Path();
        path.moveTo(cx, yStart);
        path.lineTo(cx, yEnd);
        GestureDescription.StrokeDescription stroke =
                new GestureDescription.StrokeDescription(path, 0, 280);
        GestureDescription gesture = new GestureDescription.Builder()
                .addStroke(stroke)
                .build();
        dispatchGesture(gesture, null, null);
    }
}
