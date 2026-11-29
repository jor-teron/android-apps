package com.jor.llmcluster;

import android.content.Context;
import android.net.wifi.WifiManager;
import android.util.Log;

import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.NetworkInterface;
import java.util.Collections;
import java.util.UUID;

/** Process-wide holder of the running roles. Started/stopped by NodeService. */
public final class Hub {
    private static final String TAG = "Hub";
    private static Context app;
    public static volatile WorkerNode worker;
    public static volatile Coordinator coord;
    public static volatile ApiServer api;
    public static volatile Discovery discovery;
    public static volatile String apiError = "";

    public static void init(Context c) { app = c.getApplicationContext(); Prefs.init(app); }

    public static String nodeId() {
        String id = Prefs.sp().getString("node_id", "");
        if (id.isEmpty()) { id = UUID.randomUUID().toString().substring(0, 12); Prefs.sp().edit().putString("node_id", id).apply(); }
        return id;
    }

    public static synchronized void startAll() {
        stopAll();
        if (Prefs.mode().isEmpty()) return;
        discovery = new Discovery(app);
        discovery.start(Prefs.runsWorker());
        if (Prefs.runsWorker()) { worker = new WorkerNode(app); worker.start(); }
        if (Prefs.isCoordinator()) {
            coord = new Coordinator(discovery);
            coord.start();
            api = new ApiServer(coord);
            try { api.start(); apiError = ""; } catch (Exception e) { apiError = e.getMessage(); Log.e(TAG, "api: " + e); }
        }
    }

    public static synchronized void stopAll() {
        if (api != null) api.stop();
        if (coord != null) coord.stop();
        if (worker != null) worker.stop();
        if (discovery != null) discovery.stop();
        api = null; coord = null; worker = null; discovery = null;
    }

    /** Wi-Fi LAN IPv4 of this phone, or "" */
    @SuppressWarnings("deprecation")
    public static String lanIp() {
        try {
            WifiManager wm = (WifiManager) app.getSystemService(Context.WIFI_SERVICE);
            int ip = wm.getConnectionInfo().getIpAddress();
            if (ip != 0) return (ip & 0xff) + "." + ((ip >> 8) & 0xff) + "." + ((ip >> 16) & 0xff) + "." + ((ip >> 24) & 0xff);
        } catch (Exception ignored) { }
        try {
            for (NetworkInterface ni : Collections.list(NetworkInterface.getNetworkInterfaces())) {
                if (!ni.isUp() || ni.isLoopback()) continue;
                for (InetAddress a : Collections.list(ni.getInetAddresses()))
                    if (a instanceof Inet4Address && a.isSiteLocalAddress()) return a.getHostAddress();
            }
        } catch (Exception ignored) { }
        return "";
    }
}
