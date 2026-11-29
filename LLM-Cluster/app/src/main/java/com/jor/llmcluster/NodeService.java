package com.jor.llmcluster;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.net.wifi.WifiManager;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;

/** Foreground service that keeps the worker / coordinator servers alive with the screen off. */
public final class NodeService extends Service {
    static final String CH = "node";
    static final int NID = 1;
    private WifiManager.WifiLock wifiLock;
    private final Handler h = new Handler(Looper.getMainLooper());
    private final Runnable tick = new Runnable() {
        @Override public void run() { updateNotification(); h.postDelayed(this, 5000); }
    };

    public static void start(Context c) {
        Intent i = new Intent(c, NodeService.class);
        if (Build.VERSION.SDK_INT >= 26) c.startForegroundService(i); else c.startService(i);
    }

    public static void restart(Context c) {
        Intent i = new Intent(c, NodeService.class).setAction("restart");
        if (Build.VERSION.SDK_INT >= 26) c.startForegroundService(i); else c.startService(i);
    }

    static void channels(Context c) {
        NotificationManager nm = c.getSystemService(NotificationManager.class);
        nm.createNotificationChannel(new NotificationChannel(CH, "Cluster node", NotificationManager.IMPORTANCE_LOW));
        nm.createNotificationChannel(new NotificationChannel(DownloadService.CH, "Model downloads", NotificationManager.IMPORTANCE_LOW));
    }

    @Override public void onCreate() {
        super.onCreate();
        Hub.init(this);
        channels(this);
        startFg();
        WifiManager wm = (WifiManager) getApplicationContext().getSystemService(Context.WIFI_SERVICE);
        wifiLock = wm.createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "llmcluster:wifi");
        wifiLock.setReferenceCounted(false);
        wifiLock.acquire();
        new Thread(Hub::startAll).start();
        h.postDelayed(tick, 3000);
    }

    private void startFg() {
        if (Build.VERSION.SDK_INT >= 29) startForeground(NID, build(), ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC);
        else startForeground(NID, build());
    }

    @Override public int onStartCommand(Intent i, int f, int id) {
        startFg();
        if (i != null && "restart".equals(i.getAction())) new Thread(Hub::startAll).start();
        if (i != null && "stop".equals(i.getAction())) { stopSelf(); }
        return START_STICKY;
    }

    private Notification build() {
        PendingIntent pi = PendingIntent.getActivity(this, 0, new Intent(this, MainActivity.class), PendingIntent.FLAG_IMMUTABLE);
        StringBuilder t = new StringBuilder();
        String ip = Hub.lanIp();
        if (Hub.worker != null) {
            t.append("Worker ").append(WorkerNode.label(Hub.worker.state()));
            if (!ip.isEmpty()) t.append(" · ").append(ip).append(':').append(Prefs.WORKER_PORT);
        }
        if (Hub.coord != null) {
            double[] tt = Hub.coord.totals();
            if (t.length() > 0) t.append(" | ");
            t.append("Coordinator · ").append((int) tt[2]).append(" online · ").append((int) tt[3]).append(" free");
        }
        if (t.length() == 0) t.append("Starting…");
        return new Notification.Builder(this, CH)
                .setSmallIcon(R.drawable.ic_stat)
                .setContentTitle("LLM Cluster · " + Prefs.deviceName())
                .setContentText(t.toString())
                .setOngoing(true)
                .setContentIntent(pi)
                .build();
    }

    private void updateNotification() {
        getSystemService(NotificationManager.class).notify(NID, build());
    }

    @Override public void onDestroy() {
        h.removeCallbacks(tick);
        new Thread(Hub::stopAll).start();
        if (wifiLock != null && wifiLock.isHeld()) wifiLock.release();
        super.onDestroy();
    }

    @Override public IBinder onBind(Intent i) { return null; }
}
