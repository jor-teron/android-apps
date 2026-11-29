package com.jorteron.dupefinder;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Environment;
import java.util.*;

public class Prefs {
    static SharedPreferences sp(Context c) { return c.getSharedPreferences("dupefinder", Context.MODE_PRIVATE); }
    static String def() { return Environment.getExternalStorageDirectory().getAbsolutePath(); }
    static int kinds(Context c) { return sp(c).getInt("kinds", Scanner.K_ALL); }
    static void setKinds(Context c, int k) { sp(c).edit().putInt("kinds", k).apply(); }
    static List<String> list(Context c, String key, boolean withDefault) {
        String s = sp(c).getString(key, null);
        List<String> l = new ArrayList<>();
        if (s == null) { if (withDefault) l.add(def()); return l; }
        for (String x : s.split("\n")) if (!x.isEmpty()) l.add(x);
        return l;
    }
    static void setList(Context c, String key, List<String> l) {
        if (l == null) { sp(c).edit().remove(key).apply(); return; }
        sp(c).edit().putString(key, String.join("\n", l)).apply();
    }
    static List<String> includes(Context c) { return list(c, "includes", true); }
    static List<String> excludes(Context c) { return list(c, "excludes", false); }
}
