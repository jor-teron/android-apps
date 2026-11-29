package com.jor.llmcluster;

/** Splits a streamed Qwen3 reply into the <think>...</think> part and the answer part. */
public final class ThinkSplitter {
    public interface Sink { void think(String s); void text(String s); }

    private static final String OPEN = "<think>", CLOSE = "</think>";
    private final Sink sink;
    private final StringBuilder pend = new StringBuilder();
    private boolean inThink, trimLead = true;

    public ThinkSplitter(Sink s) { sink = s; }

    public void feed(String s) {
        pend.append(s);
        while (true) {
            String tag = inThink ? CLOSE : OPEN;
            int idx = pend.indexOf(tag);
            if (idx >= 0) {
                emit(pend.substring(0, idx));
                pend.delete(0, idx + tag.length());
                inThink = !inThink;
                trimLead = true;
                continue;
            }
            // keep a possible partial tag at the end
            int keep = 0;
            for (int k = Math.min(tag.length() - 1, pend.length()); k > 0; k--) {
                if (tag.startsWith(pend.substring(pend.length() - k))) { keep = k; break; }
            }
            emit(pend.substring(0, pend.length() - keep));
            pend.delete(0, pend.length() - keep);
            return;
        }
    }

    public void flush() { emit(pend.toString()); pend.setLength(0); }

    private void emit(String s) {
        if (trimLead) {
            int i = 0;
            while (i < s.length() && Character.isWhitespace(s.charAt(i))) i++;
            s = s.substring(i);
            if (s.isEmpty()) return;
            trimLead = false;
        }
        if (s.isEmpty()) return;
        if (inThink) sink.think(s); else sink.text(s);
    }
}
