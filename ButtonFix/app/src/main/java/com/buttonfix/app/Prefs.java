package com.buttonfix.app;

import android.content.Context;
import android.content.SharedPreferences;

public final class Prefs {
    public static final String NAME = "buttonfix";
    public static final String KEY_SHAKE = "shake_enabled";
    public static final String KEY_SHAKE_G = "shake_threshold_g";
    public static final String KEY_PROX = "prox_enabled";
    public static final String KEY_PROX_MODE = "prox_mode";
    public static final String KEY_DOUBLE_WINDOW_MS = "prox_double_window_ms";
    public static final String KEY_WAVE_SCROLL = "wave_scroll_enabled";
    public static final String KEY_COVER_OFF = "cover_screen_off_enabled"; // default false
    public static final String KEY_COVER_HOLD_MS = "cover_hold_ms";        // 500..2000, default 1000

    public static final String KEY_FLOAT_NAV = "float_nav_enabled";
    public static final String KEY_FLOAT_SIZE_DP = "float_nav_size_dp"; // 24..72, default 40
    public static final String KEY_FLOAT_ALPHA = "float_nav_alpha"; // 20..100 percent, default 70
    public static final String KEY_FLOAT_X = "float_nav_x";
    public static final String KEY_FLOAT_Y = "float_nav_y";
    public static final String KEY_FLOAT_POS_SET = "float_nav_pos_set";

    public static final int MODE_NEAR_TO_FAR = 0;
    public static final int MODE_FAR_TO_NEAR = 1;
    public static final int MODE_DOUBLE_NEAR_TO_FAR = 2;
    public static final int MODE_DOUBLE_FAR_TO_NEAR = 3;
    public static final int MODE_NEAR_TO_FAR_FACE_UP = 4;

    public static final float DEFAULT_SHAKE_G = 2.4f;
    public static final int DEFAULT_DOUBLE_WINDOW_MS = 1600;
    public static final int DEFAULT_FLOAT_SIZE_DP = 40;
    public static final int DEFAULT_FLOAT_ALPHA = 70;
    public static final int DEFAULT_COVER_HOLD_MS = 1000;

    /** True if any feature hosted by the Screen wake service is on. */
    public static boolean wakeServiceWanted(SharedPreferences p) {
        return p.getBoolean(KEY_SHAKE, false)
                || p.getBoolean(KEY_PROX, false)
                || p.getBoolean(KEY_COVER_OFF, false);
    }

    /** Far->near prox wake modes conflict with cover-to-off; map them to their near->far twin. */
    public static int coverSafeMode(int mode) {
        if (mode == MODE_FAR_TO_NEAR) return MODE_NEAR_TO_FAR;
        if (mode == MODE_DOUBLE_FAR_TO_NEAR) return MODE_DOUBLE_NEAR_TO_FAR;
        return mode;
    }

    public static boolean isFarToNearMode(int mode) {
        return mode == MODE_FAR_TO_NEAR || mode == MODE_DOUBLE_FAR_TO_NEAR;
    }

    private Prefs() {}

    public static SharedPreferences get(Context c) {
        return c.getSharedPreferences(NAME, Context.MODE_PRIVATE);
    }
}
