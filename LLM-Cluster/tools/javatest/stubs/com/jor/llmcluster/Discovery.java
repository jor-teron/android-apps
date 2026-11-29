package com.jor.llmcluster;
import java.util.ArrayList;
import java.util.List;
public final class Discovery {
    public static final class Peer { public String service, host, id; public int port; public long seen; }
    public List<Peer> peers() { return new ArrayList<>(); }
}
