package com.jor.llmcluster;

import android.content.Context;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.UUID;

/**
 * Conversations as JSON files in files/chats/<id>.json:
 * {id, title, updated, messages:[{role, content, thinking?, stats?}]}
 */
public final class ChatStore {
    private static File dir(Context c) { File d = new File(c.getFilesDir(), "chats"); d.mkdirs(); return d; }

    public static JSONObject create() {
        try {
            return new JSONObject().put("id", UUID.randomUUID().toString().substring(0, 8))
                    .put("title", "New chat").put("updated", System.currentTimeMillis()).put("messages", new JSONArray());
        } catch (Exception e) { throw new RuntimeException(e); }
    }

    public static synchronized void save(Context c, JSONObject conv) {
        try {
            conv.put("updated", System.currentTimeMillis());
            File f = new File(dir(c), conv.getString("id") + ".json"), tmp = new File(dir(c), conv.getString("id") + ".tmp");
            try (FileOutputStream o = new FileOutputStream(tmp)) { o.write(conv.toString().getBytes(StandardCharsets.UTF_8)); }
            tmp.renameTo(f);
        } catch (Exception ignored) { }
    }

    public static synchronized JSONObject load(Context c, String id) {
        try {
            return new JSONObject(new String(Files.readAllBytes(new File(dir(c), id + ".json").toPath()), StandardCharsets.UTF_8));
        } catch (Exception e) { return null; }
    }

    public static synchronized void delete(Context c, String id) { new File(dir(c), id + ".json").delete(); }

    /** Newest first. */
    public static List<JSONObject> list(Context c) {
        List<JSONObject> out = new ArrayList<>();
        File[] fs = dir(c).listFiles();
        if (fs != null) for (File f : fs) {
            if (!f.getName().endsWith(".json")) continue;
            JSONObject o = load(c, f.getName().substring(0, f.getName().length() - 5));
            if (o != null) out.add(o);
        }
        Collections.sort(out, (a, b) -> Long.compare(b.optLong("updated"), a.optLong("updated")));
        return out;
    }

    /**
     * Recent history that fits the context: newest first until the budget runs out.
     * Rough estimate ~3 chars per token. Thinking text is never sent back (Qwen3 guidance).
     */
    public static List<String[]> trimmedHistory(JSONArray msgs, int ctx, int maxReply) {
        int budget = Math.max(512, ctx - Math.min(maxReply, ctx / 2) - 200);
        List<String[]> out = new ArrayList<>();
        int used = 0;
        for (int i = msgs.length() - 1; i >= 0; i--) {
            JSONObject m = msgs.optJSONObject(i);
            if (m == null) continue;
            String content = m.optString("content", "");
            if (content.isEmpty() && "assistant".equals(m.optString("role"))) continue;
            int cost = content.length() / 3 + 8;
            if (!out.isEmpty() && used + cost > budget) break;
            used += cost;
            out.add(0, new String[]{m.optString("role"), content});
        }
        // history must start with a user turn
        while (!out.isEmpty() && !"user".equals(out.get(0)[0]) && !"system".equals(out.get(0)[0])) out.remove(0);
        return out;
    }
}
