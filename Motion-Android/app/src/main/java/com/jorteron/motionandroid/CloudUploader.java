package com.jorteron.motionandroid;

import android.content.ContentResolver;
import android.content.Context;
import android.content.SharedPreferences;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.Uri;
import android.os.ParcelFileDescriptor;
import android.provider.DocumentsContract;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/**
 * Optional Google Drive upload (Main mode only). Isolated: every entry point catches Throwable and only
 * updates {@link #status}; nothing here can stop recording, streaming or Remote Cam transfers.
 * Queue is a JSON file in app storage, so it survives restarts. Drive layout: MotionAndroid/Cam/YYYY_MM_DD/clip.
 */
public final class CloudUploader {
    private static final String TAG = "CloudUploader";
    private static final String QUEUE_FILE = "cloud_queue.json";
    private static final Object LOCK = new Object();

    public static volatile String lastError = "";
    public static volatile String lastUpload = "";
    public static volatile String activity = "";

    private final Context ctx;
    private volatile boolean running;
    private Thread thread;

    public CloudUploader(Context c) { ctx = c.getApplicationContext(); }

    // ---------- settings ----------
    static SharedPreferences prefs(Context c) { return c.getSharedPreferences("cloud", Context.MODE_PRIVATE); }
    public static boolean enabled(Context c) { return prefs(c).getBoolean("enabled", false); }
    public static boolean wifiOnly(Context c) { return prefs(c).getBoolean("wifiOnly", true); }
    /** 0 = never delete local copy, else days after confirmed upload. */
    public static int deleteDays(Context c) { return prefs(c).getInt("deleteDays", 0); }
    /** 0 = no Drive cap. */
    public static int capMb(Context c) { return prefs(c).getInt("capMb", 0); }

    // ---------- enqueue (called from ClipStorage.finish) ----------
    /** kind: "file", "saf" or "media". Never throws. */
    public static void enqueue(Context c, String kind, String ref, String cam, String name) {
        try {
            if (!enabled(c) || new SettingsStore(c).remoteMode()) return;
            JSONObject o = new JSONObject();
            o.put("kind", kind).put("ref", ref).put("cam", SettingsStore.fileSafeName(cam)).put("name", name)
                    .put("day", new SimpleDateFormat("yyyy_MM_dd", Locale.US).format(new Date()))
                    .put("state", "queued").put("attempts", 0).put("next", 0L).put("added", System.currentTimeMillis());
            synchronized (LOCK) {
                JSONArray q = load(c);
                q.put(o);
                save(c, q);
            }
        } catch (Throwable t) {
            Log.w(TAG, "enqueue", t);
            lastError = "Could not queue " + name + ": " + t.getMessage();
        }
    }

    public static String status(Context c) {
        int queued = 0, uploaded = 0;
        try {
            synchronized (LOCK) {
                JSONArray q = load(c);
                for (int i = 0; i < q.length(); i++) {
                    String st = q.getJSONObject(i).optString("state");
                    if ("queued".equals(st)) queued++; else if ("uploaded".equals(st)) uploaded++;
                }
            }
        } catch (Throwable ignored) {}
        StringBuilder sb = new StringBuilder();
        sb.append(enabled(c) ? "On" : "Off").append(". Queued: ").append(queued).append(", uploaded: ").append(uploaded);
        sb.append("\nLast upload: ").append(lastUpload.isEmpty() ? prefs(c).getString("lastUpload", "none") : lastUpload);
        if (!activity.isEmpty()) sb.append("\nNow: ").append(activity);
        String err = lastError.isEmpty() ? prefs(c).getString("lastError", "") : lastError;
        if (!err.isEmpty()) sb.append("\nLast error: ").append(err);
        return sb.toString();
    }

    // ---------- worker ----------
    public void start() {
        try {
            running = true;
            thread = new Thread(this::loop, "cloud-upload");
            thread.setDaemon(true);
            thread.setPriority(Thread.MIN_PRIORITY);
            thread.start();
        } catch (Throwable t) { lastError = "Uploader did not start: " + t; }
    }

    public void stop() {
        running = false;
        try { if (thread != null) thread.interrupt(); } catch (Throwable ignored) {}
        activity = "";
    }

    private void loop() {
        while (running) {
            long sleep = 10000;
            try {
                if (enabled(ctx)) sleep = step();
                else activity = "";
            } catch (Throwable t) {
                Log.w(TAG, "loop", t);
                setError(String.valueOf(t.getMessage() != null ? t.getMessage() : t));
                sleep = 60000;
            }
            try { Thread.sleep(sleep); } catch (InterruptedException e) { return; }
        }
    }

    private void setError(String e) {
        lastError = e;
        try { prefs(ctx).edit().putString("lastError", e).apply(); } catch (Throwable ignored) {}
    }

