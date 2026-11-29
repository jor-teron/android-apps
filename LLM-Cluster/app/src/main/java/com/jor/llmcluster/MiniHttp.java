package com.jor.llmcluster;

import android.util.Log;

import org.json.JSONObject;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Tiny hand-written HTTP/1.1 server on java.net.ServerSocket. One request per connection. */
public final class MiniHttp {
    private static final String TAG = "MiniHttp";

    public interface Handler { void handle(Request req, Response res) throws Exception; }

    public static final class Request {
        public String method = "", path = "", rawQuery = "", remote = "";
        public final Map<String, String> query = new HashMap<>();
        public final Map<String, String> headers = new HashMap<>();
        public byte[] body = new byte[0];
        public String header(String k) { String v = headers.get(k.toLowerCase(Locale.ROOT)); return v == null ? "" : v; }
        public String bodyString() { return new String(body, StandardCharsets.UTF_8); }
        public JSONObject json() throws Exception { return new JSONObject(body.length == 0 ? "{}" : bodyString()); }
    }

    public static final class Response {
        final OutputStream out; boolean sent;
        Response(OutputStream o) { out = o; }
        public void send(int code, String type, byte[] body, String... extraHeaders) throws IOException {
            StringBuilder h = new StringBuilder();
            h.append("HTTP/1.1 ").append(code).append(' ').append(reason(code)).append("\r\n");
            h.append("Content-Type: ").append(type).append("\r\n");
            h.append("Content-Length: ").append(body.length).append("\r\n");
            h.append("Access-Control-Allow-Origin: *\r\nConnection: close\r\n");
            for (String x : extraHeaders) h.append(x).append("\r\n");
            h.append("\r\n");
            out.write(h.toString().getBytes(StandardCharsets.UTF_8));
            out.write(body);
            out.flush();
            sent = true;
        }
        public void json(int code, JSONObject o) throws IOException {
            send(code, "application/json; charset=utf-8", o.toString().getBytes(StandardCharsets.UTF_8));
        }
        public void error(int code, String msg) throws IOException {
            try { json(code, new JSONObject().put("error", msg)); } catch (org.json.JSONException ignored) { }
        }
        /** Starts a streaming body that ends when the connection closes. */
        public void startStream(int code, String type, String... extraHeaders) throws IOException {
            StringBuilder h = new StringBuilder();
            h.append("HTTP/1.1 ").append(code).append(' ').append(reason(code)).append("\r\n");
            h.append("Content-Type: ").append(type).append("\r\n");
            h.append("Cache-Control: no-cache\r\nAccess-Control-Allow-Origin: *\r\nConnection: close\r\n");
            for (String x : extraHeaders) h.append(x).append("\r\n");
            h.append("\r\n");
            out.write(h.toString().getBytes(StandardCharsets.UTF_8));
            out.flush();
            sent = true;
        }
        public void write(String s) throws IOException { out.write(s.getBytes(StandardCharsets.UTF_8)); out.flush(); }
        public void sse(JSONObject o) throws IOException { write("data: " + o.toString() + "\n\n"); }
        public OutputStream raw() { return out; }
    }

    static String reason(int c) {
        switch (c) {
            case 200: return "OK"; case 206: return "Partial Content"; case 400: return "Bad Request";
            case 401: return "Unauthorized"; case 404: return "Not Found"; case 409: return "Conflict";
            case 416: return "Range Not Satisfiable"; case 500: return "Internal Server Error";
            case 503: return "Service Unavailable"; default: return "Status";
        }
    }

    private final int port; private final Handler handler; private final String name;
    private volatile ServerSocket ss; private Thread acceptThread;
    private final ExecutorService pool = Executors.newCachedThreadPool();

    public MiniHttp(String name, int port, Handler h) { this.name = name; this.port = port; this.handler = h; }

    public synchronized void start() throws IOException {
        if (ss != null) return;
        ServerSocket s = new ServerSocket();
        s.setReuseAddress(true);
        s.bind(new InetSocketAddress(port));
        ss = s;
        acceptThread = new Thread(() -> {
            while (!s.isClosed()) {
                try {
                    Socket c = s.accept();
                    pool.execute(() -> serve(c));
                } catch (IOException e) { if (!s.isClosed()) Log.w(TAG, name + " accept: " + e); }
            }
        }, name + "-accept");
        acceptThread.start();
    }

    public synchronized void stop() {
        try { if (ss != null) ss.close(); } catch (IOException ignored) { }
        ss = null;
    }

