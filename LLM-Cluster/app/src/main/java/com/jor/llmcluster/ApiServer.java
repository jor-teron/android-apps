package com.jor.llmcluster;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;

/** OpenAI-compatible API on the coordinator: POST /v1/chat/completions (stream + non-stream), GET /v1/models. */
public final class ApiServer {
    private final Coordinator coord;
    private final MiniHttp http;

    public ApiServer(Coordinator c) { coord = c; http = new MiniHttp("api", Prefs.API_PORT, this::handle); }
    public void start() throws IOException { http.start(); }
    public void stop() { http.stop(); }
    public boolean running() { return http.running(); }

    static String modelId() {
        String m = Prefs.activeModel();
        return m.isEmpty() ? "qwen3-0.6b" : m.replace(".gguf", "").toLowerCase();
    }

    private void handle(MiniHttp.Request req, MiniHttp.Response res) throws Exception {
        if ("OPTIONS".equals(req.method)) {
            res.send(204, "text/plain", new byte[0], "Access-Control-Allow-Headers: Authorization, Content-Type", "Access-Control-Allow-Methods: GET, POST, OPTIONS");
            return;
        }
        if (req.path.equals("/")) {
            res.send(200, "text/plain; charset=utf-8", ("LLM Cluster coordinator v0.1\nPOST /v1/chat/completions  (Authorization: Bearer <PIN>)\nGET /v1/models\n").getBytes("UTF-8"));
            return;
        }
        if (!MiniHttp.pinOk(req)) { res.json(401, err("invalid PIN (use Authorization: Bearer <PIN>)", "invalid_api_key")); return; }
        if (req.path.equals("/v1/models")) {
            res.json(200, new JSONObject().put("object", "list").put("data", new JSONArray()
                    .put(new JSONObject().put("id", modelId()).put("object", "model").put("owned_by", "llmcluster"))));
            return;
        }
        if (req.path.equals("/v1/cluster")) {
            JSONArray a = new JSONArray();
            for (Coordinator.Worker w : coord.workers()) a.put(new JSONObject().put("addr", w.key()).put("state", w.state()).put("status", w.status));
            double[] t = coord.totals();
            res.json(200, new JSONObject().put("workers", a).put("total_tokens", (long) t[0]).put("avg_tps", t[1]));
            return;
        }
        if (!req.path.equals("/v1/chat/completions") || !"POST".equals(req.method)) { res.json(404, err("not found", "not_found")); return; }
        chat(req, res);
    }

    private static JSONObject err(String msg, String code) {
        try { return new JSONObject().put("error", new JSONObject().put("message", msg).put("type", "invalid_request_error").put("code", code)); }
        catch (Exception e) { return new JSONObject(); }
    }

    /** OpenAI content may be a string or an array of {type:"text", text:"..."} parts. */
    static String content(Object c) {
        if (c instanceof String) return (String) c;
        if (c instanceof JSONArray) {
            StringBuilder sb = new StringBuilder();
            JSONArray a = (JSONArray) c;
            for (int i = 0; i < a.length(); i++) { JSONObject p = a.optJSONObject(i); if (p != null) sb.append(p.optString("text", "")); }
            return sb.toString();
        }
        return c == null || c == JSONObject.NULL ? "" : c.toString();
    }

