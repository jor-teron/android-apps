package com.jor.hudspeedo;

import android.Manifest;
import android.app.Activity;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.location.Location;
import android.location.LocationListener;
import android.location.LocationManager;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.GestureDetector;
import android.view.MotionEvent;
import android.view.View;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.TextView;

public class HudActivity extends Activity implements LocationListener {
    private static final int GREEN = Color.rgb(0, 255, 0);
    private static final long STALE_MS = 3000;

    private FrameLayout hud;
    private TextView speedView, unitView;
    private View gpsDot;
    private LocationManager lm;
    private GestureDetector gestures;
    private final Handler handler = new Handler(Looper.getMainLooper());

    private long lastFixElapsed = 0;
    private float smoothedMs = -1;
    private boolean unitsMs, smoothing;

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        getWindow().getDecorView().setBackgroundColor(Color.BLACK);

        hud = new FrameLayout(this);
        hud.setBackgroundColor(Color.BLACK);
        Typeface seg = getResources().getFont(R.font.dseg7);

        speedView = new TextView(this);
        speedView.setTypeface(seg);
        speedView.setTextColor(GREEN);
        speedView.setGravity(Gravity.CENTER);
        speedView.setIncludeFontPadding(false);
        speedView.setMaxLines(1);
        hud.addView(speedView, new FrameLayout.LayoutParams(-1, -1, Gravity.CENTER));

