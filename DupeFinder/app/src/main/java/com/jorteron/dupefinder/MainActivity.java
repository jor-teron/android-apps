package com.jorteron.dupefinder;

import android.Manifest;
import android.app.*;
import android.content.*;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.graphics.*;
import android.media.MediaScannerConnection;
import android.media.ThumbnailUtils;
import android.net.Uri;
import android.os.*;
import android.provider.MediaStore;
import android.provider.Settings;
import android.text.format.DateFormat;
import android.text.format.Formatter;
import android.util.LruCache;
import android.util.Size;
import android.view.*;
import android.webkit.MimeTypeMap;
import android.widget.*;
import java.io.File;
import java.util.*;
import java.util.concurrent.*;

public class MainActivity extends Activity {
    static final int REQ_PERM = 1, REQ_TRASH = 2;
    final Handler ui = new Handler(Looper.getMainLooper());
    final ExecutorService scanExec = Executors.newSingleThreadExecutor();
    final ExecutorService thumbExec = Executors.newFixedThreadPool(2);
    LruCache<String, Bitmap> thumbs;
    volatile boolean scanning, cancel;

    List<List<Scanner.Entry>> groups = new ArrayList<>();
    final List<Object> rows = new ArrayList<>(); // List<Entry> header or Entry
    TextView status, summary, note;
    ProgressBar progress;
    Button scanBtn, trashBtn, deleteBtn;
    GridView grid;
    Adapter adapter;
    List<Scanner.Entry> pendingTrash;
    float dp;

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        dp = getResources().getDisplayMetrics().density;
        int mem = (int) (Runtime.getRuntime().maxMemory() / 8);
        thumbs = new LruCache<String, Bitmap>(mem) { @Override protected int sizeOf(String k, Bitmap v) { return v.getByteCount(); } };
        buildUi();
        ensurePermission();
    }

    @Override protected void onDestroy() { cancel = true; scanExec.shutdownNow(); thumbExec.shutdownNow(); super.onDestroy(); }

    // ---------- UI ----------
    int px(int v) { return (int) (v * dp + 0.5f); }
    Button btn(String t, int bg) {
        Button x = new Button(this); x.setText(t); x.setAllCaps(false); x.setTextColor(Color.WHITE);
        x.setBackgroundResource(bg); x.setTextSize(15); x.setStateListAnimator(null);
        return x;
    }
    void buildUi() {
        LinearLayout root = new LinearLayout(this); root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(px(16), px(16), px(16), px(12));
        TextView title = new TextView(this); title.setText("DupeFinder"); title.setTextSize(24);
        title.setTypeface(Typeface.DEFAULT_BOLD); title.setTextColor(0xFF1A1A1A);
        LinearLayout top = new LinearLayout(this); top.setGravity(Gravity.CENTER_VERTICAL);
        top.addView(title, new LinearLayout.LayoutParams(0, -2, 1));
        Button set = new Button(this, null, android.R.attr.borderlessButtonStyle); set.setText("Settings"); set.setAllCaps(false);
        set.setTextColor(0xFF1E6FD9); set.setOnClickListener(v -> { if (!scanning) startActivity(new Intent(this, SettingsActivity.class)); });
        top.addView(set); root.addView(top);
        status = new TextView(this); status.setTextColor(0xFF5F6B7A); status.setPadding(0, px(4), 0, px(8));
        status.setText("Find exact duplicate files. The oldest copy is kept.");
        root.addView(status);
        HorizontalScrollView hs = new HorizontalScrollView(this); hs.setHorizontalScrollBarEnabled(false);
        LinearLayout chips = new LinearLayout(this); hs.addView(chips); chipRow = chips;
        String[] labels = {"All", "Images", "Videos", "Audio", "Documents", "APKs", "Others"};
        for (int i = 0; i < labels.length; i++) {
            TextView c = new TextView(this); c.setText(labels[i]); c.setTextSize(14); c.setPadding(px(14), px(6), px(14), px(6));
            final int bit = i == 0 ? 0 : 1 << (i - 1);
            c.setOnClickListener(v -> { if (scanning) return; int k = Prefs.kinds(this);
                if (bit == 0) k = Scanner.K_ALL; else { k = k == Scanner.K_ALL ? bit : k ^ bit; if (k == 0) k = Scanner.K_ALL; }
                Prefs.setKinds(this, k); paintChips(); });
            c.setTag(bit);
            LinearLayout.LayoutParams cl = new LinearLayout.LayoutParams(-2, -2); cl.rightMargin = px(6);
            chips.addView(c, cl);
        }
        LinearLayout.LayoutParams hl = new LinearLayout.LayoutParams(-1, -2); hl.bottomMargin = px(8);
        root.addView(hs, hl); paintChips();
        progress = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        progress.setVisibility(View.GONE); root.addView(progress);
        scanBtn = btn("Scan", R.drawable.bg_btn);
        scanBtn.setOnClickListener(v -> { if (scanning) cancel = true; else startScan(); });
        root.addView(scanBtn, new LinearLayout.LayoutParams(-1, px(48)));
        summary = new TextView(this); summary.setTextColor(0xFF1A1A1A); summary.setTextSize(15);
        summary.setPadding(0, px(10), 0, px(6)); root.addView(summary);

        grid = new GridView(this); grid.setNumColumns(1); grid.setVerticalSpacing(px(4));
        adapter = new Adapter(); grid.setAdapter(adapter);
        root.addView(grid, new LinearLayout.LayoutParams(-1, 0, 1));

        note = new TextView(this); note.setTextSize(12); note.setTextColor(0xFF8A5A00); note.setPadding(0, px(6), 0, px(6));
        note.setText(Build.VERSION.SDK_INT >= 30
            ? "Trash: photos, videos & audio go to Android's trash (restorable for 30 days). Other files can only be deleted permanently."
            : "On this Android version files can only be deleted permanently (no trash).");
        root.addView(note);
        LinearLayout bar = new LinearLayout(this);
        trashBtn = btn("Move to Trash", R.drawable.bg_btn);
        deleteBtn = btn("Delete permanently", R.drawable.bg_btn_red);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, px(48), 1);
        LinearLayout.LayoutParams lp2 = new LinearLayout.LayoutParams(0, px(48), 1); lp2.leftMargin = px(8);
        if (Build.VERSION.SDK_INT >= 30) bar.addView(trashBtn, lp); else lp2.leftMargin = 0;
        bar.addView(deleteBtn, lp2);
        trashBtn.setOnClickListener(v -> moveToTrash());
        deleteBtn.setOnClickListener(v -> confirmDelete());
        root.addView(bar);
        setContentView(root);
        refresh();
    }

    LinearLayout chipRow;
    void paintChips() {
        int k = Prefs.kinds(this);
        for (int i = 0; i < chipRow.getChildCount(); i++) {
            TextView c = (TextView) chipRow.getChildAt(i); int bit = (Integer) c.getTag();
            boolean on = bit == 0 ? k == Scanner.K_ALL : k != Scanner.K_ALL && (k & bit) != 0;
            c.setBackgroundResource(on ? R.drawable.bg_chip_on : R.drawable.bg_chip_off);
            c.setTextColor(on ? Color.WHITE : 0xFF1A1A1A);
        }
    }

    // ---------- permission ----------
    boolean hasPermission() {
        if (Build.VERSION.SDK_INT >= 30) return Environment.isExternalStorageManager();
        if (Build.VERSION.SDK_INT >= 23) return checkSelfPermission(Manifest.permission.READ_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED
                && checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED;
        return true;
    }
    void ensurePermission() {
        if (hasPermission()) return;
        new AlertDialog.Builder(this).setTitle("Allow file access")
            .setMessage("DupeFinder needs access to all files to find duplicates in your photos, videos, documents and downloads. Nothing leaves your phone.")
            .setPositiveButton("Allow", (d, w) -> requestPermission())
            .setNegativeButton("Not now", null).show();
    }
    void requestPermission() {
        if (Build.VERSION.SDK_INT >= 30) {
            try { startActivity(new Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, Uri.parse("package:" + getPackageName()))); }
            catch (Exception e) { startActivity(new Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION)); }
        } else if (Build.VERSION.SDK_INT >= 23) {
            requestPermissions(new String[]{Manifest.permission.READ_EXTERNAL_STORAGE, Manifest.permission.WRITE_EXTERNAL_STORAGE}, REQ_PERM);
        }
    }

    // ---------- scan ----------
    void startScan() {
        if (!hasPermission()) { ensurePermission(); return; }
        scanning = true; cancel = false;
        scanBtn.setText("Stop"); progress.setVisibility(View.VISIBLE); progress.setIndeterminate(true);
        groups = new ArrayList<>(); refresh();
        List<File> inc = new ArrayList<>(); for (String x : Prefs.includes(this)) inc.add(new File(x));
        List<String> exc = Prefs.excludes(this); int kinds = Prefs.kinds(this);
        if (inc.isEmpty()) { toast("No scan folders set. Add one in Settings."); scanning = false; scanBtn.setText("Scan"); progress.setVisibility(View.GONE); return; }
        scanExec.execute(() -> {
            List<List<Scanner.Entry>> res = null; String err = null;
            try {
                res = new Scanner(Environment.getExternalStorageDirectory(), inc, exc, kinds, new File(getFilesDir(), "hashcache.tsv")).run(new Scanner.Progress() {
                    long last;
                    public void update(String msg, int done, int total) {
                        long now = SystemClock.uptimeMillis(); if (now - last < 150) return; last = now;
                        ui.post(() -> { status.setText(msg);
                            if (total > 0) { progress.setIndeterminate(false); progress.setMax(total); progress.setProgress(done); } });
                    }
                    public boolean cancelled() { return cancel; }
                });
            } catch (Throwable t) { err = t.toString(); }
            final List<List<Scanner.Entry>> r = res; final String e = err;
            ui.post(() -> {
                scanning = false; scanBtn.setText("Scan again"); progress.setVisibility(View.GONE);
                if (e != null) status.setText("Scan failed: " + e);
                else if (r == null) status.setText("Scan stopped.");
                else { groups = r; status.setText(r.isEmpty() ? "No duplicates found. 🎉" : r.size() + " duplicate groups found. Extra copies are ticked."); }
                refresh();
            });
        });
    }

    void refresh() {
        rows.clear();
        long free = 0; int n = 0;
        for (List<Scanner.Entry> g : groups) { rows.add(g); for (Scanner.Entry e : g) { rows.add(e); if (e.checked) { free += e.size; n++; } } }
        summary.setText(groups.isEmpty() ? "" : n + " files selected · " + Formatter.formatShortFileSize(this, free) + " to free");
        trashBtn.setEnabled(n > 0); deleteBtn.setEnabled(n > 0);
        trashBtn.setAlpha(n > 0 ? 1f : .4f); deleteBtn.setAlpha(n > 0 ? 1f : .4f);
        adapter.notifyDataSetChanged();
    }

    List<Scanner.Entry> selected() {
        List<Scanner.Entry> l = new ArrayList<>();
        for (List<Scanner.Entry> g : groups) for (Scanner.Entry e : g) if (e.checked) l.add(e);
        return l;
    }

    // ---------- actions ----------
    static String mime(File f) {
        String n = f.getName(); int i = n.lastIndexOf('.');
        if (i < 0) return null;
        return MimeTypeMap.getSingleton().getMimeTypeFromExtension(n.substring(i + 1).toLowerCase(Locale.ROOT));
    }
    static int mediaKind(File f) { // 1 image 2 video 3 audio 0 other
        String m = mime(f); if (m == null) return 0;
        return m.startsWith("image/") ? 1 : m.startsWith("video/") ? 2 : m.startsWith("audio/") ? 3 : 0;
    }
    Uri mediaUri(File f) {
        Uri base = MediaStore.Files.getContentUri("external");
        try (Cursor c = getContentResolver().query(base, new String[]{MediaStore.MediaColumns._ID, MediaStore.Files.FileColumns.MEDIA_TYPE},
                MediaStore.MediaColumns.DATA + "=?", new String[]{f.getAbsolutePath()}, null)) {
            if (c != null && c.moveToFirst()) {
                long id = c.getLong(0); int t = c.getInt(1);
                Uri u = t == MediaStore.Files.FileColumns.MEDIA_TYPE_IMAGE ? MediaStore.Images.Media.EXTERNAL_CONTENT_URI
                      : t == MediaStore.Files.FileColumns.MEDIA_TYPE_VIDEO ? MediaStore.Video.Media.EXTERNAL_CONTENT_URI
                      : t == MediaStore.Files.FileColumns.MEDIA_TYPE_AUDIO ? MediaStore.Audio.Media.EXTERNAL_CONTENT_URI : null;
                return u == null ? null : ContentUris.withAppendedId(u, id);
            }
        } catch (Exception ignored) {}
        return null;
    }

    void moveToTrash() {
        if (Build.VERSION.SDK_INT < 30) return;
        List<Scanner.Entry> sel = selected();
        thumbExec.execute(() -> {
            List<Scanner.Entry> media = new ArrayList<>(); List<Uri> uris = new ArrayList<>(); int other = 0;
            for (Scanner.Entry e : sel) {
                Uri u = mediaKind(e.file) != 0 ? mediaUri(e.file) : null;
                if (u != null) { media.add(e); uris.add(u); } else other++;
            }
            final int skipped = other;
            ui.post(() -> {
                if (media.isEmpty()) { toast("None of the selected files are photos, videos or audio. Use Delete permanently."); return; }
                try {
                    PendingIntent pi = MediaStore.createTrashRequest(getContentResolver(), uris, true);
                    pendingTrash = media;
                    startIntentSenderForResult(pi.getIntentSender(), REQ_TRASH, null, 0, 0, 0);
                    if (skipped > 0) toast(skipped + " non-media file(s) stay selected – they can only be deleted permanently.");
                } catch (Exception ex) { toast("Trash failed: " + ex.getMessage()); }
            });
        });
    }

    @Override protected void onActivityResult(int req, int res, Intent data) {
        super.onActivityResult(req, res, data);
        if (req == REQ_TRASH && pendingTrash != null) {
            if (res == RESULT_OK) { removeEntries(pendingTrash, false); toast(pendingTrash.size() + " moved to trash"); }
            pendingTrash = null;
        }
    }

    void confirmDelete() {
        List<Scanner.Entry> sel = selected(); long sz = 0; for (Scanner.Entry e : sel) sz += e.size;
        new AlertDialog.Builder(this).setTitle("Delete permanently?")
            .setMessage(sel.size() + " files (" + Formatter.formatShortFileSize(this, sz) + ") will be erased forever. This cannot be undone.")
            .setPositiveButton("Delete", (d, w) -> {
                thumbExec.execute(() -> {
                    List<Scanner.Entry> ok = new ArrayList<>();
                    for (Scanner.Entry e : sel) if (e.file.delete() || !e.file.exists()) ok.add(e);
                    ui.post(() -> { removeEntries(ok, true);
                        toast(ok.size() == sel.size() ? ok.size() + " files deleted" : ok.size() + " deleted, " + (sel.size() - ok.size()) + " failed"); });
                });
            }).setNegativeButton("Cancel", null).show();
    }

    void removeEntries(List<Scanner.Entry> gone, boolean rescan) {
        Set<Scanner.Entry> s = new HashSet<>(gone);
        Iterator<List<Scanner.Entry>> it = groups.iterator();
        while (it.hasNext()) { List<Scanner.Entry> g = it.next(); g.removeAll(s); if (g.size() < 2) it.remove(); }
        if (rescan && !gone.isEmpty()) {
            String[] p = new String[gone.size()]; for (int i = 0; i < p.length; i++) p[i] = gone.get(i).file.getAbsolutePath();
            MediaScannerConnection.scanFile(getApplicationContext(), p, null, null);
        }
        refresh();
    }
    void toast(String s) { Toast.makeText(this, s, Toast.LENGTH_LONG).show(); }

    // ---------- thumbnails ----------
    Bitmap loadThumb(File f) {
        int kind = mediaKind(f); if (kind == 0) return null;
        int sz = px(64);
        try {
            if (Build.VERSION.SDK_INT >= 29) {
                Uri u = mediaUri(f);
                if (u != null) try { return getContentResolver().loadThumbnail(u, new Size(sz, sz), null); } catch (Exception ignored) {}
                Size s = new Size(sz, sz);
                if (kind == 1) return ThumbnailUtils.createImageThumbnail(f, s, null);
                if (kind == 2) return ThumbnailUtils.createVideoThumbnail(f, s, null);
                return ThumbnailUtils.createAudioThumbnail(f, s, null);
            }
            if (kind == 1) {
                BitmapFactory.Options o = new BitmapFactory.Options(); o.inJustDecodeBounds = true;
                BitmapFactory.decodeFile(f.getAbsolutePath(), o);
                int ss = 1; while (o.outWidth / (ss * 2) >= sz && o.outHeight / (ss * 2) >= sz) ss *= 2;
                o = new BitmapFactory.Options(); o.inSampleSize = ss;
                return BitmapFactory.decodeFile(f.getAbsolutePath(), o);
            }
            if (kind == 2) return ThumbnailUtils.createVideoThumbnail(f.getAbsolutePath(), MediaStore.Video.Thumbnails.MINI_KIND);
        } catch (Throwable ignored) {}
        return null;
    }

    static String ext(File f) { String n = f.getName(); int i = n.lastIndexOf('.'); return i < 0 || n.length() - i > 6 ? "FILE" : n.substring(i + 1).toUpperCase(Locale.ROOT); }

    static class Holder { ImageView img; TextView ext, name, info, tag; CheckBox box; Scanner.Entry e; }

    class Adapter extends BaseAdapter {
        public int getCount() { return rows.size(); }
        public Object getItem(int i) { return rows.get(i); }
        public long getItemId(int i) { return i; }
        public int getViewTypeCount() { return 2; }
        public int getItemViewType(int i) { return rows.get(i) instanceof Scanner.Entry ? 1 : 0; }
        public boolean isEnabled(int i) { return false; }

        @SuppressWarnings("unchecked")
        public View getView(int pos, View cv, ViewGroup parent) {
            Object o = rows.get(pos);
            if (!(o instanceof Scanner.Entry)) {
                List<Scanner.Entry> g = (List<Scanner.Entry>) o;
                TextView t = cv instanceof TextView ? (TextView) cv : new TextView(MainActivity.this);
                t.setPadding(px(4), px(12), px(4), px(2)); t.setTextColor(0xFF1E6FD9); t.setTypeface(Typeface.DEFAULT_BOLD);
                t.setText(g.size() + " identical copies · " + Formatter.formatShortFileSize(MainActivity.this, g.get(0).size) + " each");
                return t;
            }
            Scanner.Entry e = (Scanner.Entry) o;
            Holder h;
            if (cv == null || !(cv.getTag() instanceof Holder)) {
                h = new Holder();
                LinearLayout row = new LinearLayout(MainActivity.this);
                row.setBackgroundResource(R.drawable.bg_card); row.setPadding(px(8), px(8), px(8), px(8));
                row.setGravity(Gravity.CENTER_VERTICAL);
                FrameLayout fr = new FrameLayout(MainActivity.this);
                h.img = new ImageView(MainActivity.this); h.img.setScaleType(ImageView.ScaleType.CENTER_CROP);
                fr.addView(h.img, new FrameLayout.LayoutParams(-1, -1));
                h.ext = new TextView(MainActivity.this); h.ext.setTextColor(Color.WHITE); h.ext.setTextSize(10);
                h.ext.setTypeface(Typeface.DEFAULT_BOLD); h.ext.setGravity(Gravity.CENTER);
                fr.addView(h.ext, new FrameLayout.LayoutParams(-1, -1));
                row.addView(fr, new LinearLayout.LayoutParams(px(64), px(64)));
                LinearLayout col = new LinearLayout(MainActivity.this); col.setOrientation(LinearLayout.VERTICAL);
                col.setPadding(px(10), 0, px(6), 0);
                h.tag = new TextView(MainActivity.this); h.tag.setText("Original · kept"); h.tag.setTextColor(Color.WHITE);
                h.tag.setTextSize(11); h.tag.setBackgroundResource(R.drawable.bg_tag); h.tag.setPadding(px(6), px(1), px(6), px(1));
                LinearLayout.LayoutParams tl = new LinearLayout.LayoutParams(-2, -2); col.addView(h.tag, tl);
                h.name = new TextView(MainActivity.this); h.name.setTextColor(0xFF1A1A1A); h.name.setSingleLine(); h.name.setEllipsize(android.text.TextUtils.TruncateAt.MIDDLE);
                col.addView(h.name);
                h.info = new TextView(MainActivity.this); h.info.setTextColor(0xFF5F6B7A); h.info.setTextSize(12); h.info.setMaxLines(2);
                h.info.setEllipsize(android.text.TextUtils.TruncateAt.START);
                col.addView(h.info);
                row.addView(col, new LinearLayout.LayoutParams(0, -2, 1));
                h.box = new CheckBox(MainActivity.this); row.addView(h.box);
                final Holder hh = h;
                h.box.setOnClickListener(v -> { hh.e.checked = hh.box.isChecked(); refresh(); });
                row.setOnClickListener(v -> { hh.e.checked = !hh.e.checked; refresh(); });
                row.setTag(h); cv = row;
            } else h = (Holder) cv.getTag();
            h.e = e;
            h.box.setChecked(e.checked);
            h.tag.setVisibility(e.keep ? View.VISIBLE : View.GONE);
            h.name.setText(e.file.getName());
            String parent2 = e.file.getParent(); String root = Environment.getExternalStorageDirectory().getAbsolutePath();
            if (parent2 != null && parent2.startsWith(root)) parent2 = "Internal" + parent2.substring(root.length());
            h.info.setText(Formatter.formatShortFileSize(MainActivity.this, e.size) + " · "
                + DateFormat.format("dd MMM yyyy, HH:mm", e.mtime) + "\n" + parent2);
            bindThumb(h, e.file);
            return cv;
        }
    }

    void bindThumb(Holder h, File f) {
        String key = f.getAbsolutePath();
        h.img.setTag(key);
        Bitmap b = thumbs.get(key);
        if (b != null) { h.img.setImageBitmap(b); h.ext.setText(""); return; }
        h.img.setImageResource(R.drawable.ic_file); h.ext.setText(ext(f));
        if (mediaKind(f) == 0) return;
        final ImageView iv = h.img; final TextView ev = h.ext;
        thumbExec.execute(() -> {
            if (!key.equals(iv.getTag())) return;
            Bitmap bm = loadThumb(f);
            if (bm == null) return;
            thumbs.put(key, bm);
            ui.post(() -> { if (key.equals(iv.getTag())) { iv.setImageBitmap(bm); ev.setText(""); } });
        });
    }
}
