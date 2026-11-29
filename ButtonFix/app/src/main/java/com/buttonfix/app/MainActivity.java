package com.buttonfix.app;

import android.Manifest;
import android.app.Activity;
import android.app.admin.DevicePolicyManager;
import android.content.BroadcastReceiver;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.graphics.drawable.GradientDrawable;
import android.media.AudioManager;
import android.net.Uri;
import android.os.BatteryManager;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.text.SpannableStringBuilder;
import android.text.Spanned;
import android.text.style.ForegroundColorSpan;
import android.provider.Settings;
import android.view.View;
import android.view.WindowManager;
import android.widget.AdapterView;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.CompoundButton;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.SeekBar;
import android.widget.Spinner;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

public class MainActivity extends Activity {

    private static final int REQ_NOTIFICATIONS = 1001;
    private static final int REQ_CAMERA = 1002;

    private static final String[] PROX_MODE_LABELS = new String[]{
            "Near→far",
            "Far→near",
            "Double near→far",
            "Double far→near",
            "Near→far + face-up*"
    };

    private View root, gradientOverlay;
    private ImageView chargeIcon;
    private TextView batteryPercent, chargeState;
    private TextView statRate, statCounter, statTemp, chargeWarning;
    private SeekBar seekBrightness, seekVolume, seekShakeG, seekDoubleMs, seekFloatSize, seekFloatAlpha;
    private TextView brightnessValue, volumeValue, shakeGValue, doubleMsValue, floatSizeValue, floatAlphaValue;
    private TextView brightnessHint, lockHint, waveHint, floatHint;
    private LinearLayout rowDoubleWindow;
    private Button btnGrantBrightness, btnLock, btnOpenA11y, btnOpenOverlay, btnFloatReset;
    private Switch swShake, swProx, swFloat, swWave, swCover;
    private SeekBar seekCoverHold;
    private TextView coverHoldValue, coverNote, coverLockHint;
    private LinearLayout rowCoverHold;
    private ArrayAdapter<String> proxModeAdapter;
    private Spinner spinnerProxMode;
    private TextView deviceModel, deviceManufacturer, deviceAndroid;

    private AudioManager audioManager;
    private DevicePolicyManager dpm;
    private ComponentName adminComponent;
    private SharedPreferences prefs;
    private Handler handler;
    private boolean isCharging = false;
    private boolean proxSpinnerReady = false;
    /** Suppresses switch listeners while we set state programmatically. */
    private boolean syncingSwitches = false;
    private int lastLevelPct = -1;
    /** 0 = grey (0-25%), 1 = cool (26-70%), 2 = orange (71-80%), 3 = red pulse (81-100%). */
    private int gradientBand = 1;
    private boolean firstRun = false;

    private static final int[][] PALETTES = {
            {0xFF3A3A3E, 0xFF6E6E74, 0xFF9E9EA4, 0xFF55555A},   // grey
            {0xFF00B8D4, 0xFF0D47A1, 0xFF1DE9B6, 0xFF2979FF},   // cool blues/teals
            {0xFFFF6D00, 0xFFFFAB40, 0xFFE65100, 0xFFFFD180},   // orange
            {0xFFD50000, 0xFFFF1744, 0xFF8E0000, 0xFFFF5252}    // red
    };

    private static int bandFor(int pct) {
        if (pct < 0) return 1;
        if (pct <= 25) return 0;
        if (pct <= 70) return 1;
        if (pct <= 80) return 2;
        return 3;
    }

