package android.content;
import java.io.File;
public class Context {
    public static final int MODE_PRIVATE = 0;
    public static final String POWER_SERVICE = "power";
    public static Intent battery = new Intent();
    static final SharedPreferences sp = new SharedPreferences();
    public File filesDir = new File("/tmp/llmc-files");
    public Context getApplicationContext() { return this; }
    public SharedPreferences getSharedPreferences(String n, int m) { return sp; }
    public Intent registerReceiver(BroadcastReceiver r, IntentFilter f) { return battery; }
    public void unregisterReceiver(BroadcastReceiver r) { }
    public Object getSystemService(String n) { return new android.os.PowerManager(); }
    public android.content.pm.ApplicationInfo getApplicationInfo() { return new android.content.pm.ApplicationInfo(); }
    public File getFilesDir() { filesDir.mkdirs(); return filesDir; }
}
