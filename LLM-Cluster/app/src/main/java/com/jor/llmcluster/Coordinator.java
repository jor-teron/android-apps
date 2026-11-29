package com.jor.llmcluster;

import android.util.Log;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Coordinator role: tracks workers, queues chat jobs and streams them from a free worker. */
public final class Coordinator {
    private static final String TAG = "Coordinator";

    public static final class Worker {
        public final String host; public final int port; public boolean local, manual;
        public volatile JSONObject status; public volatile long lastOk, lastTry; public volatile boolean inFlight;
        Worker(String h, int p) { host = h; port = p; }
        public String key() { return host + ":" + port; }
        public boolean online() { return status != null && System.currentTimeMillis() - lastOk < 10000; }
        public String state() { return online() ? status.optString("state", "?") : "offline"; }
        public String name() { return status != null ? status.optString("name", host) : (local ? Prefs.deviceName() : host); }
        public String id() { return status != null ? status.optString("id", "") : ""; }
        public boolean usable() { return online() && "free".equals(state()) && !inFlight; }
    }

    public interface Listener {
        void onStatus(String s);                 // "Queued…", "Worker: X", "Retrying…"
        void onReset();                          // a worker failed mid-reply; output restarts
        void onThink(String s);
        void onText(String s);
        void onProgress(int tokens, double tps, String worker);
        void onDone(JSONObject stats);           // tokens, tps, worker, finish...
        void onError(String msg);
    }

    public static final class Job {
        public volatile boolean cancelled; volatile HttpURLConnection conn;
        public void cancel() { cancelled = true; HttpURLConnection c = conn; if (c != null) c.disconnect(); }
    }

    private final Map<String, Worker> workers = new ConcurrentHashMap<>();
    private final ArrayDeque<Job> queue = new ArrayDeque<>();
    private final ExecutorService pollPool = Executors.newFixedThreadPool(4);
    private final Discovery discovery;
    private volatile boolean running;
    private Thread poller;
    private int rr;

    public Coordinator(Discovery d) { discovery = d; }

    public void start() {
        running = true;
        poller = new Thread(() -> {
            while (running) {
                try { pollOnce(); } catch (Exception e) { Log.w(TAG, "poll: " + e); }
                try { Thread.sleep(3000); } catch (InterruptedException e) { return; }
            }
        }, "coord-poll");
        poller.start();
    }

    public void stop() {
        running = false;
        if (poller != null) poller.interrupt();
        synchronized (queue) { for (Job j : queue) j.cancel(); queue.clear(); queue.notifyAll(); }
    }

    /** Rebuild the worker list (local + manual + discovered) and refresh /status of each. */
    private void pollOnce() {
        Map<String, Worker> want = new LinkedHashMap<>();
        if (Prefs.runsWorker()) { Worker w = get("127.0.0.1", Prefs.WORKER_PORT); w.local = true; want.put(w.key(), w); }
        for (String s : Prefs.manualIps().split("[,\\s]+")) {
            s = s.trim();
            if (s.isEmpty()) continue;
            String h = s; int p = Prefs.WORKER_PORT;
            int c = s.lastIndexOf(':');
            if (c > 0) { h = s.substring(0, c); try { p = Integer.parseInt(s.substring(c + 1)); } catch (Exception ignored) { } }
            Worker w = get(h, p); w.manual = true; want.put(w.key(), w);
        }
        if (discovery != null) for (Discovery.Peer p : discovery.peers()) {
            Worker w = get(p.host, p.port); want.putIfAbsent(w.key(), w);
        }
        workers.keySet().retainAll(want.keySet());
        List<java.util.concurrent.Future<?>> fs = new ArrayList<>();
        for (Worker w : want.values()) fs.add(pollPool.submit(() -> refresh(w)));
        for (java.util.concurrent.Future<?> f : fs) { try { f.get(); } catch (Exception ignored) { } }
        // drop duplicates of the same node (e.g. manual IP == discovered IP == ourselves)
        Set<String> ids = new HashSet<>();
        Worker local = workers.get("127.0.0.1:" + Prefs.WORKER_PORT);
        if (local != null && !local.id().isEmpty()) ids.add(local.id());
        for (Worker w : new ArrayList<>(workers.values())) {
            if (w.local || w.id().isEmpty()) continue;
            if (!ids.add(w.id()) || (Hub.nodeId().equals(w.id()) && local != null)) workers.remove(w.key());
        }
        synchronized (queue) { queue.notifyAll(); }
    }

