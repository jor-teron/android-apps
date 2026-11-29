package com.jor.llmcluster;
/** host-test stand-in for Hub (no NSD / Wi-Fi) */
public final class Hub {
    public static volatile WorkerNode worker;
    public static String id = "hostnode1";
    public static String nodeId() { return id; }
}
