package com.jor.hudspeedo;

import android.app.Activity;
import android.content.SharedPreferences;
import android.graphics.Color;
import android.os.Bundle;
import android.view.Gravity;
import android.view.WindowManager;
import android.widget.*;

public class SettingsActivity extends Activity {
    private static final int GREEN = Color.rgb(0, 255, 0);
    private SharedPreferences p;
    private LinearLayout root;

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        p = Prefs.get(this);
        getWindow().getDecorView().setBackgroundColor(Color.BLACK);
        ScrollView sv = new ScrollView(this);
        sv.setBackgroundColor(Color.BLACK);
        root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(48, 32, 48, 32);
        sv.addView(root);

        TextView title = text("HUD Settings", 26);
        root.addView(title);

        // Units
        root.addView(text("Units", 18));
        RadioGroup rg = new RadioGroup(this);
        rg.setOrientation(RadioGroup.HORIZONTAL);
        RadioButton kmh = radio("km/h", 1), ms = radio("m/s", 2);
        rg.addView(kmh); rg.addView(ms);
        rg.check(p.getBoolean(Prefs.UNITS_MS, false) ? 2 : 1);
        rg.setOnCheckedChangeListener((g, id) -> {
            p.edit().putBoolean(Prefs.UNITS_MS, id == 2).apply();
            toast("Units: " + (id == 2 ? "m/s" : "km/h"));
        });
        root.addView(rg);

        root.addView(sw("Mirror (windshield)", Prefs.MIRROR, true));
        root.addView(sw("Speed smoothing", Prefs.SMOOTH, true));
        root.addView(sw("Night dim (digits 40%)", Prefs.NIGHT, false));

        root.addView(slider("Screen brightness", Prefs.BRIGHT, 100, 1, true));
        root.addView(slider("Digit size", Prefs.SIZE, 80, 30, false));

        Button back = new Button(this);
        back.setText("Back to HUD");
        back.setOnClickListener(v -> finish());
        root.addView(back);

        setContentView(sv);
        applyBrightness(p.getInt(Prefs.BRIGHT, 100));
    }

    private TextView text(String s, int sp) {
        TextView t = new TextView(this);
        t.setText(s); t.setTextSize(sp); t.setTextColor(GREEN);
        t.setPadding(0, 20, 0, 8);
        return t;
    }

    private RadioButton radio(String s, int id) {
        RadioButton r = new RadioButton(this);
        r.setText(s); r.setId(id); r.setTextColor(Color.WHITE); r.setTextSize(18);
        r.setPadding(8, 8, 48, 8);
        return r;
    }

    private Switch sw(String label, String key, boolean def) {
        Switch s = new Switch(this);
        s.setText(label); s.setTextColor(Color.WHITE); s.setTextSize(18);
        s.setPadding(0, 24, 0, 24);
        s.setChecked(p.getBoolean(key, def));
        s.setOnCheckedChangeListener((v, c) -> {
            p.edit().putBoolean(key, c).apply();
            toast(label + (c ? " ON" : " OFF"));
        });
        return s;
    }

    private LinearLayout slider(String label, String key, int def, int min, boolean brightness) {
        LinearLayout l = new LinearLayout(this);
        l.setOrientation(LinearLayout.VERTICAL);
        TextView t = text(label + ": " + p.getInt(key, def) + "%", 18);
        SeekBar sb = new SeekBar(this);
        sb.setMax(100 - min);
        sb.setProgress(p.getInt(key, def) - min);
        sb.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar s, int prog, boolean u) {
                int v = prog + min;
                t.setText(label + ": " + v + "%");
                p.edit().putInt(key, v).apply();
                if (brightness) applyBrightness(v);
            }
            @Override public void onStartTrackingTouch(SeekBar s) {}
            @Override public void onStopTrackingTouch(SeekBar s) {}
        });
        l.addView(t); l.addView(sb);
        return l;
    }

    private void applyBrightness(int v) {
        WindowManager.LayoutParams lp = getWindow().getAttributes();
        lp.screenBrightness = Math.max(0.01f, v / 100f);
        getWindow().setAttributes(lp);
    }

    private void toast(String s) { Toast.makeText(this, s, Toast.LENGTH_SHORT).show(); }

    @Override public void finish() { super.finish(); overridePendingTransition(0, 0); }
}
