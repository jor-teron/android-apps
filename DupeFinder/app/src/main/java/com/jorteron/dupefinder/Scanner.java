package com.jorteron.dupefinder;

import java.io.*;
import java.security.MessageDigest;
import java.util.*;
import java.util.regex.Pattern;

/** Finds exact-content duplicates: size -> quick hash (first+last 64KB) -> full SHA-256. */
public class Scanner {
    public interface Progress { void update(String msg, int done, int total); boolean cancelled(); }

    public static class Entry {
        public final File file; public final long size, mtime;
        public boolean keep, checked;
        Entry(File f) { file = f; size = f.length(); mtime = f.lastModified(); }
    }

    static final Pattern SUFFIX = Pattern.compile(".*\\s?\\(\\d+\\)(\\.[^.]*)?$");
    static final int CHUNK = 64 * 1024;
    public static final int K_IMAGE = 1, K_VIDEO = 2, K_AUDIO = 4, K_DOC = 8, K_APK = 16, K_OTHER = 32, K_ALL = 63;
    static final Set<String> DOCS = new HashSet<>(Arrays.asList("pdf","doc","docx","xls","xlsx","ppt","pptx","txt","rtf","odt","ods","odp","csv","epub","md","html","htm","xml","json","pages","numbers","key","mobi","djvu"));
    static final Set<String> APKS = new HashSet<>(Arrays.asList("apk","apks","xapk","apkm"));
    public static int kindOf(String name) {
        int i = name.lastIndexOf('.');
        String ext = i < 0 ? "" : name.substring(i + 1).toLowerCase(Locale.ROOT);
        if (APKS.contains(ext)) return K_APK;
        if (DOCS.contains(ext)) return K_DOC;
        String m = ext.isEmpty() ? null : android.webkit.MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext);
        if (m != null) { if (m.startsWith("image/")) return K_IMAGE; if (m.startsWith("video/")) return K_VIDEO; if (m.startsWith("audio/")) return K_AUDIO; }
        return K_OTHER;
    }
    final List<File> roots; final List<String> excludes; final int kinds; final File root, cacheFile;
    final HashMap<String, String> cache = new HashMap<>();
    final HashMap<String, String> newCache = new HashMap<>();

    public Scanner(File storageRoot, List<File> roots, List<String> excludes, int kinds, File cacheFile) {
        this.root = storageRoot; this.roots = roots; this.excludes = excludes; this.kinds = kinds; this.cacheFile = cacheFile;
    }

    public List<List<Entry>> run(Progress p) throws Exception {
        loadCache();
        // 1. walk
        HashMap<Long, List<Entry>> bySize = new HashMap<>();
        ArrayDeque<File> stack = new ArrayDeque<>();
        HashSet<String> seen = new HashSet<>();
        for (File r : roots) stack.push(r);
        int count = 0;
        String rootPath = root.getAbsolutePath();
        while (!stack.isEmpty()) {
            if (p.cancelled()) return null;
            File dir = stack.pop();
            String dp; try { dp = dir.getCanonicalPath(); } catch (IOException ex) { dp = dir.getAbsolutePath(); }
            if (!seen.add(dp) || excluded(dir.getAbsolutePath())) continue;
            File[] list = dir.listFiles();
            if (list == null) continue;
            for (File f : list) {
                String n = f.getName();
                if (n.startsWith(".")) continue;
                if (f.isDirectory()) {
                    String ap = f.getAbsolutePath();
                    if (ap.equals(rootPath + "/Android/data") || ap.equals(rootPath + "/Android/obb")) continue;
                    if (!excluded(ap)) stack.push(f);
                } else if (f.isFile() && (kinds == K_ALL || (kindOf(n) & kinds) != 0)) {
                    Entry e = new Entry(f);
                    if (e.size == 0) continue;
                    bySize.computeIfAbsent(e.size, k -> new ArrayList<>()).add(e);
                    if (++count % 200 == 0) p.update("Finding files… " + count, 0, 0);
                }
            }
        }
        // 2. candidates
        List<List<Entry>> cands = new ArrayList<>();
        int total = 0;
        for (List<Entry> l : bySize.values()) if (l.size() > 1) { cands.add(l); total += l.size(); }
        int done = 0;
        List<List<Entry>> result = new ArrayList<>();
        for (List<Entry> group : cands) {
            if (p.cancelled()) return null;
            HashMap<String, List<Entry>> byQuick = new HashMap<>();
            for (Entry e : group) {
                p.update("Comparing " + count + " files…", ++done, total);
                String full = cache.get(key(e));
                String q = full != null ? "F" + full : quick(e);
                if (q != null) byQuick.computeIfAbsent(q, k -> new ArrayList<>()).add(e);
            }
            // full hashes for entries whose quick hash collides with another (or cached ones)
            HashMap<String, List<Entry>> byFull = new HashMap<>();
            HashMap<String, List<Entry>> quickOnly = new HashMap<>();
            for (Map.Entry<String, List<Entry>> qe : byQuick.entrySet()) {
                if (qe.getKey().startsWith("F")) {
                    for (Entry e : qe.getValue()) { String h = qe.getKey().substring(1); newCache.put(key(e), h); byFull.computeIfAbsent(h, k -> new ArrayList<>()).add(e); }
                } else quickOnly.put(qe.getKey(), qe.getValue());
            }
            boolean hasCached = !byFull.isEmpty();
            for (List<Entry> ql : quickOnly.values()) {
                if (ql.size() < 2 && !hasCached) continue;
                for (Entry e : ql) {
                    if (p.cancelled()) return null;
                    String h = full(e);
                    if (h == null) continue;
                    newCache.put(key(e), h);
                    byFull.computeIfAbsent(h, k -> new ArrayList<>()).add(e);
                }
            }
            for (List<Entry> fl : byFull.values()) if (fl.size() > 1) { pickKeeper(fl); result.add(fl); }
        }
        saveCache();
        Collections.sort(result, (a, b) -> Long.compare(b.get(0).size * (b.size() - 1), a.get(0).size * (a.size() - 1)));
        return result;
    }

    /** Keep the oldest file; within ~2s prefer no "(n)" suffix, then preferred folders. */
    static void pickKeeper(List<Entry> g) {
        long min = Long.MAX_VALUE;
        for (Entry e : g) min = Math.min(min, e.mtime);
        Entry best = null;
        for (Entry e : g) {
            if (e.mtime - min > 2000) continue;
            if (best == null || better(e, best)) best = e;
        }
        g.remove(best); g.add(0, best);
        for (Entry e : g) { e.keep = e == best; e.checked = !e.keep; }
    }
    static boolean better(Entry a, Entry b) {
        boolean sa = SUFFIX.matcher(a.file.getName()).matches(), sb = SUFFIX.matcher(b.file.getName()).matches();
        if (sa != sb) return !sa;
        int ra = rank(a.file.getAbsolutePath()), rb = rank(b.file.getAbsolutePath());
        if (ra != rb) return ra < rb;
        if (a.mtime != b.mtime) return a.mtime < b.mtime;
        return a.file.getAbsolutePath().length() < b.file.getAbsolutePath().length();
    }
    static int rank(String path) {
        String p = path.toLowerCase(Locale.ROOT);
        for (String s : new String[]{"/dcim/", "/pictures/", "/documents/", "/music/", "/movies/"}) if (p.contains(s)) return 0;
        for (String s : new String[]{"/download/", "/whatsapp/", "/telegram/", "/bluetooth/"}) if (p.contains(s)) return 2;
        return 1;
    }

    boolean excluded(String path) {
        for (String x : excludes) if (path.equals(x) || path.startsWith(x.endsWith("/") ? x : x + "/")) return true;
        return false;
    }

    static String key(Entry e) { return e.file.getAbsolutePath() + "|" + e.size + "|" + e.mtime; }

    static String quick(Entry e) {
        try (RandomAccessFile r = new RandomAccessFile(e.file, "r")) {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] b = new byte[CHUNK];
            int n = r.read(b); if (n > 0) md.update(b, 0, n);
            if (e.size > CHUNK) { r.seek(Math.max(CHUNK, e.size - CHUNK)); n = r.read(b); if (n > 0) md.update(b, 0, n); }
            return hex(md.digest());
        } catch (Exception ex) { return null; }
    }
    static String full(Entry e) {
        try (InputStream in = new BufferedInputStream(new FileInputStream(e.file), 256 * 1024)) {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] b = new byte[256 * 1024]; int n;
            while ((n = in.read(b)) > 0) md.update(b, 0, n);
            return hex(md.digest());
        } catch (Exception ex) { return null; }
    }
    static String hex(byte[] d) { StringBuilder s = new StringBuilder(); for (byte x : d) s.append(String.format("%02x", x)); return s.toString(); }

    void loadCache() {
        try (BufferedReader r = new BufferedReader(new FileReader(cacheFile))) {
            String l; while ((l = r.readLine()) != null) { int i = l.lastIndexOf('\t'); if (i > 0) cache.put(l.substring(0, i), l.substring(i + 1)); }
        } catch (Exception ignored) {}
    }
    void saveCache() {
        try (Writer w = new BufferedWriter(new FileWriter(cacheFile))) {
            cache.putAll(newCache);
            for (Map.Entry<String, String> e : cache.entrySet()) w.write(e.getKey() + "\t" + e.getValue() + "\n");
        } catch (Exception ignored) {}
    }
}