    private Worker get(String h, int p) {
        String k = h + ":" + p;
        Worker w = workers.get(k);
        if (w == null) { w = new Worker(h, p); workers.put(k, w); }
        return w;
    }

    private void refresh(Worker w) {
        w.lastTry = System.currentTimeMillis();
        try {
            JSONObject s = getJson("http://" + w.key() + "/status", 2500);
            if (s != null && "llmcluster".equals(s.optString("app"))) { w.status = s; w.lastOk = System.currentTimeMillis(); }
        } catch (Exception e) { /* stays offline */ }
    }

    public static JSONObject getJson(String url, int timeout) throws Exception {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        c.setConnectTimeout(timeout); c.setReadTimeout(timeout);
        c.setRequestProperty("X-PIN", Prefs.pin());
        try {
            if (c.getResponseCode() != 200) return null;
            return new JSONObject(readAll(c.getInputStream()));
        } finally { c.disconnect(); }
    }

    static String readAll(InputStream in) throws Exception {
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        byte[] buf = new byte[8192]; int k;
        while ((k = in.read(buf)) > 0) b.write(buf, 0, k);
        return b.toString("UTF-8");
    }

    public List<Worker> workers() {
        List<Worker> l = new ArrayList<>(workers.values());
        l.sort((a, b) -> a.local != b.local ? (a.local ? -1 : 1) : a.name().compareToIgnoreCase(b.name()));
        return l;
    }

    /** {tokens, avg tok/s, online, free} across all known workers. */
    public double[] totals() {
        long tok = 0, ms = 0; int online = 0, free = 0;
        for (Worker w : workers.values()) {
            if (w.status != null) { tok += w.status.optLong("tokens_served"); ms += w.status.optLong("gen_ms"); }
            if (w.online()) online++;
            if (w.usable()) free++;
        }
        return new double[]{tok, ms > 0 ? tok * 1000.0 / ms : 0, online, free};
    }

    public int queued() { synchronized (queue) { return queue.size(); } }

    private Worker pick(Set<String> tried) {
        List<Worker> c = new ArrayList<>();
        for (Worker w : workers()) if (w.usable() && !tried.contains(w.key())) c.add(w);
        if (c.isEmpty()) return null;
        Worker w = c.get(Math.floorMod(rr++, c.size()));
        w.inFlight = true;
        return w;
    }

    private boolean anyCandidate(Set<String> tried) {
        for (Worker w : workers.values()) {
            if (tried.contains(w.key()) || !w.online()) continue;
            String s = w.state();
            if (s.equals("free") || s.equals("busy") || s.equals("loading")) return true;
        }
        return false;
    }

