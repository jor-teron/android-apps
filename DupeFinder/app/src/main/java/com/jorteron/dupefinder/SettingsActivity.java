package com.jorteron.dupefinder;

import android.app.*;
import android.graphics.*;
import android.os.*;
import android.view.*;
import android.widget.*;
import java.io.File;
import java.util.*;

public class SettingsActivity extends Activity {
    float dp; LinearLayout incBox, excBox;
    int px(int v) { return (int) (v * dp + 0.5f); }

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        dp = getResources().getDisplayMetrics().density;
        ScrollView sv = new ScrollView(this);
        LinearLayout root = new LinearLayout(this); root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(px(16), px(16), px(16), px(24)); sv.addView(root);
        LinearLayout top = new LinearLayout(this); top.setGravity(Gravity.CENTER_VERTICAL);
        TextView back = new TextView(this); back.setText("←"); back.setTextSize(24); back.setPadding(0, 0, px(16), 0);
        back.setTextColor(0xFF1A1A1A); back.setOnClickListener(v -> finish()); top.addView(back);
        TextView t = new TextView(this); t.setText("Settings"); t.setTextSize(24); t.setTypeface(Typeface.DEFAULT_BOLD); t.setTextColor(0xFF1A1A1A);
        top.addView(t); root.addView(top);

        root.addView(header("Scan folders"));
        root.addView(hint("Only these folders (and their subfolders) are scanned."));
        incBox = new LinearLayout(this); incBox.setOrientation(LinearLayout.VERTICAL); root.addView(incBox);
        LinearLayout r1 = new LinearLayout(this);
        Button add = btn("Add folder", R.drawable.bg_btn); add.setOnClickListener(v -> browse(Prefs.def(), "includes"));
        Button reset = btn("Reset to default", R.drawable.bg_btn_grey);
        reset.setOnClickListener(v -> { Prefs.setList(this, "includes", null); render(); });
        LinearLayout.LayoutParams a = new LinearLayout.LayoutParams(0, px(44), 1), c = new LinearLayout.LayoutParams(0, px(44), 1);
        c.leftMargin = px(8); r1.addView(add, a); r1.addView(reset, c); root.addView(r1);

        root.addView(header("Excluded folders"));
        root.addView(hint("These folders are skipped. Android/data, Android/obb and hidden folders are always skipped."));
        excBox = new LinearLayout(this); excBox.setOrientation(LinearLayout.VERTICAL); root.addView(excBox);
        Button addX = btn("Add excluded folder", R.drawable.bg_btn); addX.setOnClickListener(v -> browse(Prefs.def(), "excludes"));
        root.addView(addX, new LinearLayout.LayoutParams(-1, px(44)));