    private final BroadcastReceiver batteryReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            updateBatteryUi(intent);
        }
    };

    private final Runnable statsRunnable = new Runnable() {
        @Override
        public void run() {
            updateStats(null);
            handler.postDelayed(this, 2000L);
        }
    };

    private final Runnable gradientShiftRunnable = new Runnable() {
        private int step = 0;
        @Override
        public void run() {
            if (!isCharging) return;
            step = (step + 10) % 360;
            applyMovingGradient(step);
            handler.postDelayed(this, 16L);
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_main);

        prefs = Prefs.get(this);
        handler = new Handler(Looper.getMainLooper());
        audioManager = (AudioManager) getSystemService(AUDIO_SERVICE);
        dpm = (DevicePolicyManager) getSystemService(DEVICE_POLICY_SERVICE);
        adminComponent = new ComponentName(this, LockDeviceAdminReceiver.class);

        applyFirstRunDefaults();
        migrateProxModeIfNeeded();
        bindViews();
        setupDeviceDetails();
        setupBrightness();
        setupVolume();
        setupLock();
        setupShake();
        setupProximity();
        setupCover();
        setupFloatingNav();
        setupWaveScroll();
        syncSwitchesFromPrefs();
        updateAdminHints();
        updateBrightnessPermissionUi();
        if (firstRun) {
            syncWakeService();
            requestNotifIfNeeded();
        }
    }

    /** Fresh install: Shake wake ON, nav dot OFF. Upgrades keep their saved prefs. */
    private void applyFirstRunDefaults() {
        if (!prefs.getAll().isEmpty()) return;
        firstRun = true;
        prefs.edit()
                .putBoolean(Prefs.KEY_SHAKE, true)
                .putBoolean(Prefs.KEY_FLOAT_NAV, false)
                .apply();
    }

    private void migrateProxModeIfNeeded() {
        int ver = prefs.getInt("prox_mode_schema", 0);
        if (ver < 1) {
            if (prefs.getInt(Prefs.KEY_PROX_MODE, Prefs.MODE_NEAR_TO_FAR) == 3) {
                prefs.edit().putInt(Prefs.KEY_PROX_MODE, Prefs.MODE_NEAR_TO_FAR_FACE_UP).apply();
            }
            prefs.edit().putInt("prox_mode_schema", 1).apply();
        }
    }

    private void bindViews() {
        root = findViewById(R.id.root);
        gradientOverlay = findViewById(R.id.gradientOverlay);
        chargeIcon = findViewById(R.id.chargeIcon);
        batteryPercent = findViewById(R.id.batteryPercent);
        chargeState = findViewById(R.id.chargeState);
        statRate = findViewById(R.id.statRate);
        chargeWarning = findViewById(R.id.chargeWarning);
        statCounter = findViewById(R.id.statCounter);
        statTemp = findViewById(R.id.statTemp);
        seekBrightness = findViewById(R.id.seekBrightness);
        seekVolume = findViewById(R.id.seekVolume);
        seekShakeG = findViewById(R.id.seekShakeG);
        seekDoubleMs = findViewById(R.id.seekDoubleMs);
        seekFloatSize = findViewById(R.id.seekFloatSize);
        seekFloatAlpha = findViewById(R.id.seekFloatAlpha);
        brightnessValue = findViewById(R.id.brightnessValue);
        volumeValue = findViewById(R.id.volumeValue);
        shakeGValue = findViewById(R.id.shakeGValue);
        doubleMsValue = findViewById(R.id.doubleMsValue);
        floatSizeValue = findViewById(R.id.floatSizeValue);
        floatAlphaValue = findViewById(R.id.floatAlphaValue);
        brightnessHint = findViewById(R.id.brightnessHint);
        lockHint = findViewById(R.id.lockHint);
        waveHint = findViewById(R.id.waveHint);
        floatHint = findViewById(R.id.floatHint);
        rowDoubleWindow = findViewById(R.id.rowDoubleWindow);
        btnGrantBrightness = findViewById(R.id.btnGrantBrightness);
        btnLock = findViewById(R.id.btnLock);
        btnOpenA11y = findViewById(R.id.btnOpenA11y);
        btnOpenOverlay = findViewById(R.id.btnOpenOverlay);
        btnFloatReset = findViewById(R.id.btnFloatReset);
        swShake = findViewById(R.id.swShake);
        swProx = findViewById(R.id.swProx);
        swFloat = findViewById(R.id.swFloat);
        swWave = findViewById(R.id.swWave);
        swCover = findViewById(R.id.swCover);
        seekCoverHold = findViewById(R.id.seekCoverHold);
        coverHoldValue = findViewById(R.id.coverHoldValue);
        coverNote = findViewById(R.id.coverNote);
        coverLockHint = findViewById(R.id.coverLockHint);
        rowCoverHold = findViewById(R.id.rowCoverHold);
        spinnerProxMode = findViewById(R.id.spinnerProxMode);
        deviceModel = findViewById(R.id.deviceModel);
        deviceManufacturer = findViewById(R.id.deviceManufacturer);
        deviceAndroid = findViewById(R.id.deviceAndroid);
    }

    private int color(int resId) {
        return getResources().getColor(resId, getTheme());
    }

    // ---------- Device ----------
    private void setupDeviceDetails() {
        deviceModel.setText("Model: " + Build.MODEL);
        deviceManufacturer.setText("Manufacturer: " + Build.MANUFACTURER);
        deviceAndroid.setText("Android: " + Build.VERSION.RELEASE + " (API " + Build.VERSION.SDK_INT + ")");
    }

    // ---------- Brightness ----------
    private void setupBrightness() {
        int current = 128;
        try {
            current = Settings.System.getInt(getContentResolver(), Settings.System.SCREEN_BRIGHTNESS);
        } catch (Settings.SettingNotFoundException ignored) {
        }
        seekBrightness.setMax(255);
        seekBrightness.setProgress(current);
        brightnessValue.setText(Math.round(current / 255f * 100f) + "%");
        seekBrightness.setOnSeekBarChangeListener(simpleSeek(
                (p, fromUser) -> {
                    brightnessValue.setText(Math.round(p / 255f * 100f) + "%");
                    if (fromUser) applyBrightness(p);
                },
                this::applyBrightness));
        btnGrantBrightness.setOnClickListener(v -> {
            startActivity(new Intent(Settings.ACTION_MANAGE_WRITE_SETTINGS,
                    Uri.parse("package:" + getPackageName())));
            Toast.makeText(this, "Allow ButtonFix to modify system settings", Toast.LENGTH_LONG).show();
        });
    }

    private void applyBrightness(int value) {
        WindowManager.LayoutParams lp = getWindow().getAttributes();
        lp.screenBrightness = Math.max(0.01f, value / 255f);
        getWindow().setAttributes(lp);
        if (Settings.System.canWrite(this)) {
            try {
                Settings.System.putInt(getContentResolver(),
                        Settings.System.SCREEN_BRIGHTNESS_MODE,
                        Settings.System.SCREEN_BRIGHTNESS_MODE_MANUAL);
                Settings.System.putInt(getContentResolver(), Settings.System.SCREEN_BRIGHTNESS, value);
            } catch (Exception e) {
                Toast.makeText(this, "Could not set system brightness", Toast.LENGTH_SHORT).show();
            }
        }
        updateBrightnessPermissionUi();
    }

    private void updateBrightnessPermissionUi() {
        boolean ok = Settings.System.canWrite(this);
        brightnessHint.setVisibility(ok ? View.GONE : View.VISIBLE);
        btnGrantBrightness.setVisibility(ok ? View.GONE : View.VISIBLE);
    }

    // ---------- Volume ----------
    private void setupVolume() {
        seekVolume.setMax(audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC));
        int cur = audioManager.getStreamVolume(AudioManager.STREAM_MUSIC);
        seekVolume.setProgress(cur);
        volumeValue.setText(String.valueOf(cur));
        seekVolume.setOnSeekBarChangeListener(simpleSeek(
                (p, fromUser) -> {
                    volumeValue.setText(String.valueOf(p));
                    if (fromUser) audioManager.setStreamVolume(AudioManager.STREAM_MUSIC, p, 0);
                }, null));
    }

    // ---------- Lock ----------
    private void setupLock() {
        btnLock.setOnClickListener(v -> {
            if (dpm != null && dpm.isAdminActive(adminComponent)) {
                dpm.lockNow();
            } else {
                lockHint.setVisibility(View.VISIBLE);
                Intent intent = new Intent(DevicePolicyManager.ACTION_ADD_DEVICE_ADMIN);
                intent.putExtra(DevicePolicyManager.EXTRA_DEVICE_ADMIN, adminComponent);
                intent.putExtra(DevicePolicyManager.EXTRA_ADD_EXPLANATION,
                        getString(R.string.device_admin_description));
                startActivity(intent);
            }
        });
    }

    private void updateAdminHints() {
        boolean active = dpm != null && dpm.isAdminActive(adminComponent);
        lockHint.setVisibility(active ? View.GONE : View.VISIBLE);
    }

    // ---------- Shake ----------
    private void setupShake() {
        swShake.setOnCheckedChangeListener(this::onShakeSwitch);
        float g = clamp(prefs.getFloat(Prefs.KEY_SHAKE_G, Prefs.DEFAULT_SHAKE_G), 1f, 5f);
        seekShakeG.setMax(40);
        seekShakeG.setProgress(Math.round((g - 1f) * 10f));
        shakeGValue.setText(String.format("%.1fG", g));
        seekShakeG.setOnSeekBarChangeListener(simpleSeek(
                (p, fromUser) -> {
                    float val = 1f + p / 10f;
                    shakeGValue.setText(String.format("%.1fG", val));
                    if (fromUser) {
                        prefs.edit().putFloat(Prefs.KEY_SHAKE_G, val).apply();
                        notifyWakeServiceUpdate();
                    }
                },
                p -> {
                    prefs.edit().putFloat(Prefs.KEY_SHAKE_G, 1f + p / 10f).apply();
                    notifyWakeServiceUpdate();
                }));
    }

    private void onShakeSwitch(CompoundButton b, boolean checked) {
        if (syncingSwitches) return;
        if (checked) requestNotifIfNeeded();
        prefs.edit().putBoolean(Prefs.KEY_SHAKE, checked).apply();
        syncWakeService();
    }

    // ---------- Proximity ----------
    private void setupProximity() {
        proxModeAdapter = new ArrayAdapter<String>(
                this, android.R.layout.simple_spinner_dropdown_item, PROX_MODE_LABELS) {
            @Override
            public boolean areAllItemsEnabled() {
                return false;
            }

            @Override
            public boolean isEnabled(int position) {
                return !(coverOn() && Prefs.isFarToNearMode(position));
            }

            @Override
            public View getDropDownView(int position, View convertView, android.view.ViewGroup parent) {
                View v = super.getDropDownView(position, convertView, parent);
                boolean enabled = isEnabled(position);
                v.setAlpha(enabled ? 1f : 0.35f);
                if (v instanceof TextView) {
                    ((TextView) v).setText(enabled ? PROX_MODE_LABELS[position]
                            : PROX_MODE_LABELS[position] + " (off: cover-to-off on)");
                }
                return v;
            }
        };
        spinnerProxMode.setAdapter(proxModeAdapter);
        int mode = prefs.getInt(Prefs.KEY_PROX_MODE, Prefs.MODE_NEAR_TO_FAR);
        if (mode < 0 || mode >= PROX_MODE_LABELS.length) mode = Prefs.MODE_NEAR_TO_FAR;
        if (coverOn()) {
            int safe = Prefs.coverSafeMode(mode);
            if (safe != mode) {
                mode = safe;
                prefs.edit().putInt(Prefs.KEY_PROX_MODE, mode).apply();
            }
        }
        spinnerProxMode.setSelection(mode);
        proxSpinnerReady = true;
        spinnerProxMode.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
            @Override
            public void onItemSelected(AdapterView<?> parent, View view, int position, long id) {
                if (!proxSpinnerReady) return;
                if (coverOn() && Prefs.isFarToNearMode(position)) {
                    // Should be blocked by the adapter; guard anyway
                    position = Prefs.coverSafeMode(position);
                    spinnerProxMode.setSelection(position);
                }
                prefs.edit().putInt(Prefs.KEY_PROX_MODE, position).apply();
                updateProxDetailVisibility();
                notifyWakeServiceUpdate();
            }
            @Override public void onNothingSelected(AdapterView<?> parent) { }
        });

        swProx.setOnCheckedChangeListener(this::onProxSwitch);

        int ms = Math.max(600, Math.min(3000,
                prefs.getInt(Prefs.KEY_DOUBLE_WINDOW_MS, Prefs.DEFAULT_DOUBLE_WINDOW_MS)));
        seekDoubleMs.setMax(24);
        seekDoubleMs.setProgress((ms - 600) / 100);
        doubleMsValue.setText(String.valueOf(ms));
        seekDoubleMs.setOnSeekBarChangeListener(simpleSeek(
                (p, fromUser) -> {
                    int val = 600 + p * 100;
                    doubleMsValue.setText(String.valueOf(val));
                    if (fromUser) {
                        prefs.edit().putInt(Prefs.KEY_DOUBLE_WINDOW_MS, val).apply();
                        notifyWakeServiceUpdate();
                    }
                },
                p -> {
                    prefs.edit().putInt(Prefs.KEY_DOUBLE_WINDOW_MS, 600 + p * 100).apply();
                    notifyWakeServiceUpdate();
                }));
    }

    private void onProxSwitch(CompoundButton b, boolean checked) {
        if (syncingSwitches) return;
        if (checked) requestNotifIfNeeded();
        SharedPreferences.Editor e = prefs.edit().putBoolean(Prefs.KEY_PROX, checked);
        if (checked && !prefs.contains(Prefs.KEY_PROX_MODE)) {
            e.putInt(Prefs.KEY_PROX_MODE, Prefs.MODE_NEAR_TO_FAR);
            spinnerProxMode.setSelection(Prefs.MODE_NEAR_TO_FAR);
        }
        e.apply();
        updateProxDetailVisibility();
        syncWakeService();
    }

    private void updateProxDetailVisibility() {
        boolean on = prefs.getBoolean(Prefs.KEY_PROX, false);
        int mode = prefs.getInt(Prefs.KEY_PROX_MODE, Prefs.MODE_NEAR_TO_FAR);
        boolean dbl = mode == Prefs.MODE_DOUBLE_NEAR_TO_FAR || mode == Prefs.MODE_DOUBLE_FAR_TO_NEAR;
        spinnerProxMode.setVisibility(on ? View.VISIBLE : View.GONE);
        rowDoubleWindow.setVisibility(on && dbl ? View.VISIBLE : View.GONE);
    }

    // ---------- Cover to turn screen off ----------
    private boolean coverOn() {
        return prefs.getBoolean(Prefs.KEY_COVER_OFF, false);
    }

    private void setupCover() {
        swCover.setOnCheckedChangeListener(this::onCoverSwitch);
        int ms = Math.max(500, Math.min(2000,
                prefs.getInt(Prefs.KEY_COVER_HOLD_MS, Prefs.DEFAULT_COVER_HOLD_MS)));
        seekCoverHold.setMax(15); // 0.5 .. 2.0 s in 0.1 s steps
        seekCoverHold.setProgress((ms - 500) / 100);
        coverHoldValue.setText(String.format("%.1f s", ms / 1000f));
        seekCoverHold.setOnSeekBarChangeListener(simpleSeek(
                (p, fromUser) -> {
                    int val = 500 + p * 100;
                    coverHoldValue.setText(String.format("%.1f s", val / 1000f));
                    if (fromUser) prefs.edit().putInt(Prefs.KEY_COVER_HOLD_MS, val).apply();
                },
                p -> {
                    prefs.edit().putInt(Prefs.KEY_COVER_HOLD_MS, 500 + p * 100).apply();
                    notifyWakeServiceUpdate();
                }));
    }

    private void onCoverSwitch(CompoundButton b, boolean checked) {
        if (syncingSwitches) return;
        if (checked) requestNotifIfNeeded();
        prefs.edit().putBoolean(Prefs.KEY_COVER_OFF, checked).apply();
        if (checked) {
            int mode = prefs.getInt(Prefs.KEY_PROX_MODE, Prefs.MODE_NEAR_TO_FAR);
            int safe = Prefs.coverSafeMode(mode);
            if (safe != mode) {
                prefs.edit().putInt(Prefs.KEY_PROX_MODE, safe).apply();
                spinnerProxMode.setSelection(safe);
                if (prefs.getBoolean(Prefs.KEY_PROX, false)) {
                    Toast.makeText(this, "Proximity wake changed to " + PROX_MODE_LABELS[safe]
                            + " (far→near conflicts with cover-to-off)", Toast.LENGTH_LONG).show();
                }
            }
        }
        if (proxModeAdapter != null) proxModeAdapter.notifyDataSetChanged();
        updateCoverUi();
        updateProxDetailVisibility();
        syncWakeService();
    }

    private void updateCoverUi() {
        boolean on = coverOn();
        rowCoverHold.setVisibility(on ? View.VISIBLE : View.GONE);
        coverNote.setVisibility(on ? View.VISIBLE : View.GONE);
        boolean a11yWay = Build.VERSION.SDK_INT >= 28 && ScrollAccessibilityService.isAccessibilityEnabled(this);
        boolean adminWay = dpm != null && dpm.isAdminActive(adminComponent);
        coverLockHint.setVisibility(on && !a11yWay && !adminWay ? View.VISIBLE : View.GONE);
    }

    // ---------- Floating nav ----------
    private void setupFloatingNav() {
        btnOpenOverlay.setOnClickListener(v -> openOverlaySettings());
        btnFloatReset.setOnClickListener(v -> {
            prefs.edit().putBoolean(Prefs.KEY_FLOAT_POS_SET, false)
                    .remove(Prefs.KEY_FLOAT_X).remove(Prefs.KEY_FLOAT_Y).apply();
            if (FloatingNavService.isRunning) {
                // Re-create overlay at default position
                Intent hide = new Intent(this, FloatingNavService.class)
                        .setAction(FloatingNavService.ACTION_HIDE);
                startService(hide);
                handler.postDelayed(() -> FloatingNavService.sync(this), 300);
            }
            Toast.makeText(this, "Nav position reset", Toast.LENGTH_SHORT).show();
        });
        swFloat.setOnCheckedChangeListener(this::onFloatSwitch);

        int sizeDp = Math.max(24, Math.min(72,
                prefs.getInt(Prefs.KEY_FLOAT_SIZE_DP, Prefs.DEFAULT_FLOAT_SIZE_DP)));
        seekFloatSize.setMax(48);
        seekFloatSize.setProgress(sizeDp - 24);
        floatSizeValue.setText(sizeDp + "dp");
        seekFloatSize.setOnSeekBarChangeListener(simpleSeek(
                (p, fromUser) -> {
                    floatSizeValue.setText((24 + p) + "dp");
                    if (fromUser) {
                        prefs.edit().putInt(Prefs.KEY_FLOAT_SIZE_DP, 24 + p).apply();
                        FloatingNavService.sync(this);
                    }
                }, null));

        int alpha = Math.max(20, Math.min(100,
                prefs.getInt(Prefs.KEY_FLOAT_ALPHA, Prefs.DEFAULT_FLOAT_ALPHA)));
        seekFloatAlpha.setMax(80);
        seekFloatAlpha.setProgress(alpha - 20);
        floatAlphaValue.setText(alpha + "%");
        seekFloatAlpha.setOnSeekBarChangeListener(simpleSeek(
                (p, fromUser) -> {
                    floatAlphaValue.setText((20 + p) + "%");
                    if (fromUser) {
                        prefs.edit().putInt(Prefs.KEY_FLOAT_ALPHA, 20 + p).apply();
                        FloatingNavService.sync(this);
                    }
                }, null));
    }

    private void onFloatSwitch(CompoundButton b, boolean checked) {
        if (syncingSwitches) return;
        if (checked) {
            if (!canDrawOverlays()) {
                setSwitch(swFloat, false);
                floatHint.setVisibility(View.VISIBLE);
                openOverlaySettings();
                return;
            }
            requestNotifIfNeeded();
            if (!ScrollAccessibilityService.isAccessibilityEnabled(this)) {
                Toast.makeText(this,
                        "Also enable the ButtonFix accessibility service so taps can do Back/Recents",
                        Toast.LENGTH_LONG).show();
            }
        }
        prefs.edit().putBoolean(Prefs.KEY_FLOAT_NAV, checked).apply();
        FloatingNavService.sync(this);
        refreshFloatHint();
    }

    private void openOverlaySettings() {
        startActivity(new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                Uri.parse("package:" + getPackageName())));
        Toast.makeText(this, "Enable Display over other apps for ButtonFix", Toast.LENGTH_LONG).show();
    }

    private boolean canDrawOverlays() {
        return Build.VERSION.SDK_INT < Build.VERSION_CODES.M || Settings.canDrawOverlays(this);
    }

    private void refreshFloatHint() {
        floatHint.setVisibility(canDrawOverlays() ? View.GONE : View.VISIBLE);
    }

    // ---------- Wave (Beta) ----------
    private void setupWaveScroll() {
        btnOpenA11y.setOnClickListener(v ->
                startActivity(new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)));
        swWave.setOnCheckedChangeListener(this::onWaveSwitch);
    }

    private void onWaveSwitch(CompoundButton b, boolean checked) {
        if (syncingSwitches) return;
        if (!checked) {
            prefs.edit().putBoolean(Prefs.KEY_WAVE_SCROLL, false).apply();
            ScrollAccessibilityService.requestSync(this);
            refreshWaveHint();
            return;
        }
        if (!ScrollAccessibilityService.isAccessibilityEnabled(this)) {
            setSwitch(swWave, false);
            waveHint.setVisibility(View.VISIBLE);
            Toast.makeText(this, "Enable the ButtonFix accessibility service first",
                    Toast.LENGTH_LONG).show();
            startActivity(new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS));
            return;
        }
        if (checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
            setSwitch(swWave, false);
            requestPermissions(new String[]{Manifest.permission.CAMERA}, REQ_CAMERA);
            return;
        }
        requestNotifIfNeeded();
        prefs.edit().putBoolean(Prefs.KEY_WAVE_SCROLL, true).apply();
        ScrollAccessibilityService.requestSync(this);
        refreshWaveHint();
    }

    private void refreshWaveHint() {
        boolean prefOn = prefs.getBoolean(Prefs.KEY_WAVE_SCROLL, false);
        boolean a11y = ScrollAccessibilityService.isAccessibilityEnabled(this);
        boolean cam = checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED;
        waveHint.setVisibility((!a11y || (prefOn && !cam)) ? View.VISIBLE : View.GONE);
    }

    // ---------- Switch helpers ----------
    private void setSwitch(Switch s, boolean checked) {
        syncingSwitches = true;
        s.setChecked(checked);
        syncingSwitches = false;
    }

    private void syncSwitchesFromPrefs() {
        syncingSwitches = true;
        swShake.setChecked(prefs.getBoolean(Prefs.KEY_SHAKE, false));
        swProx.setChecked(prefs.getBoolean(Prefs.KEY_PROX, false));
        swFloat.setChecked(prefs.getBoolean(Prefs.KEY_FLOAT_NAV, false) && canDrawOverlays());
        swWave.setChecked(prefs.getBoolean(Prefs.KEY_WAVE_SCROLL, false));
        swCover.setChecked(coverOn());
        syncingSwitches = false;
        updateProxDetailVisibility();
        updateCoverUi();
        if (proxModeAdapter != null) proxModeAdapter.notifyDataSetChanged();
        refreshFloatHint();
        refreshWaveHint();
    }

    /** Asks for POST_NOTIFICATIONS on 33+ but never blocks the feature. */
    private void requestNotifIfNeeded() {
        if (Build.VERSION.SDK_INT >= 33
                && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)
                != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, REQ_NOTIFICATIONS);
        }
    }

    // ---------- Wake service ----------
    private void syncWakeService() {
        if (Prefs.wakeServiceWanted(prefs)) {
            Intent i = new Intent(this, ShakeWakeService.class);
            i.setAction(ShakeWakeService.isRunning ? ShakeWakeService.ACTION_UPDATE : ShakeWakeService.ACTION_START);
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) startForegroundService(i);
            else startService(i);
        } else if (ShakeWakeService.isRunning) {
            Intent i = new Intent(this, ShakeWakeService.class);
            i.setAction(ShakeWakeService.ACTION_STOP);
            startService(i);
            stopService(i);
        }
    }

    private void notifyWakeServiceUpdate() {
        if (Prefs.wakeServiceWanted(prefs)) {
            syncWakeService();
        }
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        boolean granted = grantResults.length > 0 && grantResults[0] == PackageManager.PERMISSION_GRANTED;
        if (requestCode == REQ_NOTIFICATIONS) {
            if (granted) Toast.makeText(this, "Notifications allowed", Toast.LENGTH_SHORT).show();
        } else if (requestCode == REQ_CAMERA) {
            if (granted && ScrollAccessibilityService.isAccessibilityEnabled(this)) {
                prefs.edit().putBoolean(Prefs.KEY_WAVE_SCROLL, true).apply();
                setSwitch(swWave, true);
                ScrollAccessibilityService.requestSync(this);
            } else if (!granted) {
                Toast.makeText(this, "Camera denied — Wave Scroll needs it", Toast.LENGTH_LONG).show();
            }
            refreshWaveHint();
        }
    }

    // ---------- Battery ----------
    private void updateBatteryUi(Intent intent) {
        if (intent == null) return;
        int status = intent.getIntExtra(BatteryManager.EXTRA_STATUS, -1);
        int level = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1);
        int scale = intent.getIntExtra(BatteryManager.EXTRA_SCALE, 100);
        int plugged = intent.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0);

        int pct = (level >= 0 && scale > 0) ? Math.round(level * 100f / scale) : -1;
        lastLevelPct = pct;
        batteryPercent.setText(pct >= 0 ? pct + "%" : "—%");

        String state;
        int colorRes;
        boolean charging;
        if (status == BatteryManager.BATTERY_STATUS_FULL) {
            state = "FULLY CHARGED";
            colorRes = R.color.accent;
            chargeIcon.setImageResource(R.drawable.ic_battery_full);
            charging = plugged != 0;
        } else if (status == BatteryManager.BATTERY_STATUS_CHARGING || plugged != 0) {
            state = "CHARGING";
            colorRes = R.color.charging_green;
            chargeIcon.setImageResource(R.drawable.ic_battery_charging);
            charging = true;
        } else if (status == BatteryManager.BATTERY_STATUS_DISCHARGING) {
            state = "DISCHARGING";
            colorRes = R.color.discharging_amber;
            chargeIcon.setImageResource(R.drawable.ic_battery);
            charging = false;
        } else {
            state = "NOT CHARGING";
            colorRes = R.color.idle_grey;
            chargeIcon.setImageResource(R.drawable.ic_battery);
            charging = false;
        }
        int c = color(colorRes);
        chargeState.setText(state);
        chargeState.setTextColor(c);
        batteryPercent.setTextColor(c);

        gradientBand = bandFor(pct);
        setChargingBackground(charging);
        updateChargeWarning(charging, pct);
        ChargeAlerts.check(this, pct, charging);
        updateStats(intent);
    }

    private void updateChargeWarning(boolean charging, int pct) {
        if (!charging || pct < 80) {
            chargeWarning.setVisibility(View.GONE);
            return;
        }
        if (pct == 80) {
            chargeWarning.setText("80% reached — unplug now to protect the battery.");
            chargeWarning.setTextColor(0xFFFFAB40);
        } else {
            chargeWarning.setText("⚠ Charging above 80% can shorten battery life. Unplug when you can.");
            chargeWarning.setTextColor(0xFFFF5252);
        }
        chargeWarning.setVisibility(View.VISIBLE);
    }

    /** Vertical stats: Charge rate, Charge counter, Battery temperature. */
    private void updateStats(Intent sticky) {
        if (sticky == null) {
            sticky = registerReceiver(null, new IntentFilter(Intent.ACTION_BATTERY_CHANGED));
        }
        BatteryManager bm = (BatteryManager) getSystemService(BATTERY_SERVICE);

        // Charge rate
        int microAmps = bm != null ? bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CURRENT_NOW)
                : Integer.MIN_VALUE;
        boolean rateOk = microAmps != Integer.MIN_VALUE && microAmps != 0;
        if (rateOk) {
            // abs() of the reading; sign comes from charging state (OEM sign conventions differ)
            float mA = Math.abs(microAmps) / 1000f;
            String watts = "";
            int voltageMv = sticky != null ? sticky.getIntExtra(BatteryManager.EXTRA_VOLTAGE, -1) : -1;
            if (voltageMv > 0) watts = String.format(" (%.1f W)", (mA / 1000f) * (voltageMv / 1000f));
            String value = String.format("%s%.0f mA%s", isCharging ? "+" : "-", mA, watts);
            SpannableStringBuilder sb = new SpannableStringBuilder("Charge rate: ");
            int start = sb.length();
            sb.append(value);
            sb.setSpan(new ForegroundColorSpan(isCharging ? 0xFF00E676 : 0xFFFF5252),
                    start, sb.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            statRate.setText(sb);
        } else {
            statRate.setText("Charge rate: unavailable");
        }

        // Charge counter: current / ~estimated full
        int counterUah = bm != null ? bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CHARGE_COUNTER)
                : Integer.MIN_VALUE;
        if (counterUah <= 0 || counterUah == Integer.MIN_VALUE) {
            statCounter.setText("Charge counter: unavailable");
        } else {
            int currentMah = Math.round(counterUah / 1000f);
            if (lastLevelPct > 0) {
                int estFull = Math.round(currentMah / (float) lastLevelPct * 100f / 10f) * 10;
                statCounter.setText("Charge counter: " + currentMah + " / ~" + estFull + " mAh");
            } else {
                statCounter.setText("Charge counter: " + currentMah + " mAh");
            }
        }

        // Temperature
        int tenths = sticky != null ? sticky.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, Integer.MIN_VALUE)
                : Integer.MIN_VALUE;
        if (tenths == Integer.MIN_VALUE || tenths <= 0) {
            statTemp.setText("Battery temperature: unavailable");
        } else {
            statTemp.setText(String.format("Battery temperature: %.1f°C", tenths / 10f));
        }
    }

    // ---------- Charging gradient ----------
    private void setChargingBackground(boolean charging) {
        if (charging == isCharging
                && gradientOverlay.getVisibility() == (charging ? View.VISIBLE : View.GONE)) {
            return;
        }
        isCharging = charging;
        handler.removeCallbacks(gradientShiftRunnable);
        if (charging) {
            gradientOverlay.setVisibility(View.VISIBLE);
            applyMovingGradient(0);
            handler.post(gradientShiftRunnable);
        } else {
            gradientOverlay.setVisibility(View.GONE);
            gradientOverlay.setAlpha(1f);
            root.setBackgroundColor(color(R.color.bg_dark));
        }
    }

    private void applyMovingGradient(int step) {
        int[] pal = PALETTES[Math.max(0, Math.min(3, gradientBand))];
        float t = step / 360f;
        int c1 = shiftColor(pal[0], pal[1], t);
        int c2 = shiftColor(pal[1], pal[2], (t + 0.33f) % 1f);
        int c3 = shiftColor(pal[2], pal[3], (t + 0.66f) % 1f);
        int c4 = shiftColor(pal[3], pal[0], (t + 0.15f) % 1f);
        GradientDrawable gd = new GradientDrawable(GradientDrawable.Orientation.TL_BR,
                new int[]{c1, c2, c3, c4});
        gradientOverlay.setBackground(gd);
        if (gradientBand == 3) {
            // Slow ~1 s pulse: overlay alpha swings 0.25..1.0 over the dark background
            double phase = (SystemClock.uptimeMillis() % 1000L) / 1000.0 * 2 * Math.PI;
            gradientOverlay.setAlpha((float) (0.625 + 0.375 * Math.sin(phase)));
        } else {
            gradientOverlay.setAlpha(1f);
        }
        root.setBackgroundColor(gradientBand == 3 ? color(R.color.bg_dark) : 0x00000000);
    }

    private int shiftColor(int a, int b, float t) {
        int aA = (a >> 24) & 0xFF, aR = (a >> 16) & 0xFF, aG = (a >> 8) & 0xFF, aB = a & 0xFF;
        int bA = (b >> 24) & 0xFF, bR = (b >> 16) & 0xFF, bG = (b >> 8) & 0xFF, bB = b & 0xFF;
        return (((int) (aA + (bA - aA) * t)) << 24)
                | (((int) (aR + (bR - aR) * t)) << 16)
                | (((int) (aG + (bG - aG) * t)) << 8)
                | ((int) (aB + (bB - aB) * t));
    }

    // ---------- Utils ----------
    private static float clamp(float v, float lo, float hi) {
        return Math.max(lo, Math.min(hi, v));
    }

    interface ProgressCb { void on(int p, boolean fromUser); }
    interface StopCb { void on(int p); }

    private SeekBar.OnSeekBarChangeListener simpleSeek(ProgressCb prog, StopCb stop) {
        return new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar seekBar, int progress, boolean fromUser) {
                if (prog != null) prog.on(progress, fromUser);
            }
            @Override public void onStartTrackingTouch(SeekBar seekBar) { }
            @Override
            public void onStopTrackingTouch(SeekBar seekBar) {
                if (stop != null) stop.on(seekBar.getProgress());
            }
        };
    }

    // ---------- Lifecycle ----------
    @Override
    protected void onResume() {
        super.onResume();
        Intent sticky = registerReceiver(batteryReceiver, new IntentFilter(Intent.ACTION_BATTERY_CHANGED));
        if (sticky != null) updateBatteryUi(sticky);
        if (isCharging) {
            handler.removeCallbacks(gradientShiftRunnable);
            handler.post(gradientShiftRunnable);
        }
        handler.post(statsRunnable);
        updateAdminHints();
        updateBrightnessPermissionUi();
        syncSwitchesFromPrefs();
        ScrollAccessibilityService.requestSync(this);
        FloatingNavService.sync(this);

        seekVolume.setMax(audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC));
        seekVolume.setProgress(audioManager.getStreamVolume(AudioManager.STREAM_MUSIC));
        volumeValue.setText(String.valueOf(seekVolume.getProgress()));

        boolean wakeWanted = Prefs.wakeServiceWanted(prefs);
        if (wakeWanted && !ShakeWakeService.isRunning) {
            syncWakeService();
        }
    }

    @Override
    protected void onPause() {
        super.onPause();
        try { unregisterReceiver(batteryReceiver); } catch (Exception ignored) { }
        handler.removeCallbacks(statsRunnable);
        handler.removeCallbacks(gradientShiftRunnable);
    }

    @Override
    protected void onDestroy() {
        handler.removeCallbacksAndMessages(null);
        super.onDestroy();
    }
}