    /**
     * Blocking: waits in the FIFO queue for a free worker, streams the reply, retries another
     * worker on failure (up to 3 attempts). Queue wait gives up after 10 minutes.
     */
    public void run(Job job, List<String[]> msgs, boolean thinking, int maxTokens, Listener l) {
        Set<String> tried = new HashSet<>();
        long deadline = System.currentTimeMillis() + 10 * 60 * 1000L;
        String lastErr = "no workers available";
        for (int attempt = 0; attempt < 3 && !job.cancelled; attempt++) {
            Worker w = null;
            synchronized (queue) {
                queue.add(job);
                try {
                    while (!job.cancelled) {
                        if (queue.peek() == job) {
                            w = pick(tried);
                            if (w != null) break;
                            if (!anyCandidate(tried) && System.currentTimeMillis() - startTime > 8000) {
                                lastErr = tried.isEmpty() ? "No free worker: all are offline, paused (low battery) or have no model loaded" : lastErr;
                                break;
                            }
                        }
                        int pos = 0; for (Job j : queue) { if (j == job) break; pos++; }
                        l.onStatus(pos > 0 ? "Queued (" + pos + " ahead)" : "Waiting for a free worker…");
                        if (System.currentTimeMillis() > deadline) { lastErr = "timed out waiting for a worker"; break; }
                        queue.wait(500);
                    }
                } catch (InterruptedException e) { job.cancelled = true; }
                finally { queue.remove(job); queue.notifyAll(); }
            }
            if (job.cancelled) { l.onError("cancelled"); return; }
            if (w == null) { l.onError(lastErr); return; }
            if (attempt > 0) l.onReset();
            l.onStatus("Worker: " + w.name());
            try {
                String err = stream(job, w, msgs, thinking, maxTokens, l);
                if (err == null) return;
                lastErr = err;
            } catch (Exception e) {
                lastErr = w.name() + ": " + e.getMessage();
            } finally {
                final Worker fw = w;
                fw.inFlight = false;
                pollPool.submit(() -> refresh(fw));
                synchronized (queue) { queue.notifyAll(); }
            }
            if (job.cancelled) { l.onError("cancelled"); return; }
            tried.add(w.key());
            l.onStatus("Retrying on another worker…");
        }
        l.onError(lastErr);
    }

    private final long startTime = System.currentTimeMillis();

    /** @return null on success, else an error message (caller may retry elsewhere). */
    private String stream(Job job, Worker w, List<String[]> msgs, boolean thinking, int maxTokens, Listener l) throws Exception {
        JSONArray arr = new JSONArray();
        for (String[] m : msgs) arr.put(new JSONObject().put("role", m[0]).put("content", m[1]));
        byte[] body = new JSONObject().put("messages", arr).put("thinking", thinking).put("max_tokens", maxTokens)
                .toString().getBytes(StandardCharsets.UTF_8);
        HttpURLConnection c = (HttpURLConnection) new URL("http://" + w.key() + "/generate").openConnection();
        job.conn = c;
        c.setConnectTimeout(4000);
        c.setReadTimeout(120000);   // long prompt processing on slow phones
        c.setDoOutput(true);
        c.setRequestMethod("POST");
        c.setRequestProperty("Content-Type", "application/json");
        c.setRequestProperty("X-PIN", Prefs.pin());
        c.setFixedLengthStreamingMode(body.length);
        try {
            try (OutputStream o = c.getOutputStream()) { o.write(body); }
            int code = c.getResponseCode();
            if (code != 200) {
                String e = "";
                try { e = new JSONObject(readAll(c.getErrorStream())).optString("error"); } catch (Exception ignored) { }
                return w.name() + ": " + (e.isEmpty() ? "HTTP " + code : e);
            }
            BufferedReader r = new BufferedReader(new InputStreamReader(c.getInputStream(), StandardCharsets.UTF_8));
            String line;
            String name = w.name();
            while ((line = r.readLine()) != null) {
                if (job.cancelled) return "cancelled";
                if (!line.startsWith("data: ")) continue;
                JSONObject ev = new JSONObject(line.substring(6));
                switch (ev.optString("t")) {
                    case "think": l.onThink(ev.optString("s")); l.onProgress(ev.optInt("n"), ev.optDouble("tps", 0), name); break;
                    case "text": l.onText(ev.optString("s")); l.onProgress(ev.optInt("n"), ev.optDouble("tps", 0), name); break;
                    case "done": ev.put("worker", name); l.onDone(ev); return null;
                    case "error": return name + ": " + ev.optString("msg");
                }
            }
            return job.cancelled ? "cancelled" : name + ": connection closed early";
        } finally {
            job.conn = null;
            c.disconnect();
        }
    }
}
