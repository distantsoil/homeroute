package android.os;
public class Bundle {
    private final java.util.Map<String,IBinder> values = new java.util.HashMap<>();
    public void putBinder(String key, IBinder value) { values.put(key, value); }
    public IBinder getBinder(String key) { return values.get(key); }
}
