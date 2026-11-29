package com.jor.llmcluster;

import android.content.Context;
import android.net.nsd.NsdManager;
import android.net.nsd.NsdServiceInfo;
import android.net.wifi.WifiManager;
import android.util.Log;

import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/** NSD (mDNS) advertising of this worker + discovery of other nodes (_llmcluster._tcp). */
public final class Discovery {
    private static final String TAG = "Discovery";

    public static final class Peer { public String service, host, id; public int port; public long seen; }

    private final Context ctx;
    private final NsdManager nsd;
    private WifiManager.MulticastLock mlock;
    private NsdManager.RegistrationListener regL;
    private NsdManager.DiscoveryListener discL;
    private final Map<String, Peer> peers = new ConcurrentHashMap<>();
    private final ArrayDeque<NsdServiceInfo> resolveQ = new ArrayDeque<>();
    private boolean resolving;
    public volatile String registeredName = "";

    public Discovery(Context c) {
        ctx = c.getApplicationContext();
        nsd = (NsdManager) ctx.getSystemService(Context.NSD_SERVICE);
    }

    public void start(boolean advertise) {
        WifiManager wm = (WifiManager) ctx.getSystemService(Context.WIFI_SERVICE);
        mlock = wm.createMulticastLock("llmcluster-nsd");
        mlock.setReferenceCounted(false);
        mlock.acquire();
        if (advertise) register();
        discover();
    }

    public void stop() {
        try { if (regL != null) nsd.unregisterService(regL); } catch (Exception ignored) { }
        try { if (discL != null) nsd.stopServiceDiscovery(discL); } catch (Exception ignored) { }
        regL = null; discL = null;
        if (mlock != null && mlock.isHeld()) mlock.release();
        peers.clear();
    }

    private void register() {
        NsdServiceInfo si = new NsdServiceInfo();
        si.setServiceName(Prefs.deviceName());
        si.setServiceType(Prefs.NSD_TYPE);
        si.setPort(Prefs.WORKER_PORT);
        si.setAttribute("id", Hub.nodeId());
        si.setAttribute("role", Prefs.mode());
        regL = new NsdManager.RegistrationListener() {
            @Override public void onServiceRegistered(NsdServiceInfo s) { registeredName = s.getServiceName(); Log.i(TAG, "registered " + registeredName); }
            @Override public void onRegistrationFailed(NsdServiceInfo s, int e) { Log.w(TAG, "register failed " + e); }
            @Override public void onServiceUnregistered(NsdServiceInfo s) { }
            @Override public void onUnregistrationFailed(NsdServiceInfo s, int e) { }
        };
        try { nsd.registerService(si, NsdManager.PROTOCOL_DNS_SD, regL); } catch (Exception e) { Log.w(TAG, "register: " + e); }
    }

    private void discover() {
        discL = new NsdManager.DiscoveryListener() {
            @Override public void onDiscoveryStarted(String t) { }
            @Override public void onDiscoveryStopped(String t) { }
            @Override public void onStartDiscoveryFailed(String t, int e) { Log.w(TAG, "discovery failed " + e); }
            @Override public void onStopDiscoveryFailed(String t, int e) { }
            @Override public void onServiceFound(NsdServiceInfo s) { enqueue(s); }
            @Override public void onServiceLost(NsdServiceInfo s) { peers.remove(s.getServiceName()); }
        };
        try { nsd.discoverServices(Prefs.NSD_TYPE, NsdManager.PROTOCOL_DNS_SD, discL); } catch (Exception e) { Log.w(TAG, "discover: " + e); }
    }

    // NsdManager (API < 34) allows only one resolve at a time
    private synchronized void enqueue(NsdServiceInfo s) { resolveQ.add(s); next(); }

    @SuppressWarnings("deprecation")
    private synchronized void next() {
        if (resolving || resolveQ.isEmpty()) return;
        resolving = true;
        NsdServiceInfo s = resolveQ.poll();
        try {
            nsd.resolveService(s, new NsdManager.ResolveListener() {
                @Override public void onResolveFailed(NsdServiceInfo si, int e) { done(); }
                @Override public void onServiceResolved(NsdServiceInfo si) {
                    if (si.getHost() != null) {
                        Peer p = new Peer();
                        p.service = si.getServiceName();
                        p.host = si.getHost().getHostAddress();
                        p.port = si.getPort();
                        byte[] id = si.getAttributes().get("id");
                        p.id = id == null ? "" : new String(id, StandardCharsets.UTF_8);
                        p.seen = System.currentTimeMillis();
                        if (!Hub.nodeId().equals(p.id)) peers.put(p.service, p);
                    }
                    done();
                }
            });
        } catch (Exception e) { resolving = false; next(); }
    }

    private synchronized void done() { resolving = false; next(); }

    public List<Peer> peers() { return new ArrayList<>(peers.values()); }
}
