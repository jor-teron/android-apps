package com.jor.llmcluster;

import android.content.Context;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.util.ArrayList;
import java.util.List;

/**
 * Preset model list. v0.1 is hard-coded below. It already uses the same JSON schema a remote
 * list would use, so a later version can fetch e.g. a models.json from Jor's GitHub repo
 * (raw URL), cache it in files/presets.json and fall back to PRESETS_JSON — no new APK needed
 * to add models.
 */
public final class ModelCatalog {
    public static final String PRESETS_JSON = "[" +
            "{\"id\":\"qwen3-0.6b-q4km\"," +
            "\"name\":\"Qwen3 0.6B (Q4_K_M)\"," +
            "\"file\":\"Qwen3-0.6B-Q4_K_M.gguf\"," +
            "\"url\":\"https://huggingface.co/unsloth/Qwen3-0.6B-GGUF/resolve/main/Qwen3-0.6B-Q4_K_M.gguf\"," +
            "\"size\":396705472," +
            "\"note\":\"Demo model. Thinking + chat. Needs about 1 GB free RAM.\"}" +
            "]";

    public static final class Entry {
        public String id, name, file, url, note; public long size;
    }

    public static List<Entry> list() {
        List<Entry> out = new ArrayList<>();
        try {
            JSONArray a = new JSONArray(PRESETS_JSON);
            for (int i = 0; i < a.length(); i++) {
                JSONObject o = a.getJSONObject(i);
                Entry e = new Entry();
                e.id = o.getString("id"); e.name = o.getString("name"); e.file = o.getString("file");
                e.url = o.getString("url"); e.size = o.optLong("size", 0); e.note = o.optString("note", "");
                out.add(e);
            }
        } catch (Exception ignored) { }
        return out;
    }

    public static Entry byFile(String file) {
        for (Entry e : list()) if (e.file.equals(file)) return e;
        return null;
    }

    public static File dir(Context c) { File d = new File(c.getFilesDir(), "models"); d.mkdirs(); return d; }
    public static File file(Context c, String name) { return new File(dir(c), name); }
    public static File part(Context c, String name) { return new File(dir(c), name + ".part"); }
    public static boolean present(Context c, String name) { return !name.isEmpty() && file(c, name).isFile(); }

    /** Names of complete .gguf files on this phone. */
    public static JSONArray localFiles(Context c) {
        JSONArray a = new JSONArray();
        File[] fs = dir(c).listFiles();
        if (fs != null) for (File f : fs) if (f.getName().endsWith(".gguf")) a.put(f.getName());
        return a;
    }

    public static String mb(long bytes) { return String.format(java.util.Locale.US, "%.0f MB", bytes / 1048576.0); }
}
