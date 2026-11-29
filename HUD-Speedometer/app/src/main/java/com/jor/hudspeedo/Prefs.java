package com.jor.hudspeedo;
import android.content.Context;
import android.content.SharedPreferences;
public final class Prefs {
    public static final String UNITS_MS = "units_ms", MIRROR = "mirror", BRIGHT = "brightness",
        NIGHT = "night_dim", SIZE = "digit_size", SMOOTH = "smoothing";
    public static SharedPreferences get(Context c) { return c.getSharedPreferences("hud", Context.MODE_PRIVATE); }
}
