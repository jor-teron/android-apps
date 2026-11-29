package com.jor.llmcluster;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.os.BatteryManager;
import android.os.Build;
import android.os.PowerManager;
import android.os.SystemClock;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;

/** Worker role: owns the llama.cpp engine and the LAN HTTP API on port 8765. */
public final class WorkerNode {
    private static final String TAG = "WorkerNode";
    public static final int CTX = 4096;

    private final Context ctx;
    private final LlamaEngine engine = new LlamaEngine();
    private final MiniHttp http;
    private final AtomicBoolean busy = new AtomicBoolean(false);
    private PowerManager.WakeLock genLock;

    public volatile String loadState = "none";   // none | loading | ready | error
    public volatile String loadError = "";
    public volatile String loadedFile = "";
    public volatile int battery = -1;
    public volatile boolean charging;
    public volatile float tempC;
    public volatile int liveTokens; public volatile double liveTps;
    private volatile boolean cancelAll;

    private final BroadcastReceiver batt = new BroadcastReceiver() {
        @Override public void onReceive(Context c, Intent i) { readBattery(i); }
    };

    public WorkerNode(Context c) {
        ctx = c.getApplicationContext();
        http = new MiniHttp("worker", Prefs.WORKER_PORT, this::handle);
    }

    public void start() {
        Intent sticky = ctx.registerReceiver(batt, new IntentFilter(Intent.ACTION_BATTERY_CHANGED));
        if (sticky != null) readBattery(sticky);
        try { http.start(); } catch (IOException e) { Log.e(TAG, "server: " + e); loadError = "port " + Prefs.WORKER_PORT + " busy: " + e.getMessage(); }
        PowerManager pm = (PowerManager) ctx.getSystemService(Context.POWER_SERVICE);
        genLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "llmcluster:generate");
        genLock.setReferenceCounted(false);
        reloadModel();
    }

    public void stop() {
        cancelAll = true;
        try { ctx.unregisterReceiver(batt); } catch (Exception ignored) { }
        http.stop();
        new Thread(() -> { engine.free(); }).start();
        if (genLock != null && genLock.isHeld()) genLock.release();
    }

    private void readBattery(Intent i) {
        int level = i.getIntExtra(BatteryManager.EXTRA_LEVEL, -1), scale = i.getIntExtra(BatteryManager.EXTRA_SCALE, 100);
        if (level >= 0 && scale > 0) battery = level * 100 / scale;
        charging = i.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) != 0;
        tempC = i.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, 0) / 10f;
    }

    /** Loads the active model (if present) in the background. */
    public void reloadModel() {
        String f = Prefs.activeModel();
        if (f.isEmpty() || !ModelCatalog.present(ctx, f)) {
            new Thread(engine::free).start();
            loadState = "none"; loadedFile = ""; return;
        }
        if (f.equals(loadedFile) && ("ready".equals(loadState) || "loading".equals(loadState))) return;
        loadState = "loading"; loadedFile = f;
        new Thread(() -> {
            LlamaEngine.init(ctx.getApplicationInfo().nativeLibraryDir);
            int cores = Runtime.getRuntime().availableProcessors();
            int threads = Math.max(2, Math.min(4, cores));
            boolean ok = engine.load(ModelCatalog.file(ctx, f).getAbsolutePath(), CTX, threads);
            if (!f.equals(loadedFile)) return;
            loadState = ok ? "ready" : "error";
            loadError = ok ? "" : LlamaEngine.lastError();
            Log.i(TAG, "load " + f + " ok=" + ok + " " + engine.info());
        }, "model-load").start();
    }

    public boolean paused() { return battery >= 0 && battery < 20 && !charging; }

    /** free | busy | paused | loading | no_model | error */
    public String state() {
        if (paused()) return "paused";
        if (busy.get()) return "busy";
        switch (loadState) {
            case "ready": return "free";
            case "loading": return "loading";
            case "error": return "error";
            default: return "no_model";
        }
    }

    public static String label(String state) {
        switch (state) {
            case "free": return "Free";
            case "busy": return "Busy";
            case "paused": return "Paused (low battery)";
            case "loading": return "Loading model";
            case "no_model": return "No model";
            case "error": return "Model error";
            case "offline": return "Offline";
            default: return state;
        }
    }

    public JSONObject status() {
        JSONObject o = new JSONObject();
        try {
            long tok = Prefs.tokensServed(), ms = Prefs.genMsTotal();
            o.put("app", "llmcluster").put("version", "0.1").put("id", Hub.nodeId())
             .put("name", Prefs.deviceName()).put("model_device", Build.MODEL)
             .put("role", Prefs.mode()).put("state", state())
             .put("battery", battery).put("charging", charging).put("temp_c", tempC)
             .put("tokens_served", tok).put("gen_ms", ms)
             .put("avg_tps", ms > 0 ? Math.round(tok * 10000.0 / ms) / 10.0 : 0)
             .put("model", loadedFile).put("model_loaded", "ready".equals(loadState))
             .put("load_error", loadError).put("ctx", CTX)
             .put("models", ModelCatalog.localFiles(ctx))
             .put("live_tokens", busy.get() ? liveTokens : 0).put("live_tps", busy.get() ? liveTps : 0);
        } catch (Exception ignored) { }
        return o;
    }

    public String engineInfo() { return engine.info(); }
    public boolean serverRunning() { return http.running(); }

    private void handle(MiniHttp.Request req, MiniHttp.Response res) throws Exception {
        if (req.path.equals("/ping")) { res.json(200, new JSONObject().put("app", "llmcluster")); return; }
        if (!MiniHttp.pinOk(req)) { res.error(401, "bad pin"); return; }
        switch (req.path) {
            case "/status": res.json(200, status()); return;
            case "/generate":
                if (!"POST".equals(req.method)) { res.error(400, "POST only"); return; }
                generate(req, res); return;
            case "/model": serveModel(req, res); return;
            default: res.error(404, "not found");
        }
    }

    /**
     * POST /generate {messages:[{role,content}], thinking:bool, max_tokens:int}
     * Streams SSE: {"t":"think"|"text","s":piece,"n":tokens,"tps":x} ... {"t":"done",...} or {"t":"error","msg":..}
     */
    private void generate(MiniHttp.Request req, MiniHttp.Response res) throws Exception {
        if (paused()) { res.error(503, "paused"); return; }
        if (!"ready".equals(loadState)) { res.error(409, "no model loaded"); return; }
        if (!busy.compareAndSet(false, true)) { res.error(503, "busy"); return; }
        try {
            JSONObject body = req.json();
            JSONArray arr = body.optJSONArray("messages");
            List<String[]> msgs = new ArrayList<>();
            if (arr != null) for (int i = 0; i < arr.length(); i++) {
                JSONObject m = arr.getJSONObject(i);
                msgs.add(new String[]{m.optString("role", "user"), m.optString("content", "")});
            }
            if (msgs.isEmpty()) { res.error(400, "no messages"); return; }
            boolean thinking = body.optBoolean("thinking", true);
            int maxTok = Math.max(16, Math.min(body.optInt("max_tokens", 1024), CTX - 256));

            res.startStream(200, "text/event-stream; charset=utf-8");
            genLock.acquire(15 * 60 * 1000L);
            cancelAll = false;
            liveTokens = 0; liveTps = 0;
            final long t0 = SystemClock.elapsedRealtime();
            final long[] firstTok = {0};
            final boolean[] gone = {false};
            final int[] n = {0};
            ThinkSplitter sp = new ThinkSplitter(new ThinkSplitter.Sink() {
                @Override public void think(String s) { send("think", s); }
                @Override public void text(String s) { send("text", s); }
                void send(String t, String s) {
                    if (gone[0]) return;
                    try {
                        long el = SystemClock.elapsedRealtime() - firstTok[0];
                        res.sse(new JSONObject().put("t", t).put("s", s).put("n", n[0])
                                .put("tps", el > 0 ? Math.round(n[0] * 10000.0 / el) / 10.0 : 0));
                    } catch (Exception e) { gone[0] = true; }
                }
            });
            LlamaEngine.Stats st = engine.generate(msgs, thinking, maxTok, utf8 -> {
                if (firstTok[0] == 0) firstTok[0] = SystemClock.elapsedRealtime();
                n[0]++;
                long el = SystemClock.elapsedRealtime() - firstTok[0];
                liveTokens = n[0]; liveTps = el > 0 ? n[0] * 1000.0 / el : 0;
                sp.feed(LlamaEngine.utf8(utf8));
                return !gone[0] && !cancelAll;
            });
            sp.flush();
            if (st.ok) Prefs.addServed(st.genTokens, st.genMs);
            if (!gone[0]) {
                JSONObject done = new JSONObject().put("t", st.ok ? "done" : "error");
                if (st.ok) {
                    done.put("tokens", st.genTokens).put("tps", Math.round(st.tps() * 10) / 10.0)
                        .put("prompt_tokens", st.promptTokens).put("cached_tokens", st.cachedTokens)
                        .put("prompt_ms", st.promptMs).put("gen_ms", st.genMs).put("dropped", st.dropped)
                        .put("finish", st.finish).put("worker", Prefs.deviceName())
                        .put("total_ms", SystemClock.elapsedRealtime() - t0);
                } else done.put("msg", st.error);
                try { res.sse(done); } catch (IOException ignored) { }
            }
        } finally {
            busy.set(false);
            liveTokens = 0; liveTps = 0;
            if (genLock.isHeld()) genLock.release();
        }
    }

    /** GET /model?file=X  - lets another phone copy the GGUF over the LAN (supports Range resume). */
    private void serveModel(MiniHttp.Request req, MiniHttp.Response res) throws Exception {
        String name = req.query.get("file");
        if (name == null || name.contains("/") || name.contains("..") || !name.endsWith(".gguf")) { res.error(400, "bad file"); return; }
        File f = ModelCatalog.file(ctx, name);
        if (!f.isFile()) { res.error(404, "no such model"); return; }
        long len = f.length(), start = 0;
        String range = req.header("range");
        if (range.startsWith("bytes=")) {
            try { start = Long.parseLong(range.substring(6, range.indexOf('-'))); } catch (Exception ignored) { }
            if (start >= len) { res.send(416, "text/plain", new byte[0], "Content-Range: bytes */" + len); return; }
        }
        OutputStream out = res.raw();
        String head = (start > 0 ? "HTTP/1.1 206 Partial Content\r\nContent-Range: bytes " + start + "-" + (len - 1) + "/" + len + "\r\n"
                : "HTTP/1.1 200 OK\r\n") + "Content-Type: application/octet-stream\r\nAccept-Ranges: bytes\r\nContent-Length: "
                + (len - start) + "\r\nConnection: close\r\n\r\n";
        out.write(head.getBytes("UTF-8"));
        res.sent = true;
        try (FileInputStream in = new FileInputStream(f)) {
            in.getChannel().position(start);
            byte[] buf = new byte[256 * 1024];
            int k;
            while ((k = in.read(buf)) > 0) out.write(buf, 0, k);
        }
        out.flush();
    }
}