    /** One unit of work. Returns ms to sleep. */
    private long step() throws Exception {
        sweepLocal();
        if (CloudAuth.account(ctx) == null) { activity = "Not signed in"; return 15000; }
        if (!networkOk()) { activity = wifiOnly(ctx) ? "Waiting for Wi-Fi" : "Waiting for network"; return 20000; }
        enforceCap();
        JSONObject item = null;
        int index = -1;
        long now = System.currentTimeMillis();
        synchronized (LOCK) {
            JSONArray q = load(ctx);
            for (int i = 0; i < q.length(); i++) {
                JSONObject o = q.getJSONObject(i);
                if ("queued".equals(o.optString("state")) && o.optLong("next") <= now) { item = o; index = i; break; }
            }
        }
        if (item == null) { activity = "Idle"; return 10000; }
        String name = item.optString("name");
        activity = "Uploading " + name;
        try {
            long size = localSize(item);
            if (size < 0) { update(index, item, o -> o.put("state", "missing")); setError(name + ": local file is gone, skipped"); return 1000; }
            String folder = folderFor(item.optString("cam"), item.optString("day"));
            String id = upload(folder, name, item, size);
            final long t = System.currentTimeMillis();
            update(index, item, o -> o.put("state", "uploaded").put("driveId", id).put("size", size).put("uploadedAt", t));
            lastUpload = name + " at " + new SimpleDateFormat("dd MMM HH:mm", Locale.US).format(new Date(t));
            prefs(ctx).edit().putString("lastUpload", lastUpload).apply();
            lastError = "";
            prefs(ctx).edit().putString("lastError", "").apply();
            return 500;
        } catch (Throwable e) {
            int a = item.optInt("attempts") + 1;
            long backoff = Math.min(30000L << Math.min(a - 1, 6), 30 * 60000L);
            final long next = System.currentTimeMillis() + backoff;
            update(index, item, o -> o.put("attempts", a).put("next", next));
            setError(name + ": " + e.getMessage() + " (retry in " + backoff / 1000 + " s)");
            activity = "Retrying later";
            return 5000;
        }
    }

    private interface Edit { void apply(JSONObject o) throws Exception; }

    /** Applies an edit to the queue entry (matched by index + added time, in case the queue changed). */
    private void update(int index, JSONObject item, Edit e) throws Exception {
        synchronized (LOCK) {
            JSONArray q = load(ctx);
            for (int i = 0; i < q.length(); i++) {
                JSONObject o = q.getJSONObject(i);
                if (o.optLong("added") == item.optLong("added") && o.optString("name").equals(item.optString("name"))) {
                    e.apply(o);
                    save(ctx, q);
                    return;
                }
            }
        }
    }