    public boolean running() { return ss != null; }
    public int port() { return port; }

    private void serve(Socket c) {
        try {
            c.setSoTimeout(30000);
            c.setTcpNoDelay(true);
            InputStream in = new BufferedInputStream(c.getInputStream());
            Request req = parse(in);
            if (req == null) return;
            req.remote = c.getInetAddress().getHostAddress();
            c.setSoTimeout(0);
            Response res = new Response(c.getOutputStream());
            try {
                handler.handle(req, res);
                if (!res.sent) res.error(404, "not found");
            } catch (Exception e) {
                Log.w(TAG, name + " handler: " + e);
                if (!res.sent) { try { res.error(500, String.valueOf(e.getMessage())); } catch (IOException ignored) { } }
            }
        } catch (Exception e) {
            Log.d(TAG, name + " conn: " + e);
        } finally {
            try { c.close(); } catch (IOException ignored) { }
        }
    }

    /** Parses request line + headers + Content-Length body. Package-private for tests. */
    static Request parse(InputStream in) throws IOException {
        ByteArrayOutputStream hb = new ByteArrayOutputStream();
        int state = 0, b;
        while ((b = in.read()) != -1) {
            hb.write(b);
            if (hb.size() > 65536) throw new IOException("headers too large");
            if (b == '\r' && (state == 0 || state == 2)) state++;
            else if (b == '\n' && (state == 1 || state == 3)) { state++; if (state == 4) break; }
            else state = 0;
        }
        if (state != 4) return null;
        String[] lines = hb.toString("UTF-8").split("\r\n");
        String[] first = lines[0].split(" ");
        if (first.length < 2) return null;
        Request r = new Request();
        r.method = first[0].toUpperCase(Locale.ROOT);
        String target = first[1];
        int q = target.indexOf('?');
        r.path = q >= 0 ? target.substring(0, q) : target;
        if (q >= 0) {
            r.rawQuery = target.substring(q + 1);
            for (String kv : r.rawQuery.split("&")) {
                if (kv.isEmpty()) continue;
                int e = kv.indexOf('=');
                String k = e >= 0 ? kv.substring(0, e) : kv, v = e >= 0 ? kv.substring(e + 1) : "";
                r.query.put(URLDecoder.decode(k, "UTF-8"), URLDecoder.decode(v, "UTF-8"));
            }
        }
        for (int i = 1; i < lines.length; i++) {
            int c = lines[i].indexOf(':');
            if (c > 0) r.headers.put(lines[i].substring(0, c).trim().toLowerCase(Locale.ROOT), lines[i].substring(c + 1).trim());
        }
        String cl = r.headers.get("content-length");
        if (cl != null) {
            int n = Integer.parseInt(cl.trim());
            if (n < 0 || n > 16 * 1024 * 1024) throw new IOException("body too large");
            byte[] body = new byte[n];
            int off = 0;
            while (off < n) { int k = in.read(body, off, n - off); if (k < 0) throw new IOException("short body"); off += k; }
            r.body = body;
        } else if ("chunked".equalsIgnoreCase(r.headers.get("transfer-encoding"))) {
            ByteArrayOutputStream bo = new ByteArrayOutputStream();
            while (true) {
                String sz = readLine(in);
                int n = Integer.parseInt(sz.split(";")[0].trim(), 16);
                if (n == 0) { readLine(in); break; }
                for (int i = 0; i < n; i++) { int x = in.read(); if (x < 0) throw new IOException("short chunk"); bo.write(x); }
                readLine(in);
                if (bo.size() > 16 * 1024 * 1024) throw new IOException("body too large");
            }
            r.body = bo.toByteArray();
        }
        return r;
    }

    private static String readLine(InputStream in) throws IOException {
        StringBuilder sb = new StringBuilder();
        int b;
        while ((b = in.read()) != -1 && b != '\n') if (b != '\r') sb.append((char) b);
        return sb.toString();
    }

    /** Accepts X-PIN header, "Authorization: Bearer PIN" or ?pin= query. */
    public static boolean pinOk(Request r) {
        String pin = Prefs.pin();
        if (pin.equals(r.header("x-pin"))) return true;
        String a = r.header("authorization");
        if (a.regionMatches(true, 0, "Bearer ", 0, 7) && pin.equals(a.substring(7).trim())) return true;
        return pin.equals(r.query.get("pin"));
    }
}
