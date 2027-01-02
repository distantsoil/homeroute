// Copyright 2026 distantsoil
// SPDX-License-Identifier: AGPL-3.0-only
package android.os;
import java.util.HashMap;
import java.util.Map;
import java.util.ArrayList;
import java.util.List;
/** Startup-only property boundary, not an Android property-service simulation. */
public final class SystemProperties {
    public static final Map<String, String> values = new HashMap<String, String>();
    public static final Map<String, List<String>> writes = new HashMap<String, List<String>>();
    public static boolean reject;
    public static synchronized String get(String key) { return values.getOrDefault(key,""); }
    public static synchronized void await(String key, String prefix) throws InterruptedException {
        long deadline=System.nanoTime()+2_000_000_000L;
        while (!get(key).startsWith(prefix)) {
            long remaining=deadline-System.nanoTime();
            if (remaining <= 0) throw new AssertionError("Expected "+prefix+" but saw "+get(key));
            SystemProperties.class.wait(Math.max(1,remaining/1_000_000L));
        }
    }
    public static synchronized void set(String key, String value) {
        if (key.length() > 31 || value.length() > 91) throw new IllegalArgumentException("API19 property limit");
        if (reject) throw new SecurityException("Property write denied");
        values.put(key, value);
        List<String> history=writes.get(key);
        if (history == null) { history=new ArrayList<String>(); writes.put(key,history); }
        history.add(value);
        SystemProperties.class.notifyAll();
    }
}