        unitView = new TextView(this);
        unitView.setTextColor(GREEN);
        unitView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 22);
        FrameLayout.LayoutParams ulp = new FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM | Gravity.END);
        ulp.setMargins(0, 0, 40, 24);
        hud.addView(unitView, ulp);

        gpsDot = new View(this);
        FrameLayout.LayoutParams dlp = new FrameLayout.LayoutParams(28, 28, Gravity.TOP | Gravity.START);
        dlp.setMargins(32, 32, 0, 0);
        hud.addView(gpsDot, dlp);
        setDot(false);

        setContentView(hud);
        lm = (LocationManager) getSystemService(LOCATION_SERVICE);

        // Gestures are read in dispatchTouchEvent using window coordinates, which are NOT
        // affected by the mirror (scaleX=-1 on the HUD view), so directions always feel natural.
        gestures = new GestureDetector(this, new GestureDetector.SimpleOnGestureListener() {
            @Override public boolean onDown(MotionEvent e) { return true; }
            @Override public boolean onFling(MotionEvent e1, MotionEvent e2, float vx, float vy) {
                if (e1 == null) return false;
                float dx = e2.getRawX() - e1.getRawX(), dy = e2.getRawY() - e1.getRawY();
                if (Math.abs(dy) > Math.abs(dx) && dy < -120) { onSwipe(Swipe.UP); return true; }
                if (Math.abs(dx) > Math.abs(dy) && dx < -120) { onSwipe(Swipe.LEFT); return true; }
                return false;
            }
        });
    }

    enum Swipe { UP, LEFT }

    private void onSwipe(Swipe s) {
        switch (s) {
            case UP:
                startActivity(new Intent(this, SettingsActivity.class));
                overridePendingTransition(0, 0);
                break;
            case LEFT:
                // Reserved: OBD-II (Bluetooth) live data page — to be added in a later version.
                // startActivity(new Intent(this, ObdActivity.class));
                break;
        }
    }

    @Override public boolean dispatchTouchEvent(MotionEvent ev) {
        gestures.onTouchEvent(ev);
        return super.dispatchTouchEvent(ev);
    }

    @Override protected void onResume() {
        super.onResume();
        immersive();
        applyPrefs();
        smoothedMs = -1;
        if (checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION}, 1);
        } else startGps();
        handler.post(tick);
    }

    @Override protected void onPause() {
        super.onPause();
        handler.removeCallbacks(tick);
        try { lm.removeUpdates(this); } catch (Exception ignored) {}
    }

    @Override public void onRequestPermissionsResult(int rc, String[] p, int[] r) {
        if (r.length > 0 && r[0] == PackageManager.PERMISSION_GRANTED) startGps();
    }

    private void startGps() {
        try { lm.requestLocationUpdates(LocationManager.GPS_PROVIDER, 200, 0, this, Looper.getMainLooper()); }
        catch (SecurityException | IllegalArgumentException ignored) {}
    }

    private void applyPrefs() {
        SharedPreferences p = Prefs.get(this);
        unitsMs = p.getBoolean(Prefs.UNITS_MS, false);
        smoothing = p.getBoolean(Prefs.SMOOTH, true);
        boolean mirror = p.getBoolean(Prefs.MIRROR, true);
        int bright = p.getInt(Prefs.BRIGHT, 100);
        boolean night = p.getBoolean(Prefs.NIGHT, false);
        int size = p.getInt(Prefs.SIZE, 80); // percent of screen height

        hud.setScaleX(mirror ? -1f : 1f);
        WindowManager.LayoutParams lp = getWindow().getAttributes();
        lp.screenBrightness = Math.max(0.01f, bright / 100f);
        getWindow().setAttributes(lp);
        float a = night ? 0.4f : 1f;
        speedView.setAlpha(a); unitView.setAlpha(a); gpsDot.setAlpha(a);
        unitView.setText(unitsMs ? "m/s" : "km/h");

        int h = getResources().getDisplayMetrics().heightPixels;
        int w = getResources().getDisplayMetrics().widthPixels;
        float px = Math.min(Math.max(h, 1) , Math.max(w, 1)) * size / 100f * 0.75f;
        // keep 3 digits within width
        px = Math.min(px, Math.max(w, h) / 3.4f);
        speedView.setTextSize(TypedValue.COMPLEX_UNIT_PX, px);
    }

    private final Runnable tick = new Runnable() {
        @Override public void run() {
            boolean valid = lastFixElapsed > 0 && SystemClock.elapsedRealtime() - lastFixElapsed <= STALE_MS;
            setDot(valid);
            if (!valid) { speedView.setText("---"); smoothedMs = -1; }
            handler.postDelayed(this, 500);
        }
    };

    @Override public void onLocationChanged(Location loc) {
        lastFixElapsed = SystemClock.elapsedRealtime();
        float ms = loc.hasSpeed() ? loc.getSpeed() : 0f;
        if (smoothing && smoothedMs >= 0) smoothedMs = smoothedMs + 0.35f * (ms - smoothedMs);
        else smoothedMs = ms;
        float v = unitsMs ? smoothedMs : smoothedMs * 3.6f;
        if (v < 0.5f) v = 0;
        speedView.setText(String.valueOf(Math.round(v)));
        setDot(true);
    }

    @Override public void onProviderDisabled(String p) { lastFixElapsed = 0; }
    @Override public void onProviderEnabled(String p) {}
    @Override public void onStatusChanged(String p, int s, Bundle e) {}

    private void setDot(boolean ok) {
        GradientDrawable d = new GradientDrawable();
        d.setShape(GradientDrawable.OVAL);
        d.setColor(ok ? GREEN : Color.rgb(200, 0, 0));
        gpsDot.setBackground(d);
    }

    @Override public void onWindowFocusChanged(boolean f) { super.onWindowFocusChanged(f); if (f) immersive(); }

    private void immersive() {
        if (android.os.Build.VERSION.SDK_INT >= 30) {
            WindowInsetsController c = getWindow().getInsetsController();
            if (c != null) {
                c.hide(WindowInsets.Type.systemBars());
                c.setSystemBarsBehavior(WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE);
            }
        } else {
            getWindow().getDecorView().setSystemUiVisibility(View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
                | View.SYSTEM_UI_FLAG_FULLSCREEN | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                | View.SYSTEM_UI_FLAG_LAYOUT_STABLE | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION);
        }
    }
}
