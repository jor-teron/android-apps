package com.jor.llmcluster;

import android.app.Notification;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.net.wifi.WifiManager;
import android.os.Build;
import android.os.IBinder;
import android.os.PowerManager;
import android.os.SystemClock;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Resumable model download (HTTP Range) in a foreground service, so it survives screen-off.
 * Source is Hugging Face, or another phone's /model endpoint on the LAN.
 */
public final class DownloadService extends Service {
    static final String CH = "dl";
    static final int NID = 2;

    public static final class Progress {
        public volatile long done, total; public volatile String state = "idle"; // running | paused | error | done
        public volatile String error = "", source = "";
    }
    public static final Map<String, Progress> progress = new ConcurrentHashMap<>();
    private static volatile String activeFile;
    private static volatile boolean cancel;

    public static Progress get(String file) { Progress p = progress.get(file); if (p == null) { p = new Progress(); progress.put(file, p); } return p; }
    public static boolean busy() { return activeFile != null; }

    /** @param pin non-null for LAN downloads (sent as X-PIN) */
    public static void start(Context c, String file, String url, long size, String pin, String sourceLabel) {
        Intent i = new Intent(c, DownloadService.class).putExtra("file", file).putExtra("url", url)
                .putExtra("size", size).putExtra("pin", pin).putExtra("src", sourceLabel);
        if (Build.VERSION.SDK_INT >= 26) c.startForegroundService(i); else c.startService(i);
    }

    public static void cancel() { cancel = true; }

    @Override public int onStartCommand(Intent i, int flags, int id) {
        Hub.init(this);
        NodeService.channels(this);
        fg("Starting download…", 0, 0);
        if (i == null || activeFile != null) return START_NOT_STICKY;
        String file = i.getStringExtra("file"), url = i.getStringExtra("url"), pin = i.getStringExtra("pin"), src = i.getStringExtra("src");
        long size = i.getLongExtra("size", 0);
        activeFile = file; cancel = false;
        Progress p = get(file);
        p.state = "running"; p.error = ""; p.source = src == null ? "" : src; p.total = size;
        new Thread(() -> {
            PowerManager.WakeLock wl = ((PowerManager) getSystemService(POWER_SERVICE)).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "llmcluster:dl");
            WifiManager.WifiLock wf = ((WifiManager) getApplicationContext().getSystemService(WIFI_SERVICE)).createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "llmcluster:dl");
            wl.acquire(3 * 60 * 60 * 1000L); wf.acquire();
            try { run(file, url, size, pin, p); }
            catch (Exception e) { p.state = cancel ? "paused" : "error"; p.error = String.valueOf(e.getMessage()); }
            finally {
                if (wl.isHeld()) wl.release();
                if (wf.isHeld()) wf.release();
                activeFile = null;
                stopForeground(STOP_FOREGROUND_REMOVE);
                NotificationManager nm = getSystemService(NotificationManager.class);
                if ("done".equals(p.state)) nm.notify(NID + 1, note("Downloaded " + file, 0, 0, false));
                else if ("error".equals(p.state)) nm.notify(NID + 1, note("Download failed: " + p.error, 0, 0, false));
                stopSelf();
            }
        }, "model-dl").start();
        return START_NOT_STICKY;
    }

    private void run(String file, String url, long size, String pin, Progress p) throws Exception {
        File part = ModelCatalog.part(this, file), dest = ModelCatalog.file(this, file);
        for (int attempt = 0; ; attempt++) {
            long have = part.isFile() ? part.length() : 0;
            p.done = have;
            HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
            c.setInstanceFollowRedirects(true);
            c.setConnectTimeout(15000); c.setReadTimeout(30000);
            c.setRequestProperty("User-Agent", "LLMCluster/0.1");
            if (pin != null) c.setRequestProperty("X-PIN", pin);
            if (have > 0) c.setRequestProperty("Range", "bytes=" + have + "-");
            try {
                int code = c.getResponseCode();
                if (code == 416 && size > 0 && have >= size) break;           // already complete
                boolean append;
                if (code == 206) append = true;
                else if (code == 200) append = false;                          // server ignored Range: restart
                else throw new Exception("HTTP " + code);
                long len = c.getContentLengthLong();
                long total = append ? have + len : len;
                if (len > 0) p.total = total;
                if (!append) have = 0;
                byte[] buf = new byte[256 * 1024];
                long lastUi = 0;
                try (InputStream in = c.getInputStream(); FileOutputStream out = new FileOutputStream(part, append)) {
                    int k;
                    while ((k = in.read(buf)) > 0) {
                        if (cancel) { p.state = "paused"; return; }
                        out.write(buf, 0, k);
                        have += k; p.done = have;
                        long now = SystemClock.elapsedRealtime();
                        if (now - lastUi > 1000) { lastUi = now; fg(file, have, p.total); }
                    }
                }
                if (p.total > 0 && have < p.total) throw new java.io.IOException("connection dropped");
                break;
            } catch (java.io.IOException e) {
                if (cancel) { p.state = "paused"; return; }
                if (attempt >= 5) throw e;
                SystemClock.sleep(3000L * (attempt + 1));                     // retry and resume
            } finally { c.disconnect(); }
        }
        if (size > 0 && part.length() != size) {
            p.state = "error"; p.error = "size mismatch (" + part.length() + " != " + size + ")"; part.delete(); return;
        }
        dest.delete();
        if (!part.renameTo(dest)) throw new Exception("rename failed");
        p.done = p.total = dest.length();
        p.state = "done";
        if (Prefs.activeModel().isEmpty()) {
            Prefs.setActiveModel(file);
            if (Hub.worker != null) Hub.worker.reloadModel();
        }
    }

    private Notification note(String text, long done, long total, boolean ongoing) {
        PendingIntent pi = PendingIntent.getActivity(this, 0, new Intent(this, MainActivity.class).putExtra("tab", "models"), PendingIntent.FLAG_IMMUTABLE);
        Notification.Builder b = new Notification.Builder(this, CH).setSmallIcon(R.drawable.ic_stat)
                .setContentTitle("LLM Cluster model").setContentText(text).setOngoing(ongoing).setContentIntent(pi);
        if (total > 0) {
            b.setProgress(1000, (int) (done * 1000 / total), false);
            b.setSubText(ModelCatalog.mb(done) + " / " + ModelCatalog.mb(total));
        }
        return b.build();
    }

    private void fg(String text, long done, long total) {
        Notification n = note(text, done, total, true);
        if (Build.VERSION.SDK_INT >= 29) startForeground(NID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC);
        else startForeground(NID, n);
    }

    @Override public IBinder onBind(Intent i) { return null; }
}