    private boolean networkOk() {
        try {
            ConnectivityManager cm = ctx.getSystemService(ConnectivityManager.class);
            if (cm == null) return false;
            boolean wifiOnly = wifiOnly(ctx);
            for (Network n : cm.getAllNetworks()) {
                NetworkCapabilities nc = cm.getNetworkCapabilities(n);
                if (nc == null || !nc.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)) continue;
                if (nc.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) continue;
                if (!wifiOnly) return true;
                if (nc.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) || nc.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)) return true;
            }
        } catch (Throwable ignored) {}
        return false;
    }

    // ---------- local files ----------
    private long localSize(JSONObject it) {
        try {
            String kind = it.optString("kind"), ref = it.optString("ref");
            if ("file".equals(kind)) { File f = new File(ref); return f.exists() ? f.length() : -1; }
            try (ParcelFileDescriptor p = ctx.getContentResolver().openFileDescriptor(Uri.parse(ref), "r")) {
                return p == null ? -1 : p.getStatSize();
            }
        } catch (Throwable t) { return -1; }
    }

    private InputStream open(JSONObject it) throws Exception {
        String kind = it.optString("kind"), ref = it.optString("ref");
        if ("file".equals(kind)) return new FileInputStream(ref);
        InputStream in = ctx.getContentResolver().openInputStream(Uri.parse(ref));
        if (in == null) throw new Exception("cannot open local clip");
        return in;
    }

    private boolean deleteLocal(JSONObject it) {
        try {
            String kind = it.optString("kind"), ref = it.optString("ref");
            ContentResolver cr = ctx.getContentResolver();
            if ("file".equals(kind)) { File f = new File(ref); return !f.exists() || f.delete(); }
            if ("saf".equals(kind)) return DocumentsContract.deleteDocument(cr, Uri.parse(ref));
            return cr.delete(Uri.parse(ref), null, null) >= 0;
        } catch (Throwable t) { Log.w(TAG, "deleteLocal", t); return false; }
    }

    /** Deletes local copies whose upload was confirmed more than N days ago; trims finished entries. */
    private void sweepLocal() throws Exception {
        int days = deleteDays(ctx);
        boolean cap = capMb(ctx) > 0;
        long now = System.currentTimeMillis();
        synchronized (LOCK) {
            JSONArray q = load(ctx), out = new JSONArray();
            boolean changed = false;
            for (int i = 0; i < q.length(); i++) {
                JSONObject o = q.getJSONObject(i);
                String st = o.optString("state");
                if ("uploaded".equals(st) && days > 0 && !o.optBoolean("localDeleted")
                        && now - o.optLong("uploadedAt") > days * 86_400_000L) {
                    if (deleteLocal(o)) { o.put("localDeleted", true); changed = true; }
                }
                // Keep uploaded entries while a cap is set (needed to delete oldest on Drive); keep last 200 otherwise.
                boolean drop = "missing".equals(st) || "driveDeleted".equals(st);
                if (drop) { changed = true; continue; }
                out.put(o);
            }
            if (!cap) {
                int up = 0;
                for (int i = out.length() - 1; i >= 0; i--) if ("uploaded".equals(out.getJSONObject(i).optString("state"))) up++;
                if (up > 200) {
                    JSONArray t = new JSONArray();
                    int skip = up - 200;
                    for (int i = 0; i < out.length(); i++) {
                        JSONObject o = out.getJSONObject(i);
                        boolean finished = "uploaded".equals(o.optString("state")) && (days == 0 || o.optBoolean("localDeleted"));
                        if (finished && skip > 0) { skip--; changed = true; continue; }
                        t.put(o);
                    }
                    out = t;
                }
            }
            if (changed) save(ctx, out);
        }
    }

    /** Deletes the oldest uploaded clips on Drive while the total is above the cap. */
    private void enforceCap() {
        try {
            long cap = capMb(ctx) * 1024L * 1024L;
            if (cap <= 0) return;
            JSONArray q;
            synchronized (LOCK) { q = load(ctx); }
            long total = 0;
            for (int i = 0; i < q.length(); i++) {
                JSONObject o = q.getJSONObject(i);
                if ("uploaded".equals(o.optString("state"))) total += o.optLong("size");
            }
            for (int i = 0; i < q.length() && total > cap; i++) {
                JSONObject o = q.getJSONObject(i);
                if (!"uploaded".equals(o.optString("state"))) continue;
                int code = request("DELETE", "https://www.googleapis.com/drive/v3/files/" + o.optString("driveId"), null, null);
                if (code == 204 || code == 200 || code == 404) {
                    total -= o.optLong("size");
                    update(i, o, x -> x.put("state", "driveDeleted"));
                } else break;
            }
        } catch (Throwable t) { setError("Storage cap: " + t.getMessage()); }
    }

    // ---------- Drive REST v3 ----------
    private String folderFor(String cam, String day) throws Exception {
        String root = folder("MotionAndroid", "root");
        String c = folder(cam, root);
        return folder(day, c);
    }

    private String folder(String name, String parent) throws Exception {
        SharedPreferences p = prefs(ctx);
        String key = "folder:" + parent + "/" + name;
        String cached = p.getString(key, "");
        if (!cached.isEmpty()) return cached;
        String q = "name='" + name.replace("'", "\\'") + "' and mimeType='application/vnd.google-apps.folder' and '"
                + parent + "' in parents and trashed=false";
        StringBuilder body = new StringBuilder();
        int code = request("GET", "https://www.googleapis.com/drive/v3/files?fields=files(id)&q=" + Uri.encode(q), null, body);
        if (code != 200) throw new Exception("Drive folder lookup HTTP " + code);
        JSONArray files = new JSONObject(body.toString()).optJSONArray("files");
        String id;
        if (files != null && files.length() > 0) {
            id = files.getJSONObject(0).getString("id");
        } else {
            JSONObject meta = new JSONObject().put("name", name).put("mimeType", "application/vnd.google-apps.folder")
                    .put("parents", new JSONArray().put(parent));
            body.setLength(0);
            code = request("POST", "https://www.googleapis.com/drive/v3/files?fields=id", meta.toString(), body);
            if (code != 200) throw new Exception("Drive create folder HTTP " + code);
            id = new JSONObject(body.toString()).getString("id");
        }
        p.edit().putString(key, id).apply();
        return id;
    }

    /** Resumable upload; returns the Drive file id. */
    private String upload(String parent, String name, JSONObject item, long size) throws Exception {
        String token = CloudAuth.token(ctx);
        JSONObject meta = new JSONObject().put("name", name).put("parents", new JSONArray().put(parent));
        HttpURLConnection h = (HttpURLConnection) new URL(
                "https://www.googleapis.com/upload/drive/v3/files?uploadType=resumable&fields=id").openConnection();
        String session;
        try {
            h.setConnectTimeout(15000); h.setReadTimeout(30000);
            h.setRequestMethod("POST");
            h.setDoOutput(true);
            h.setRequestProperty("Authorization", "Bearer " + token);
            h.setRequestProperty("Content-Type", "application/json; charset=UTF-8");
            h.setRequestProperty("X-Upload-Content-Type", "video/mp4");
            h.setRequestProperty("X-Upload-Content-Length", String.valueOf(size));
            try (OutputStream os = h.getOutputStream()) { os.write(meta.toString().getBytes(StandardCharsets.UTF_8)); }
            int code = h.getResponseCode();
            if (code == 401) { CloudAuth.clearToken(ctx, token); throw new Exception("authorisation expired, refreshing"); }
            if (code != 200) throw new Exception("Drive start upload HTTP " + code + " " + readErr(h));
            session = h.getHeaderField("Location");
            if (session == null) throw new Exception("Drive gave no upload URL");
        } finally { h.disconnect(); }

        h = (HttpURLConnection) new URL(session).openConnection();
        try {
            h.setConnectTimeout(15000); h.setReadTimeout(60000);
            h.setRequestMethod("PUT");
            h.setDoOutput(true);
            h.setFixedLengthStreamingMode(size);
            h.setRequestProperty("Content-Type", "video/mp4");
            try (InputStream in = open(item); OutputStream os = h.getOutputStream()) {
                byte[] buf = new byte[65536];
                long sent = 0; int n;
                while ((n = in.read(buf)) > 0 && sent < size) {
                    int w = (int) Math.min(n, size - sent);
                    os.write(buf, 0, w); sent += w;
                    if (!running) throw new Exception("stopped");
                }
                if (sent != size) throw new Exception("local file changed size");
            }
            int code = h.getResponseCode();
            if (code != 200 && code != 201) throw new Exception("Drive upload HTTP " + code + " " + readErr(h));
            String id = new JSONObject(readAll(h.getInputStream())).optString("id");
            if (id.isEmpty()) throw new Exception("Drive did not confirm the file");
            return id;
        } finally { h.disconnect(); }
    }

    /** Small JSON request with one token-refresh retry. Returns HTTP code; body appended to out. */
    private int request(String method, String url, String json, StringBuilder out) throws Exception {
        for (int attempt = 0; attempt < 2; attempt++) {
            String token = CloudAuth.token(ctx);
            HttpURLConnection h = (HttpURLConnection) new URL(url).openConnection();
            try {
                h.setConnectTimeout(15000); h.setReadTimeout(30000);
                h.setRequestMethod(method);
                h.setRequestProperty("Authorization", "Bearer " + token);
                if (json != null) {
                    h.setDoOutput(true);
                    h.setRequestProperty("Content-Type", "application/json; charset=UTF-8");
                    try (OutputStream os = h.getOutputStream()) { os.write(json.getBytes(StandardCharsets.UTF_8)); }
                }
                int code = h.getResponseCode();
                if (code == 401 && attempt == 0) { CloudAuth.clearToken(ctx, token); continue; }
                if (out != null && code >= 200 && code < 300) out.append(readAll(h.getInputStream()));
                return code;
            } finally { h.disconnect(); }
        }
        return 401;
    }

    private static String readErr(HttpURLConnection h) {
        try { String s = readAll(h.getErrorStream()); return s.length() > 160 ? s.substring(0, 160) : s; }
        catch (Throwable t) { return ""; }
    }

    private static String readAll(InputStream in) throws Exception {
        if (in == null) return "";
        try (InputStream i = in) {
            ByteArrayOutputStream b = new ByteArrayOutputStream();
            byte[] buf = new byte[8192]; int n;
            while ((n = i.read(buf)) > 0) b.write(buf, 0, n);
            return b.toString("UTF-8");
        }
    }

    // ---------- queue file ----------
    private static JSONArray load(Context c) {
        try {
            File f = new File(c.getFilesDir(), QUEUE_FILE);
            if (!f.exists()) return new JSONArray();
            return new JSONArray(readAll(new FileInputStream(f)));
        } catch (Throwable t) { Log.w(TAG, "load", t); return new JSONArray(); }
    }

    private static void save(Context c, JSONArray q) throws Exception {
        File tmp = new File(c.getFilesDir(), QUEUE_FILE + ".tmp");
        try (FileOutputStream o = new FileOutputStream(tmp)) {
            o.write(q.toString().getBytes(StandardCharsets.UTF_8));
            o.getFD().sync();
        }
        if (!tmp.renameTo(new File(c.getFilesDir(), QUEUE_FILE))) throw new Exception("queue save failed");
    }
}
