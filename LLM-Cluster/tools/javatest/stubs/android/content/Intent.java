package android.content;
import java.util.HashMap;
public class Intent {
    public static final String ACTION_BATTERY_CHANGED = "battery";
    public final HashMap<String, Integer> ints = new HashMap<>();
    public int getIntExtra(String k, int d) { Integer v = ints.get(k); return v == null ? d : v; }
}
