package com.jor.llmcluster;

import java.nio.charset.StandardCharsets;
import java.util.List;

/** Thin JNI wrapper around llama.cpp (see app/src/main/cpp). One loaded model per process. */
public final class LlamaEngine {
    static { System.loadLibrary("llmcluster"); }

    public interface PieceCallback { boolean onPiece(byte[] utf8); }

    public static final class Stats {
        public boolean ok; public int promptTokens, cachedTokens, genTokens, dropped;
        public long promptMs, genMs; public String finish; public String error;
        public double tps() { return genMs > 0 ? genTokens * 1000.0 / genMs : 0; }
    }

    private static native void nativeInit(String libDir);
    private static native long nativeLoad(String path, int nCtx, int nThreads);
    private static native String nativeLastError();
    private static native void nativeFree(long h);
    private static native String nativeInfo(long h);
    private static native long[] nativeGenerate(long h, String[] roles, String[] contents, boolean thinking, int maxTokens, Object cb);

    private static boolean inited;
    private volatile long handle;
    private volatile String modelPath;

    public static synchronized void init(String nativeLibDir) {
        if (inited) return;
        nativeInit(nativeLibDir);
        inited = true;
    }

    public synchronized boolean load(String path, int nCtx, int nThreads) {
        free();
        handle = nativeLoad(path, nCtx, nThreads);
        if (handle != 0) modelPath = path;
        return handle != 0;
    }

    public synchronized void free() {
        if (handle != 0) { nativeFree(handle); handle = 0; modelPath = null; }
    }

    public boolean isLoaded() { return handle != 0; }
    public String modelPath() { return modelPath; }
    public static String lastError() { return nativeLastError(); }
    public synchronized String info() { return handle != 0 ? nativeInfo(handle) : ""; }

    /** Blocking generation. Callback returns false to cancel. */
    public synchronized Stats generate(List<String[]> msgs, boolean thinking, int maxTokens, PieceCallback cb) {
        Stats s = new Stats();
        if (handle == 0) { s.error = "model not loaded"; return s; }
        String[] roles = new String[msgs.size()], contents = new String[msgs.size()];
        for (int i = 0; i < msgs.size(); i++) { roles[i] = msgs.get(i)[0]; contents[i] = msgs.get(i)[1]; }
        long[] r = nativeGenerate(handle, roles, contents, thinking, maxTokens, cb);
        s.ok = r[0] == 1; s.promptTokens = (int) r[1]; s.cachedTokens = (int) r[2]; s.genTokens = (int) r[3];
        s.promptMs = r[4]; s.genMs = r[5]; s.dropped = (int) r[6];
        s.finish = r[7] == 0 ? "stop" : r[7] == 1 ? "length" : r[7] == 2 ? "abort" : "error";
        if (!s.ok) s.error = nativeLastError();
        return s;
    }

    static String utf8(byte[] b) { return new String(b, StandardCharsets.UTF_8); }
}
