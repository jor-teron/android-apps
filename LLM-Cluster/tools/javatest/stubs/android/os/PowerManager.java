package android.os;
public class PowerManager {
    public static final int PARTIAL_WAKE_LOCK = 1;
    public class WakeLock {
        boolean held;
        public void setReferenceCounted(boolean b) { }
        public void acquire(long t) { held = true; }
        public void release() { held = false; }
        public boolean isHeld() { return held; }
    }
    public WakeLock newWakeLock(int f, String tag) { return new WakeLock(); }
}
