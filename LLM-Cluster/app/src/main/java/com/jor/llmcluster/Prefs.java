package com.jor.llmcluster;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Build;

/** All settings in one SharedPreferences file. */
public final class Prefs {
    public static final int WORKER_PORT = 8765;
    public static final int API_PORT = 8080;
    public static final String NSD_TYPE = "_llmcluster._tcp";

    private static SharedPreferences sp;
    public static void init(Context c) { if (sp == null) sp = c.getApplicationContext().getSharedPreferences("llmcluster", Context.MODE_PRIVATE); }
    public static SharedPreferences sp() { return sp; }

    /** "" (not chosen yet), "worker" or "coordinator" */
    public static String mode() { return sp.getString("mode", ""); }
    public static void setMode(String m) { sp.edit().putString("mode", m).apply(); }
    public static boolean isCoordinator() { return "coordinator".equals(mode()); }
    /** True when this phone runs the model server (worker mode, or coordinator with "also worker"). */
    public static boolean runsWorker() { return "worker".equals(mode()) || (isCoordinator() && alsoWorker()); }

    public static String pin() { return sp.getString("pin", "0000"); }
    public static void setPin(String p) { sp.edit().putString("pin", p).apply(); }
    public static String deviceName() { String n = sp.getString("name", ""); return n.isEmpty() ? Build.MODEL : n; }
    public static void setDeviceName(String n) { sp.edit().putString("name", n.trim()).apply(); }
    public static boolean thinking() { return sp.getBoolean("thinking", true); }
    public static void setThinking(boolean b) { sp.edit().putBoolean("thinking", b).apply(); }
    public static int maxTokens() { return sp.getInt("max_tokens", 1024); }
    public static void setMaxTokens(int n) { sp.edit().putInt("max_tokens", n).apply(); }
    public static boolean alsoWorker() { return sp.getBoolean("also_worker", true); }
    public static void setAlsoWorker(boolean b) { sp.edit().putBoolean("also_worker", b).apply(); }
    /** Manual worker addresses, one per line or comma separated: ip or ip:port */
    public static String manualIps() { return sp.getString("manual_ips", ""); }
    public static void setManualIps(String s) { sp.edit().putString("manual_ips", s).apply(); }
    /** File name (in files/models) of the model this node serves. */
    public static String activeModel() { return sp.getString("active_model", ""); }
    public static void setActiveModel(String f) { sp.edit().putString("active_model", f).apply(); }

    // lifetime worker counters
    public static long tokensServed() { return sp.getLong("tok_served", 0); }
    public static long genMsTotal() { return sp.getLong("gen_ms", 0); }
    public static synchronized void addServed(long tokens, long ms) {
        sp.edit().putLong("tok_served", tokensServed() + tokens).putLong("gen_ms", genMsTotal() + ms).apply();
    }
}
