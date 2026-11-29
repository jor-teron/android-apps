import com.jor.llmcluster.*;
import android.content.Context;
import org.json.*;
import java.io.*;
import java.net.*;
import java.nio.file.*;
import java.util.*;

/** Host end-to-end test: real WorkerNode + Coordinator + ApiServer + MiniHttp + llama.cpp JNI, Android APIs stubbed. */
public class HostTest {
    static int fails = 0;
    static void check(boolean ok, String what) { System.out.println((ok ? "PASS " : "FAIL ") + what); if (!ok) fails++; }

    static String http(String method, String url, String body, String... hdr) throws Exception {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        c.setRequestMethod(method); c.setReadTimeout(300000);
        for (int i = 0; i + 1 < hdr.length; i += 2) c.setRequestProperty(hdr[i], hdr[i + 1]);
        if (body != null) { c.setDoOutput(true); c.setRequestProperty("Content-Type", "application/json"); try (OutputStream o = c.getOutputStream()) { o.write(body.getBytes("UTF-8")); } }
        int code = c.getResponseCode();
        InputStream in = code < 400 ? c.getInputStream() : c.getErrorStream();
        String s = in == null ? "" : new String(in.readAllBytes(), "UTF-8");
        return code + " " + s;
    }

    public static void main(String[] a) throws Exception {
        Context ctx = new Context();
        Prefs.init(ctx);
        Prefs.setMode("coordinator");
        Path models = Paths.get("/tmp/llmc-files/models");
        Files.createDirectories(models);
        Path m = models.resolve("Qwen3-0.6B-Q4_K_M.gguf");
        if (!Files.exists(m)) Files.createSymbolicLink(m, Paths.get("/workspace/models/Qwen3-0.6B-Q4_K_M.gguf"));
        Prefs.setActiveModel("Qwen3-0.6B-Q4_K_M.gguf");
        Context.battery.ints.put("level", 80); Context.battery.ints.put("scale", 100); Context.battery.ints.put("plugged", 0); Context.battery.ints.put("temperature", 312);

        WorkerNode w = new WorkerNode(ctx);
        Hub.worker = w;
        w.start();
        for (int i = 0; i < 100 && !"ready".equals(w.loadState); i++) Thread.sleep(200);
        check("ready".equals(w.loadState), "model loads via JNI: " + w.loadState + " " + w.loadError + " " + w.engineInfo());

        String st = http("GET", "http://127.0.0.1:8765/status", null, "X-PIN", "0000");
        System.out.println("  /status -> " + st);
        check(st.startsWith("200") && st.contains("\"state\":\"free\"") && st.contains("\"temp_c\":31.2") && st.contains("\"battery\":80"), "/status with PIN");
        check(http("GET", "http://127.0.0.1:8765/status", null).startsWith("401"), "/status without PIN -> 401");
        check(http("GET", "http://127.0.0.1:8765/status", null, "X-PIN", "1234").startsWith("401"), "/status wrong PIN -> 401");

        // raw worker stream
        String raw = http("POST", "http://127.0.0.1:8765/generate", "{\"messages\":[{\"role\":\"user\",\"content\":\"Say hi in 3 words.\"}],\"thinking\":false,\"max_tokens\":40}", "X-PIN", "0000");
        System.out.println("  /generate raw (no think) -> " + raw.replace("\n\n", " | ").substring(0, Math.min(600, raw.length())));
        check(raw.contains("\"t\":\"text\"") && !raw.contains("\"t\":\"think\"") && raw.contains("\"t\":\"done\""), "worker SSE, thinking off -> text only + done");

        Coordinator c = new Coordinator(new Discovery());
        Prefs.setManualIps("127.0.0.1:9999");   // an offline manual worker must not break anything
        c.start();
        Thread.sleep(4000);
        System.out.println("  workers: " + c.workers().size() + " totals=" + Arrays.toString(c.totals()));
        check(c.workers().size() == 2 && c.totals()[2] == 1, "coordinator sees local worker online + offline manual IP");

        // coordinator chat with thinking + history
        StringBuilder think = new StringBuilder(), text = new StringBuilder();
        JSONObject[] done = {null}; String[] err = {null}; int[] prog = {0};
        Coordinator.Listener L = new Coordinator.Listener() {
            public void onStatus(String s) { System.out.println("  status: " + s); }
            public void onReset() { }
            public void onThink(String s) { think.append(s); }
            public void onText(String s) { text.append(s); }
            public void onProgress(int n, double tps, String wk) { prog[0]++; }
            public void onDone(JSONObject s) { done[0] = s; }
            public void onError(String e) { err[0] = e; }
        };
        JSONArray conv = new JSONArray()
            .put(new JSONObject().put("role", "user").put("content", "My name is Jor."))
            .put(new JSONObject().put("role", "assistant").put("content", "Nice to meet you, Jor!").put("thinking", "long thoughts"))
            .put(new JSONObject().put("role", "user").put("content", "What is my name? One word."));
        List<String[]> hist = ChatStore.trimmedHistory(conv, 4096, 1024);
        check(hist.size() == 3 && hist.get(1)[1].equals("Nice to meet you, Jor!"), "trimmedHistory keeps recent turns, drops thinking");
        c.run(new Coordinator.Job(), hist, true, 600, L);
        System.out.println("  think(" + think.length() + "): " + think.toString().replace("\n", " ").substring(0, Math.min(200, think.length())));
        System.out.println("  answer: " + text);
        System.out.println("  done: " + done[0] + " err=" + err[0]);
        check(done[0] != null && think.length() > 0 && text.toString().contains("Jor") && !text.toString().contains("<think>"), "coordinator chat: thinking split + history remembered");
        check(done[0] != null && done[0].optInt("tokens") > 0 && done[0].optDouble("tps") > 0 && "HostTest".equals(done[0].optString("worker")), "final stats tokens/tps/worker");

        // long history trimming
        JSONArray big = new JSONArray();
        for (int i = 0; i < 200; i++) big.put(new JSONObject().put("role", i % 2 == 0 ? "user" : "assistant").put("content", "message number " + i + " " + "lorem ipsum ".repeat(20)));
        List<String[]> th = ChatStore.trimmedHistory(big, 4096, 1024);
        int chars = 0; for (String[] x : th) chars += x[1].length();
        check(th.size() < 200 && th.size() > 5 && "user".equals(th.get(0)[0]) && chars / 3 < 3000, "long history trimmed to fit ctx (" + th.size() + " msgs, ~" + chars / 3 + " tok)");

        // OpenAI API
        ApiServer api = new ApiServer(c);
        api.start();
        check(http("POST", "http://127.0.0.1:8080/v1/chat/completions", "{}").startsWith("401"), "API without Bearer -> 401");
        String modelsR = http("GET", "http://127.0.0.1:8080/v1/models", null, "Authorization", "Bearer 0000");
        check(modelsR.startsWith("200") && modelsR.contains("qwen3-0.6b-q4_k_m"), "/v1/models: " + modelsR);
        String ns = http("POST", "http://127.0.0.1:8080/v1/chat/completions",
            "{\"model\":\"x\",\"messages\":[{\"role\":\"user\",\"content\":[{\"type\":\"text\",\"text\":\"What is 2+2? Answer with the number only.\"}]}],\"max_tokens\":300,\"chat_template_kwargs\":{\"enable_thinking\":false}}",
            "Authorization", "Bearer 0000");
        System.out.println("  non-stream: " + ns);
        JSONObject nso = new JSONObject(ns.substring(4));
        check(ns.startsWith("200") && nso.getJSONArray("choices").getJSONObject(0).getJSONObject("message").getString("content").contains("4")
              && nso.getJSONObject("usage").getInt("completion_tokens") > 0, "OpenAI non-stream (thinking off)");
        String sresp = http("POST", "http://127.0.0.1:8080/v1/chat/completions",
            "{\"stream\":true,\"messages\":[{\"role\":\"user\",\"content\":\"Name one color.\"}],\"max_tokens\":400}", "Authorization", "Bearer 0000");
        String[] lines = sresp.split("\n");
        int chunks = 0, rc = 0;
        for (String ln : lines) { if (ln.startsWith("data: {")) chunks++; if (ln.contains("reasoning_content")) rc++; }
        System.out.println("  stream chunks=" + chunks + " reasoning chunks=" + rc + " tail=" + sresp.substring(Math.max(0, sresp.length() - 300)).replace("\n", " "));
        check(sresp.startsWith("200") && chunks > 3 && rc > 0 && sresp.trim().endsWith("data: [DONE]") && sresp.contains("\"finish_reason\":\"stop\""), "OpenAI stream with reasoning_content + [DONE]");

        // queue: two concurrent requests to one worker
        long t0 = System.currentTimeMillis();
        String[] res = new String[2];
        Thread[] ts = new Thread[2];
        for (int i = 0; i < 2; i++) { final int k = i; ts[i] = new Thread(() -> { try { res[k] = http("POST", "http://127.0.0.1:8080/v1/chat/completions",
            "{\"messages\":[{\"role\":\"user\",\"content\":\"Count from 1 to 5.\"}],\"max_tokens\":100,\"enable_thinking\":false}", "Authorization", "Bearer 0000"); } catch (Exception e) { res[k] = "EXC " + e; } }); ts[i].start(); }
        Thread.sleep(300);
        int q = c.queued();
        for (Thread t : ts) t.join();
        System.out.println("  queued while busy=" + q + " both in " + (System.currentTimeMillis() - t0) + "ms");
        check(res[0].startsWith("200") && res[1].startsWith("200") && q == 1, "second request queues, both complete");

        // cancel
        Coordinator.Job job = new Coordinator.Job();
        StringBuilder ct = new StringBuilder(); String[] cerr = {null};
        new Thread(() -> { try { Thread.sleep(1500); } catch (Exception e) { } job.cancel(); }).start();
        c.run(job, Arrays.asList(new String[][]{{"user", "Write a 500 word story."}}), false, 1000, new Coordinator.Listener() {
            public void onStatus(String s) { } public void onReset() { } public void onThink(String s) { }
            public void onText(String s) { ct.append(s); } public void onProgress(int n, double t, String wk) { }
            public void onDone(JSONObject s) { } public void onError(String e) { cerr[0] = e; } });
        Thread.sleep(800);
        check("cancelled".equals(cerr[0]) && ct.length() > 0 && "free".equals(w.state()), "cancel stops generation, worker free again (" + ct.length() + " chars)");

        // battery pause / resume
        w.battery = 15; w.charging = false;
        check("paused".equals(w.state()), "battery 15% unplugged -> paused");
        String pr = http("POST", "http://127.0.0.1:8765/generate", "{\"messages\":[{\"role\":\"user\",\"content\":\"hi\"}]}", "X-PIN", "0000");
        check(pr.startsWith("503") && pr.contains("paused"), "paused worker refuses jobs: " + pr);
        Thread.sleep(3500);
        String[] perr = {null};
        c.run(new Coordinator.Job(), Arrays.asList(new String[][]{{"user", "hi"}}), false, 20, new Coordinator.Listener() {
            public void onStatus(String s) { } public void onReset() { } public void onThink(String s) { } public void onText(String s) { }
            public void onProgress(int n, double t, String wk) { } public void onDone(JSONObject s) { } public void onError(String e) { perr[0] = e; } });
        check(perr[0] != null && perr[0].contains("No worker"), "coordinator reports no free worker when all paused: " + perr[0]);
        w.charging = true;
        check("free".equals(w.state()), "charging -> auto resume");
        w.charging = false; w.battery = 20;
        check("free".equals(w.state()), ">=20% -> free");

        // /model LAN copy with Range
        HttpURLConnection mc = (HttpURLConnection) new URL("http://127.0.0.1:8765/model?file=Qwen3-0.6B-Q4_K_M.gguf").openConnection();
        mc.setRequestProperty("X-PIN", "0000"); mc.setRequestProperty("Range", "bytes=396705400-");
        byte[] tail = mc.getInputStream().readAllBytes();
        check(mc.getResponseCode() == 206 && tail.length == 72 && mc.getHeaderField("Content-Range").equals("bytes 396705400-396705471/396705472"), "/model Range resume (206, " + tail.length + " bytes)");
        check(http("GET", "http://127.0.0.1:8765/model?file=../x.gguf", null, "X-PIN", "0000").startsWith("400"), "/model rejects path traversal");

        System.out.println("status after: " + w.status());
        System.out.println(fails == 0 ? "ALL PASS" : fails + " FAILED");
        api.stop(); c.stop(); w.stop();
        System.exit(fails == 0 ? 0 : 1);
    }
}