    private void chat(MiniHttp.Request req, MiniHttp.Response res) throws Exception {
        JSONObject b = req.json();
        JSONArray in = b.optJSONArray("messages");
        if (in == null || in.length() == 0) { res.json(400, err("messages required", "bad_request")); return; }
        List<String[]> msgs = new ArrayList<>();
        for (int i = 0; i < in.length(); i++) {
            JSONObject m = in.getJSONObject(i);
            String role = m.optString("role", "user");
            if (role.equals("developer")) role = "system";
            msgs.add(new String[]{role, content(m.opt("content"))});
        }
        boolean stream = b.optBoolean("stream", false);
        int max = b.optInt("max_completion_tokens", b.optInt("max_tokens", Prefs.maxTokens()));
        boolean thinking = Prefs.thinking();
        if (b.has("enable_thinking")) thinking = b.optBoolean("enable_thinking");
        JSONObject kw = b.optJSONObject("chat_template_kwargs");
        if (kw != null && kw.has("enable_thinking")) thinking = kw.optBoolean("enable_thinking");
        final boolean think = thinking;

        String id = "chatcmpl-" + UUID.randomUUID().toString().replace("-", "").substring(0, 20);
        long created = System.currentTimeMillis() / 1000;
        String model = modelId();
        StringBuilder text = new StringBuilder(), reasoning = new StringBuilder();
        JSONObject[] done = {null};
        String[] error = {null};
        Coordinator.Job job = new Coordinator.Job();

        if (stream) res.startStream(200, "text/event-stream; charset=utf-8");
        final boolean[] gone = {false};
        var l = new Coordinator.Listener() {
            void chunk(JSONObject delta, String finish) {
                if (!stream || gone[0]) return;
                try {
                    JSONObject ch = new JSONObject().put("id", id).put("object", "chat.completion.chunk").put("created", created).put("model", model)
                            .put("choices", new JSONArray().put(new JSONObject().put("index", 0).put("delta", delta).put("finish_reason", finish == null ? JSONObject.NULL : finish)));
                    res.sse(ch);
                } catch (Exception e) { gone[0] = true; job.cancel(); }
            }
            @Override public void onStatus(String s) { }
            @Override public void onReset() { }
            @Override public void onThink(String s) { reasoning.append(s); try { chunk(new JSONObject().put("reasoning_content", s), null); } catch (Exception ignored) { } }
            @Override public void onText(String s) { text.append(s); try { chunk(new JSONObject().put("content", s), null); } catch (Exception ignored) { } }
            @Override public void onProgress(int t, double tps, String w) { }
            @Override public void onDone(JSONObject st) { done[0] = st; }
            @Override public void onError(String m) { error[0] = m; }
        };
        if (stream) { try { l.chunk(new JSONObject().put("role", "assistant").put("content", ""), null); } catch (Exception ignored) { } }
        coord.run(job, msgs, think, max, l);

        JSONObject usage = new JSONObject();
        if (done[0] != null) {
            int pt = done[0].optInt("prompt_tokens"), ct = done[0].optInt("tokens");
            usage.put("prompt_tokens", pt).put("completion_tokens", ct).put("total_tokens", pt + ct)
                 .put("tokens_per_second", done[0].optDouble("tps")).put("worker", done[0].optString("worker"));
        }
        String finish = done[0] != null && "length".equals(done[0].optString("finish")) ? "length" : "stop";
        if (stream) {
            if (gone[0]) return;
            if (done[0] == null) res.sse(err(error[0] == null ? "failed" : error[0], "cluster_error"));
            else {
                JSONObject ch = new JSONObject().put("id", id).put("object", "chat.completion.chunk").put("created", created).put("model", model)
                        .put("choices", new JSONArray().put(new JSONObject().put("index", 0).put("delta", new JSONObject()).put("finish_reason", finish)))
                        .put("usage", usage);
                res.sse(ch);
            }
            res.write("data: [DONE]\n\n");
        } else {
            if (done[0] == null) { res.json(503, err(error[0] == null ? "failed" : error[0], "cluster_error")); return; }
            JSONObject msg = new JSONObject().put("role", "assistant").put("content", text.toString());
            if (reasoning.length() > 0) msg.put("reasoning_content", reasoning.toString());
            res.json(200, new JSONObject().put("id", id).put("object", "chat.completion").put("created", created).put("model", model)
                    .put("choices", new JSONArray().put(new JSONObject().put("index", 0).put("message", msg).put("finish_reason", finish)))
                    .put("usage", usage));
        }
    }
}