        root.addView(header("About"));
        TextView ab = new TextView(this); ab.setTextColor(0xFF1A1A1A); ab.setTextSize(15); ab.setLineSpacing(px(3), 1f);
        ab.setBackgroundResource(R.drawable.bg_card); ab.setPadding(px(12), px(12), px(12), px(12));
        ab.setText("DupeFinder\nVersion v" + BuildConfig.VERSION_NAME + "\nCredit: Jor Teron\nReleased: "
            + BuildConfig.FIRST_RELEASE + " to " + BuildConfig.RELEASE_DATE);
        root.addView(ab);
        setContentView(sv);
        render();
    }

    TextView header(String s) { TextView t = new TextView(this); t.setText(s); t.setTextSize(17); t.setTypeface(Typeface.DEFAULT_BOLD);
        t.setTextColor(0xFF1E6FD9); t.setPadding(0, px(20), 0, px(2)); return t; }
    TextView hint(String s) { TextView t = new TextView(this); t.setText(s); t.setTextSize(13); t.setTextColor(0xFF5F6B7A); t.setPadding(0, 0, 0, px(6)); return t; }
    Button btn(String s, int bg) { Button x = new Button(this); x.setText(s); x.setAllCaps(false); x.setTextColor(Color.WHITE);
        x.setBackgroundResource(bg); x.setStateListAnimator(null); return x; }

    String pretty(String p) { String r = Prefs.def(); return p.equals(r) ? "Internal storage" : p.startsWith(r + "/") ? "Internal/" + p.substring(r.length() + 1) : p; }

    void render() { fill(incBox, "includes", Prefs.includes(this)); fill(excBox, "excludes", Prefs.excludes(this)); }
    void fill(LinearLayout box, String key, List<String> l) {
        box.removeAllViews();
        if (l.isEmpty()) { box.addView(hint(key.equals("includes") ? "No folders – nothing will be scanned." : "None")); return; }
        for (String p : l) {
            LinearLayout row = new LinearLayout(this); row.setGravity(Gravity.CENTER_VERTICAL);
            row.setBackgroundResource(R.drawable.bg_card); row.setPadding(px(12), px(4), px(4), px(4));
            TextView tv = new TextView(this); tv.setText(pretty(p)); tv.setTextColor(0xFF1A1A1A);
            row.addView(tv, new LinearLayout.LayoutParams(0, -2, 1));
            Button rm = new Button(this, null, android.R.attr.borderlessButtonStyle); rm.setText("Remove"); rm.setAllCaps(false); rm.setTextColor(0xFFD93025);
            rm.setOnClickListener(v -> { List<String> m = new ArrayList<>(key.equals("includes") ? Prefs.includes(this) : Prefs.excludes(this));
                m.remove(p); Prefs.setList(this, key, m); render(); });
            row.addView(rm);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2); lp.bottomMargin = px(4);
            box.addView(row, lp);
        }
    }

    /** Simple built-in folder browser over the File API. */
    void browse(String start, String key) {
        final String[] cur = {start};
        ListView lv = new ListView(this);
        TextView path = new TextView(this); path.setPadding(px(20), px(8), px(20), px(8)); path.setTextColor(0xFF5F6B7A);
        LinearLayout wrap = new LinearLayout(this); wrap.setOrientation(LinearLayout.VERTICAL);
        wrap.addView(path); wrap.addView(lv, new LinearLayout.LayoutParams(-1, px(360)));
        List<String> names = new ArrayList<>();
        ArrayAdapter<String> ad = new ArrayAdapter<>(this, android.R.layout.simple_list_item_1, names);
        lv.setAdapter(ad);
        Runnable load = () -> {
            names.clear();
            File d = new File(cur[0]);
            if (!cur[0].equals(Prefs.def()) && d.getParentFile() != null) names.add("⬆  ..");
            File[] fs = d.listFiles(); List<String> dirs = new ArrayList<>();
            if (fs != null) for (File f : fs) if (f.isDirectory() && !f.getName().startsWith(".")) dirs.add(f.getName());
            Collections.sort(dirs, String.CASE_INSENSITIVE_ORDER);
            for (String n : dirs) names.add("📁  " + n);
            path.setText(pretty(cur[0]));
            ad.notifyDataSetChanged(); lv.setSelection(0);
        };
        lv.setOnItemClickListener((p, v, i, id) -> {
            String n = names.get(i);
            cur[0] = n.startsWith("⬆") ? new File(cur[0]).getParent() : cur[0] + "/" + n.substring(4);
            load.run();
        });
        load.run();
        new AlertDialog.Builder(this).setTitle(key.equals("includes") ? "Choose folder to scan" : "Choose folder to exclude").setView(wrap)
            .setPositiveButton("Select this folder", (d, w) -> {
                List<String> m = new ArrayList<>(key.equals("includes") ? Prefs.includes(this) : Prefs.excludes(this));
                if (!m.contains(cur[0])) m.add(cur[0]);
                Prefs.setList(this, key, m); render();
            }).setNegativeButton("Cancel", null).show();
    }
}
