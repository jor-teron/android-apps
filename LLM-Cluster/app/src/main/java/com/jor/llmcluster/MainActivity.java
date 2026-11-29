package com.jor.llmcluster;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.text.InputType;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONObject;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/** Single activity, framework Views only. Tabs: Chat / Workers / Models / Settings (worker: Status / Models / Settings). */
public final class MainActivity extends Activity {
    static final int BG = 0xFF000000, GREEN = 0xFF00E676, TEXT = 0xFFE6E6E6, DIM = 0xFF8A8A8A, LINE = 0xFF1A1A1A, RED = 0xFFFF6E6E;

    private final Handler h = new Handler(Looper.getMainLooper());
    private LinearLayout root, tabBar;
    private FrameLayout content;
    private String tab = "";
    private final Runnable refresher = new Runnable() {
        @Override public void run() { refresh(); h.postDelayed(this, 1000); }
    };

    // chat state
    private JSONObject conv;
    private LinearLayout msgList;
    private ScrollView msgScroll;
    private EditText input;
    private TextView sendBtn, summary, chatTitle;
    private volatile Coordinator.Job job;

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        Hub.init(this);
        getWindow().getDecorView().setBackgroundColor(BG);
        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission("android.permission.POST_NOTIFICATIONS") != PackageManager.PERMISSION_GRANTED)
            requestPermissions(new String[]{"android.permission.POST_NOTIFICATIONS"}, 1);
        if (Prefs.mode().isEmpty()) showModeChooser();
        else { NodeService.start(this); buildMain(); handleIntent(getIntent()); }
    }

    @Override protected void onNewIntent(Intent i) { super.onNewIntent(i); handleIntent(i); }
    private void handleIntent(Intent i) { if (i != null && "models".equals(i.getStringExtra("tab")) && root != null) showTab("models"); }

    @Override protected void onResume() { super.onResume(); h.removeCallbacks(refresher); h.post(refresher); }
    @Override protected void onPause() { super.onPause(); h.removeCallbacks(refresher); }

    // ---------------------------------------------------------------- helpers
    int dp(int v) { return Math.round(v * getResources().getDisplayMetrics().density); }

    TextView tv(String s, int sp, int color) {
        TextView t = new TextView(this);
        t.setText(s); t.setTextSize(sp); t.setTextColor(color);
        t.setTextIsSelectable(false);
        return t;
    }

    TextView btn(String s, View.OnClickListener l) {
        TextView t = tv(s, 15, GREEN);
        t.setPadding(dp(14), dp(8), dp(14), dp(8));
        t.setGravity(Gravity.CENTER);
        GradientDrawable g = new GradientDrawable();
        g.setColor(BG); g.setStroke(dp(1), 0xFF1F6B45); g.setCornerRadius(dp(6));
        t.setBackground(g);
        t.setOnClickListener(l);
        return t;
    }

    LinearLayout row() { LinearLayout l = new LinearLayout(this); l.setOrientation(LinearLayout.HORIZONTAL); l.setGravity(Gravity.CENTER_VERTICAL); return l; }
    LinearLayout col() { LinearLayout l = new LinearLayout(this); l.setOrientation(LinearLayout.VERTICAL); return l; }
    LinearLayout.LayoutParams lp(int w, int hgt, float weight) { return new LinearLayout.LayoutParams(w, hgt, weight); }
    LinearLayout.LayoutParams wrap() { return lp(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, 0); }
    void gap(LinearLayout l, int d) { View v = new View(this); l.addView(v, lp(dp(d), dp(d), 0)); }
    View divider() { View v = new View(this); v.setBackgroundColor(LINE); v.setLayoutParams(lp(ViewGroup.LayoutParams.MATCH_PARENT, dp(1), 0)); return v; }

    EditText edit(String value, String hint, int type) {
        EditText e = new EditText(this);
        e.setText(value); e.setHint(hint); e.setInputType(type);
        e.setTextColor(TEXT); e.setHintTextColor(0xFF555555); e.setTextSize(16);
        GradientDrawable g = new GradientDrawable(); g.setColor(0xFF0A0A0A); g.setStroke(dp(1), 0xFF2A2A2A); g.setCornerRadius(dp(6));
        e.setBackground(g);
        e.setPadding(dp(10), dp(8), dp(10), dp(8));
        return e;
    }

    // ---------------------------------------------------------------- mode chooser
    private void showModeChooser() {
        LinearLayout l = col();
        l.setGravity(Gravity.CENTER);
        l.setPadding(dp(24), dp(24), dp(24), dp(24));
        l.addView(tv("LLM Cluster", 28, GREEN));
        gap(l, 8);
        l.addView(tv("Choose this phone's role. You can change it later in Settings.", 15, DIM));
        gap(l, 24);
        TextView w = btn("Worker", v -> chooseMode("worker"));
        w.setTextSize(20);
        l.addView(w, lp(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, 0));
        l.addView(tv("Runs the model and answers chats sent by the coordinator.", 13, DIM));
        gap(l, 20);
        TextView c = btn("Coordinator", v -> chooseMode("coordinator"));
        c.setTextSize(20);
        l.addView(c, lp(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, 0));
        l.addView(tv("Chat screen + worker list. Also works as a worker, so one phone is enough for a demo.", 13, DIM));
        ScrollView s = new ScrollView(this);
        s.setFillViewport(true);
        s.addView(l);
        setContentView(s);
    }

    private void chooseMode(String m) {
        Prefs.setMode(m);
        NodeService.start(this);
        buildMain();
        if (!ModelCatalog.present(this, Prefs.activeModel())) showTab("models");
    }

    // ---------------------------------------------------------------- main frame
    private void buildMain() {
        root = col();
        root.setBackgroundColor(BG);
        tabBar = row();
        tabBar.setPadding(dp(4), dp(4), dp(4), dp(4));
        root.addView(tabBar, lp(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, 0));
        root.addView(divider());
        content = new FrameLayout(this);
        root.addView(content, lp(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1));
        setContentView(root);
        buildTabs();
        showTab(Prefs.isCoordinator() ? "chat" : "status");
    }

    private void buildTabs() {
        tabBar.removeAllViews();
        String[] tabs = Prefs.isCoordinator() ? new String[]{"chat", "workers", "models", "settings"} : new String[]{"status", "models", "settings"};
        for (String t : tabs) {
            TextView v = tv(cap(t), 15, t.equals(tab) ? GREEN : DIM);
            v.setGravity(Gravity.CENTER);
            v.setPadding(0, dp(10), 0, dp(10));
            if (t.equals(tab)) v.setTypeface(Typeface.DEFAULT_BOLD);
            v.setOnClickListener(x -> showTab(t));
            tabBar.addView(v, lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        }
    }

    static String cap(String s) { return Character.toUpperCase(s.charAt(0)) + s.substring(1); }

    private void showTab(String t) {
        if (!Prefs.isCoordinator() && (t.equals("chat") || t.equals("workers"))) t = "status";
        if (Prefs.isCoordinator() && t.equals("status")) t = "chat";
        tab = t;
        buildTabs();
        content.removeAllViews();
        msgList = null; summary = null; dynamic = null; modelRows.clear();
        switch (t) {
            case "chat": content.addView(buildChat()); break;
            case "workers": content.addView(scroll(dynamic = col())); break;
            case "status": content.addView(scroll(dynamic = col())); break;
            case "models": content.addView(buildModels()); break;
            case "settings": content.addView(buildSettings()); break;
        }
        refresh();
    }

    private LinearLayout dynamic;

    ScrollView scroll(View v) {
        ScrollView s = new ScrollView(this);
        v.setPadding(dp(16), dp(12), dp(16), dp(16));
        s.addView(v);
        return s;
    }

    private void refresh() {
        if (root == null) return;
        switch (tab) {
            case "chat": refreshSummary(); break;
            case "workers": renderWorkers(); break;
            case "status": renderStatus(); break;
            case "models": refreshModels(); break;
        }
    }

    // ---------------------------------------------------------------- chat
    private View buildChat() {
        LinearLayout l = col();
        summary = tv("", 13, 0xFF4CAF7D);
        summary.setPadding(dp(12), dp(6), dp(12), dp(6));
        summary.setOnClickListener(v -> showTab("workers"));
        l.addView(summary);
        LinearLayout hdr = row();
        hdr.setPadding(dp(8), 0, dp(8), dp(4));
        hdr.addView(btn("Chats", v -> showChatList()));
        chatTitle = tv("", 15, TEXT);
        chatTitle.setSingleLine(true); chatTitle.setEllipsize(TextUtils.TruncateAt.END);
        chatTitle.setPadding(dp(12), 0, dp(12), 0);
        hdr.addView(chatTitle, lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        hdr.addView(btn("New", v -> { if (job == null) { conv = ChatStore.create(); renderConv(); } }));
        l.addView(hdr);
        l.addView(divider());
        msgScroll = new ScrollView(this);
        msgList = col();
        msgList.setPadding(dp(12), dp(8), dp(12), dp(8));
        msgScroll.addView(msgList);
        l.addView(msgScroll, lp(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1));
        l.addView(divider());
        LinearLayout in = row();
        in.setPadding(dp(8), dp(6), dp(8), dp(6));
        input = edit("", "Message", InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE | InputType.TYPE_TEXT_FLAG_CAP_SENTENCES);
        input.setMaxLines(5);
        in.addView(input, lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        gap(in, 8);
        sendBtn = btn(job != null ? "Stop" : "Send", v -> onSend());
        in.addView(sendBtn);
        l.addView(in);
        if (conv == null) {
            String last = Prefs.sp().getString("last_chat", "");
            conv = last.isEmpty() ? null : ChatStore.load(this, last);
            if (conv == null) conv = ChatStore.create();
        }
        renderConv();
        return l;
    }

    private void refreshSummary() {
        if (summary == null) return;
        if (Hub.coord == null) { summary.setText("Starting…"); return; }
        double[] t = Hub.coord.totals();
        int q = Hub.coord.queued();
        summary.setText(String.format(Locale.US, "Σ %,d tokens · %.1f tok/s avg · %d online · %d free%s  ›",
                (long) t[0], t[1], (int) t[2], (int) t[3], q > 0 ? " · " + q + " queued" : ""));
    }

    private void renderConv() {
        if (msgList == null) return;
        msgList.removeAllViews();
        Prefs.sp().edit().putString("last_chat", conv.optString("id")).apply();
        chatTitle.setText(conv.optString("title", "New chat"));
        JSONArray m = conv.optJSONArray("messages");
        if (m == null || m.length() == 0) {
            TextView hint = tv("Ask anything. Replies come from a free worker on your Wi-Fi.", 14, DIM);
            hint.setPadding(0, dp(24), 0, 0);
            msgList.addView(hint);
        } else for (int i = 0; i < m.length(); i++) {
            JSONObject o = m.optJSONObject(i);
            if (o == null) continue;
            if ("user".equals(o.optString("role"))) addUser(o.optString("content"));
            else {
                Reply r = new Reply();
                r.think.append(o.optString("thinking", ""));
                r.answer.append(o.optString("content", ""));
                JSONObject st = o.optJSONObject("stats");
                r.statsText = st == null ? "" : statsLine(st.optInt("tokens"), st.optDouble("tps"), st.optString("worker"))
                        + (st.optString("note").isEmpty() ? "" : " · " + st.optString("note"));
                r.render();
            }
        }
        scrollDown();
    }

    static String statsLine(int tokens, double tps, String worker) {
        return String.format(Locale.US, "%d tokens · %.1f tok/s · Worker: %s", tokens, tps, worker);
    }

    private void addUser(String s) {
        TextView l = tv("You", 12, GREEN);
        l.setPadding(0, dp(10), 0, dp(2));
        msgList.addView(l);
        TextView t = tv(s, 16, TEXT);
        t.setTextIsSelectable(true);
        msgList.addView(t);
    }

    private void scrollDown() { if (msgScroll != null) msgScroll.post(() -> msgScroll.fullScroll(View.FOCUS_DOWN)); }

    /** One assistant reply view: collapsible thinking, answer, stats line. */
    private final class Reply {
        final StringBuilder think = new StringBuilder(), answer = new StringBuilder();
        String statsText = "";
        boolean expanded, streaming;
        TextView toggle, thinkView, answerView, statsView;
        boolean dirtyPosted;

        void render() {
            TextView l = tv("Assistant", 12, DIM);
            l.setPadding(0, dp(12), 0, dp(2));
            msgList.addView(l);
            toggle = tv("", 13, DIM);
            toggle.setPadding(0, dp(2), 0, dp(2));
            toggle.setOnClickListener(v -> { expanded = !expanded; update(); });
            thinkView = tv("", 13, 0xFF7A7A7A);
            thinkView.setTextIsSelectable(true);
            thinkView.setPadding(dp(10), 0, 0, dp(4));
            answerView = tv("", 16, TEXT);
            answerView.setTextIsSelectable(true);
            statsView = tv("", 12, 0xFF4CAF7D);
            statsView.setPadding(0, dp(4), 0, 0);
            msgList.addView(toggle); msgList.addView(thinkView); msgList.addView(answerView); msgList.addView(statsView);
            update();
        }

        void update() {
            String th, an, st;
            synchronized (this) { th = think.toString(); an = answer.toString(); st = statsText; }
            boolean hasThink = !th.trim().isEmpty();
            toggle.setVisibility(hasThink ? View.VISIBLE : View.GONE);
            toggle.setText((expanded ? "▾ " : "▸ ") + (streaming && an.isEmpty() ? "Thinking…" : "Thinking…  (" + th.length() + " chars)"));
            thinkView.setVisibility(hasThink && expanded ? View.VISIBLE : View.GONE);
            thinkView.setText(th);
            answerView.setVisibility(an.isEmpty() ? View.GONE : View.VISIBLE);
            answerView.setText(an);
            statsView.setText(st);
            statsView.setVisibility(st.isEmpty() ? View.GONE : View.VISIBLE);
        }

        /** Coalesce UI refreshes to ~10 per second. */
        void post() {
            synchronized (this) { if (dirtyPosted) return; dirtyPosted = true; }
            h.postDelayed(() -> {
                synchronized (Reply.this) { dirtyPosted = false; }
                update();
                if (streaming) scrollDown();
            }, 100);
        }
    }

    private void onSend() {
        if (job != null) { job.cancel(); return; }
        String text = input.getText().toString().trim();
        if (text.isEmpty() || Hub.coord == null) return;
        input.setText("");
        final JSONObject c = conv;
        JSONArray msgs = c.optJSONArray("messages");
        try {
            if (msgs.length() == 0) {
                msgList.removeAllViews();
                c.put("title", text.length() > 40 ? text.substring(0, 40) + "…" : text);
                chatTitle.setText(c.optString("title"));
            }
            synchronized (c) { msgs.put(new JSONObject().put("role", "user").put("content", text)); }
        } catch (Exception ignored) { }
        ChatStore.save(this, c);
        addUser(text);
        final Reply r = new Reply();
        r.streaming = true;
        r.statsText = "Sending…";
        r.render();
        scrollDown();
        final List<String[]> history;
        synchronized (c) { history = ChatStore.trimmedHistory(msgs, WorkerNode.CTX, Prefs.maxTokens()); }
        final boolean thinking = Prefs.thinking();
        final int max = Prefs.maxTokens();
        final Coordinator.Job j = new Coordinator.Job();
        job = j;
        sendBtn.setText("Stop");
        final Coordinator coord = Hub.coord;
        new Thread(() -> {
            final JSONObject[] fin = {null};
            final String[] err = {null};
            final String[] worker = {""};
            coord.run(j, history, thinking, max, new Coordinator.Listener() {
                @Override public void onStatus(String s) { synchronized (r) { if (r.answer.length() == 0 && r.think.length() == 0) r.statsText = s; } r.post(); }
                @Override public void onReset() { synchronized (r) { r.think.setLength(0); r.answer.setLength(0); } r.post(); }
                @Override public void onThink(String s) { synchronized (r) { r.think.append(s); } r.post(); }
                @Override public void onText(String s) { synchronized (r) { r.answer.append(s); } r.post(); }
                @Override public void onProgress(int n, double tps, String w) { worker[0] = w; synchronized (r) { r.statsText = statsLine(n, tps, w); } r.post(); }
                @Override public void onDone(JSONObject st) { fin[0] = st; }
                @Override public void onError(String m) { err[0] = m; }
            });
            String th, an, note = "";
            synchronized (r) { th = r.think.toString(); an = r.answer.toString().trim(); }
            JSONObject stats = new JSONObject();
            try {
                if (fin[0] != null) {
                    if ("length".equals(fin[0].optString("finish"))) note = "max tokens reached";
                    stats.put("tokens", fin[0].optInt("tokens")).put("tps", fin[0].optDouble("tps")).put("worker", fin[0].optString("worker"))
                         .put("finish", fin[0].optString("finish")).put("note", note);
                } else {
                    note = "cancelled".equals(err[0]) ? "stopped" : "error: " + err[0];
                    stats.put("tokens", 0).put("tps", 0).put("worker", worker[0]).put("note", note);
                }
                if (!an.isEmpty() || !th.isEmpty()) {
                    synchronized (c) { msgs.put(new JSONObject().put("role", "assistant").put("content", an).put("thinking", th).put("stats", stats)); }
                    ChatStore.save(MainActivity.this, c);
                }
            } catch (Exception ignored) { }
            final String finalStats = fin[0] != null
                    ? statsLine(fin[0].optInt("tokens"), fin[0].optDouble("tps"), fin[0].optString("worker")) + (note.isEmpty() ? "" : " · " + note)
                    : ("stopped".equals(note) ? "Stopped" : "Error: " + err[0]);
            h.post(() -> {
                synchronized (r) { r.statsText = finalStats; r.streaming = false; if (fin[0] != null) { r.answer.setLength(0); r.answer.append(an); } }
                r.update();
                if (fin[0] == null && !"Stopped".equals(finalStats)) r.statsView.setTextColor(RED);
                job = null;
                if (sendBtn != null) sendBtn.setText("Send");
            });
        }, "chat-job").start();
    }

    private void showChatList() {
        if (msgList == null) return;
        msgList.removeAllViews();
        chatTitle.setText("Saved chats");
        SimpleDateFormat f = new SimpleDateFormat("dd MMM, HH:mm", Locale.US);
        List<JSONObject> all = ChatStore.list(this);
        if (all.isEmpty()) msgList.addView(tv("No saved chats yet.", 14, DIM));
        for (JSONObject o : all) {
            LinearLayout r = row();
            r.setPadding(0, dp(8), 0, dp(8));
            LinearLayout c = col();
            c.addView(tv(o.optString("title"), 16, TEXT));
            c.addView(tv(f.format(new Date(o.optLong("updated"))) + " · " + o.optJSONArray("messages").length() + " messages", 12, DIM));
            c.setOnClickListener(v -> { conv = ChatStore.load(this, o.optString("id")); if (conv == null) conv = ChatStore.create(); renderConv(); });
            r.addView(c, lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
            TextView del = tv("Delete", 14, DIM);
            del.setPadding(dp(12), dp(8), dp(4), dp(8));
            del.setOnClickListener(v -> new AlertDialog.Builder(this).setMessage("Delete \"" + o.optString("title") + "\"?")
                    .setPositiveButton("Delete", (d, w) -> {
                        ChatStore.delete(this, o.optString("id"));
                        if (conv != null && o.optString("id").equals(conv.optString("id"))) conv = ChatStore.create();
                        showChatList();
                    }).setNegativeButton("Cancel", null).show());
            r.addView(del);
            msgList.addView(r);
            msgList.addView(divider());
        }
        TextView back = btn("Back to chat", v -> renderConv());
        LinearLayout.LayoutParams p = wrap(); p.topMargin = dp(12);
        msgList.addView(back, p);
    }

    // ---------------------------------------------------------------- workers
    private void renderWorkers() {
        if (dynamic == null) return;
        dynamic.removeAllViews();
        if (Hub.coord == null) { dynamic.addView(tv("Starting…", 14, DIM)); return; }
        double[] t = Hub.coord.totals();
        dynamic.addView(tv(String.format(Locale.US, "Σ %,d tokens · %.1f tok/s avg", (long) t[0], t[1]), 16, GREEN));
        dynamic.addView(tv(String.format(Locale.US, "%d online · %d free · %d queued", (int) t[2], (int) t[3], Hub.coord.queued()), 13, DIM));
        gap(dynamic, 12);
        List<Coordinator.Worker> ws = Hub.coord.workers();
        if (ws.isEmpty()) {
            dynamic.addView(tv("No workers yet. Put other phones on the same Wi-Fi in Worker mode (they appear automatically), or add their IPs in Settings.", 14, DIM));
            return;
        }
        for (Coordinator.Worker w : ws) {
            JSONObject s = w.status;
            String state = w.state();
            int col = "free".equals(state) ? GREEN : "offline".equals(state) || "paused".equals(state) || "error".equals(state) ? RED : TEXT;
            dynamic.addView(divider());
            TextView name = tv(w.name() + (w.local ? "  (this phone)" : ""), 17, col);
            name.setPadding(0, dp(8), 0, 0);
            dynamic.addView(name);
            StringBuilder l2 = new StringBuilder(WorkerNode.label(state));
            if (s != null) {
                int b = s.optInt("battery", -1);
                if (b >= 0) l2.append(" · ").append(b).append('%').append(s.optBoolean("charging") ? " charging" : "");
                l2.append(String.format(Locale.US, " · %.1f °C", s.optDouble("temp_c")));
                if ("busy".equals(state) && s.optInt("live_tokens") > 0)
                    l2.append(String.format(Locale.US, " · %d tok @ %.1f tok/s", s.optInt("live_tokens"), s.optDouble("live_tps")));
            }
            dynamic.addView(tv(l2.toString(), 14, TEXT));
            String l3 = (s != null ? String.format(Locale.US, "%,d tokens · %.1f tok/s avg · ", s.optLong("tokens_served"), s.optDouble("avg_tps")) : "")
                    + (w.local ? "local" : w.key()) + (s != null && !s.optString("model").isEmpty() ? " · " + s.optString("model") : "");
            TextView t3 = tv(l3, 12, DIM);
            t3.setPadding(0, 0, 0, dp(8));
            dynamic.addView(t3);
        }
    }

    // ---------------------------------------------------------------- worker status
    private void renderStatus() {
        if (dynamic == null) return;
        dynamic.removeAllViews();
        WorkerNode w = Hub.worker;
        dynamic.addView(tv(Prefs.deviceName(), 22, GREEN));
        dynamic.addView(tv("Worker mode", 13, DIM));
        gap(dynamic, 12);
        if (w == null) { dynamic.addView(tv("Starting…", 16, TEXT)); return; }
        String st = w.state();
        dynamic.addView(tv(WorkerNode.label(st), 26, "free".equals(st) ? GREEN : "paused".equals(st) || "error".equals(st) ? RED : TEXT));
        if ("busy".equals(st) && w.liveTokens > 0) dynamic.addView(tv(String.format(Locale.US, "%d tokens · %.1f tok/s", w.liveTokens, w.liveTps), 15, TEXT));
        gap(dynamic, 12);
        String ip = Hub.lanIp();
        line("Address", (ip.isEmpty() ? "no Wi-Fi" : ip) + ":" + Prefs.WORKER_PORT + (w.serverRunning() ? "" : " (server not running)"));
        line("Battery", (w.battery >= 0 ? w.battery + "%" : "?") + (w.charging ? " charging" : "") + (w.paused() ? "  · pauses below 20%" : ""));
        line("Temperature", String.format(Locale.US, "%.1f °C", w.tempC));
        line("Model", w.loadedFile.isEmpty() ? "none (open Models)" : w.loadedFile + " · " + w.loadState);
        if (!w.loadError.isEmpty()) line("Error", w.loadError);
        long tok = Prefs.tokensServed(), ms = Prefs.genMsTotal();
        line("Served", String.format(Locale.US, "%,d tokens · %.1f tok/s avg", tok, ms > 0 ? tok * 1000.0 / ms : 0));
        line("PIN", Prefs.pin().equals("0000") ? "0000 (default)" : "set");
        gap(dynamic, 12);
        dynamic.addView(tv("Keep this phone on the same Wi-Fi as the coordinator. It is found automatically, or the coordinator can add this IP by hand.", 13, DIM));
    }

    private void line(String k, String v) {
        LinearLayout r = row();
        r.setPadding(0, dp(4), 0, dp(4));
        r.addView(tv(k, 14, DIM), lp(dp(110), ViewGroup.LayoutParams.WRAP_CONTENT, 0));
        TextView t = tv(v, 14, TEXT);
        r.addView(t, lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        dynamic.addView(r);
    }

    // ---------------------------------------------------------------- models
    private final List<ModelRow> modelRows = new ArrayList<>();

    private final class ModelRow {
        ModelCatalog.Entry e; TextView status; ProgressBar bar; LinearLayout buttons; String key = "";
    }

    private View buildModels() {
        LinearLayout l = col();
        l.addView(tv("Models", 20, GREEN));
        l.addView(tv("Preset list (v0.1). Files are stored on this phone only, never inside the APK.", 13, DIM));
        gap(l, 12);
        for (ModelCatalog.Entry e : ModelCatalog.list()) {
            ModelRow r = new ModelRow();
            r.e = e;
            l.addView(divider());
            TextView n = tv(e.name, 17, TEXT);
            n.setPadding(0, dp(10), 0, 0);
            l.addView(n);
            l.addView(tv(ModelCatalog.mb(e.size) + " · GGUF · Hugging Face · " + e.note, 12, DIM));
            r.status = tv("", 14, TEXT);
            r.status.setPadding(0, dp(6), 0, dp(4));
            l.addView(r.status);
            r.bar = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
            r.bar.setMax(1000);
            r.bar.setProgressTintList(android.content.res.ColorStateList.valueOf(GREEN));
            l.addView(r.bar, lp(ViewGroup.LayoutParams.MATCH_PARENT, dp(8), 0));
            r.buttons = row();
            r.buttons.setPadding(0, dp(8), 0, dp(12));
            l.addView(r.buttons);
            modelRows.add(r);
        }
        return scroll(l);
    }

    private void refreshModels() {
        for (ModelRow r : modelRows) {
            ModelCatalog.Entry e = r.e;
            DownloadService.Progress p = DownloadService.get(e.file);
            boolean present = ModelCatalog.present(this, e.file);
            boolean active = present && e.file.equals(Prefs.activeModel());
            long partLen = ModelCatalog.part(this, e.file).length();
            String key; String text; long done = 0, total = e.size;
            if ("running".equals(p.state)) {
                key = "running"; done = p.done; total = p.total > 0 ? p.total : e.size;
                text = String.format(Locale.US, "Downloading %d%% · %s / %s%s", total > 0 ? done * 100 / total : 0, ModelCatalog.mb(done), ModelCatalog.mb(total),
                        p.source.isEmpty() ? "" : " · from " + p.source);
            } else if (present) {
                key = active ? "active" : "present"; done = total;
                String ls = Hub.worker != null && active ? " · " + Hub.worker.loadState : "";
                text = active ? "In use" + ls : "Downloaded";
            } else if (partLen > 0) {
                key = "partial"; done = partLen;
                text = ("error".equals(p.state) ? "Failed: " + p.error + " · " : "Paused · ") + ModelCatalog.mb(partLen) + " / " + ModelCatalog.mb(e.size);
            } else {
                key = "error".equals(p.state) ? "error" : "none";
                text = "error".equals(p.state) ? "Failed: " + p.error : "Not downloaded";
            }
            r.status.setText(text);
            r.status.setTextColor(active ? GREEN : key.equals("error") ? RED : TEXT);
            r.bar.setProgress(total > 0 ? (int) (done * 1000 / total) : 0);
            r.bar.setVisibility(key.equals("none") ? View.INVISIBLE : View.VISIBLE);
            if (!key.equals(r.key)) {
                r.key = key;
                r.buttons.removeAllViews();
                switch (key) {
                    case "running": addB(r, "Cancel", v -> DownloadService.cancel()); break;
                    case "active": addB(r, "Delete", v -> deleteModel(e)); break;
                    case "present":
                        addB(r, "Use", v -> { Prefs.setActiveModel(e.file); if (Hub.worker != null) Hub.worker.reloadModel(); r.key = ""; });
                        addB(r, "Delete", v -> deleteModel(e)); break;
                    case "partial":
                        addB(r, "Resume", v -> download(e));
                        addB(r, "Delete", v -> deleteModel(e)); break;
                    default:
                        addB(r, key.equals("error") ? "Retry" : "Download", v -> download(e));
                        addB(r, "From LAN", v -> fromLan(e));
                }
            }
        }
    }

    private void addB(ModelRow r, String s, View.OnClickListener l) {
        LinearLayout.LayoutParams p = wrap(); p.rightMargin = dp(10);
        r.buttons.addView(btn(s, l), p);
    }

    private void download(ModelCatalog.Entry e) {
        if (DownloadService.busy()) return;
        DownloadService.get(e.file).state = "running";
        DownloadService.start(this, e.file, e.url, e.size, null, "Hugging Face");
        refreshModels();
    }

    private void deleteModel(ModelCatalog.Entry e) {
        new AlertDialog.Builder(this).setMessage("Delete " + e.name + " from this phone?")
                .setPositiveButton("Delete", (d, w) -> {
                    if (e.file.equals(Prefs.activeModel())) { Prefs.setActiveModel(""); if (Hub.worker != null) Hub.worker.reloadModel(); }
                    ModelCatalog.file(this, e.file).delete();
                    ModelCatalog.part(this, e.file).delete();
                    DownloadService.get(e.file).state = "idle";
                    refreshModels();
                }).setNegativeButton("Cancel", null).show();
    }

    /** Copy the GGUF from another phone on the Wi-Fi that already has it (GET /model). */
    private void fromLan(ModelCatalog.Entry e) {
        if (DownloadService.busy()) return;
        new Thread(() -> {
            List<String> addrs = new ArrayList<>();
            if (Hub.discovery != null) for (Discovery.Peer p : Hub.discovery.peers()) addrs.add(p.host + ":" + p.port);
            for (String s : Prefs.manualIps().split("[,\\s]+")) if (!s.trim().isEmpty()) addrs.add(s.contains(":") ? s.trim() : s.trim() + ":" + Prefs.WORKER_PORT);
            List<String> names = new ArrayList<>(), urls = new ArrayList<>();
            for (String a : addrs) {
                try {
                    JSONObject s = Coordinator.getJson("http://" + a + "/status", 2000);
                    if (s == null || Hub.nodeId().equals(s.optString("id"))) continue;
                    JSONArray m = s.optJSONArray("models");
                    boolean has = false;
                    if (m != null) for (int i = 0; i < m.length(); i++) if (e.file.equals(m.optString(i))) has = true;
                    if (has && !urls.contains("http://" + a)) { names.add(s.optString("name") + "  (" + a + ")"); urls.add("http://" + a); }
                } catch (Exception ignored) { }
            }
            h.post(() -> {
                if (names.isEmpty()) {
                    new AlertDialog.Builder(this).setMessage("No phone on this Wi-Fi has " + e.name + " yet (same PIN needed). Download it from Hugging Face instead.")
                            .setPositiveButton("OK", null).show();
                    return;
                }
                new AlertDialog.Builder(this).setTitle("Copy from")
                        .setItems(names.toArray(new String[0]), (d, i) -> {
                            DownloadService.get(e.file).state = "running";
                            DownloadService.start(this, e.file, urls.get(i) + "/model?file=" + e.file, e.size, Prefs.pin(), names.get(i).split("  \\(")[0]);
                        }).setNegativeButton("Cancel", null).show();
            });
        }).start();
    }

    // ---------------------------------------------------------------- settings
    private View buildSettings() {
        LinearLayout l = col();
        l.addView(tv("Settings", 20, GREEN));
        gap(l, 12);

        l.addView(tv("Mode", 13, DIM));
        LinearLayout modes = row();
        for (String m : new String[]{"worker", "coordinator"}) {
            TextView b = btn(cap(m), v -> {
                if (m.equals(Prefs.mode())) return;
                Prefs.setMode(m);
                NodeService.restart(this);
                toast("Mode: " + cap(m));
                showTab("settings");
            });
            if (m.equals(Prefs.mode())) { b.setTextColor(BG); GradientDrawable g = new GradientDrawable(); g.setColor(GREEN); g.setCornerRadius(dp(6)); b.setBackground(g); }
            LinearLayout.LayoutParams p = lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1); p.rightMargin = dp(8);
            modes.addView(b, p);
        }
        l.addView(modes);
        gap(l, 16);

        l.addView(tv("Device name", 13, DIM));
        EditText name = edit(Prefs.deviceName(), Build.MODEL, InputType.TYPE_CLASS_TEXT);
        l.addView(name);
        gap(l, 12);
        l.addView(tv("Cluster PIN (same on every phone)", 13, DIM));
        EditText pin = edit(Prefs.pin(), "0000", InputType.TYPE_CLASS_NUMBER);
        l.addView(pin);
        gap(l, 12);
        l.addView(tv("Max reply tokens", 13, DIM));
        EditText max = edit(String.valueOf(Prefs.maxTokens()), "1024", InputType.TYPE_CLASS_NUMBER);
        l.addView(max);
        gap(l, 12);
        EditText ips = null;
        if (Prefs.isCoordinator()) {
            l.addView(tv("Manual worker IPs (one per line, optional :port)", 13, DIM));
            ips = edit(Prefs.manualIps(), "192.168.1.23", InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE);
            ips.setMinLines(2);
            l.addView(ips);
            gap(l, 12);
        }
        final EditText ipsF = ips;
        TextView save = btn("Save", v -> {
            String p = pin.getText().toString().trim();
            if (p.length() < 4) { toast("PIN needs at least 4 digits"); return; }
            int mt;
            try { mt = Integer.parseInt(max.getText().toString().trim()); } catch (Exception ex) { toast("Max tokens must be a number"); return; }
            if (mt < 32 || mt > 3072) { toast("Max tokens: 32 to 3072"); return; }
            String n = name.getText().toString().trim();
            boolean restart = !n.equals(Prefs.deviceName()) && !(n.isEmpty() && Prefs.deviceName().equals(Build.MODEL));
            Prefs.setDeviceName(n);
            Prefs.setPin(p);
            Prefs.setMaxTokens(mt);
            if (ipsF != null) Prefs.setManualIps(ipsF.getText().toString().trim());
            if (restart) NodeService.restart(this);
            toast("Saved");
        });
        l.addView(save, wrap());
        gap(l, 16);

        l.addView(sw("Thinking mode (Qwen3 reasons before answering)", Prefs.thinking(), on -> { Prefs.setThinking(on); toast(on ? "Thinking on" : "Thinking off"); }));
        if (Prefs.isCoordinator())
            l.addView(sw("This phone also works as a worker", Prefs.alsoWorker(), on -> { Prefs.setAlsoWorker(on); NodeService.restart(this); toast(on ? "Also worker: on" : "Also worker: off"); }));
        gap(l, 16);

        LinearLayout links = row();
        LinearLayout.LayoutParams p = wrap(); p.rightMargin = dp(10);
        links.addView(btn("Model list", v -> showTab("models")), p);
        links.addView(btn("Battery optimisation", v -> {
            try { startActivity(new Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)); }
            catch (Exception ex) { toast("Not available on this phone"); }
        }), p);
        l.addView(links);
        gap(l, 20);

        String ip = Hub.lanIp();
        StringBuilder info = new StringBuilder();
        info.append("This phone: ").append(ip.isEmpty() ? "no Wi-Fi" : ip).append('\n');
        if (Prefs.runsWorker()) info.append("Worker API: http://").append(ip).append(':').append(Prefs.WORKER_PORT).append("  (X-PIN header)\n");
        if (Prefs.isCoordinator()) {
            info.append("OpenAI API: http://").append(ip).append(':').append(Prefs.API_PORT).append("/v1  (Authorization: Bearer <PIN>)\n");
            if (!Hub.apiError.isEmpty()) info.append("API error: ").append(Hub.apiError).append('\n');
        }
        info.append("LLM Cluster v0.1 · llama.cpp b12214 · arm64");
        if (Hub.worker != null && !Hub.worker.engineInfo().isEmpty()) info.append('\n').append(Hub.worker.engineInfo());
        TextView it = tv(info.toString(), 12, DIM);
        it.setTextIsSelectable(true);
        l.addView(it);
        return scroll(l);
    }

    interface OnToggle { void on(boolean b); }

    private View sw(String label, boolean value, OnToggle t) {
        Switch s = new Switch(this);
        s.setText(label); s.setTextColor(TEXT); s.setTextSize(15);
        s.setChecked(value);
        s.setPadding(0, dp(8), 0, dp(8));
        s.setThumbTintList(new android.content.res.ColorStateList(new int[][]{{android.R.attr.state_checked}, {}}, new int[]{GREEN, 0xFF777777}));
        s.setTrackTintList(new android.content.res.ColorStateList(new int[][]{{android.R.attr.state_checked}, {}}, new int[]{0xFF1F6B45, 0xFF333333}));
        s.setOnCheckedChangeListener((b, on) -> t.on(on));
        return s;
    }

    private void toast(String s) { Toast.makeText(this, s, Toast.LENGTH_SHORT).show(); }
}
