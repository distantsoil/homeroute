// Copyright 2026 distantsoil
// SPDX-License-Identifier: AGPL-3.0-only
package android.os;
/** Models API19's swallowed publication failure; never publishes an Android service. */
public final class ServiceManager {
    public static IBinder service, aaService;
    public static boolean reject;
    public static int publications, lookups;
    public static Runnable duringAdd;
    public static void addService(String name, IBinder binder) {
        publications++;
        Runnable action=duringAdd; duringAdd=null;
        if (action != null) action.run();
        if (!reject) {
            if ("homeroutes.aa".equals(name)) aaService=binder;
            else if ("homeroutes".equals(name)) service=binder;
            else throw new AssertionError(name);
        }
    }
    public static IBinder checkService(String name) {
        if ("homeroutes.aa".equals(name)) return aaService;
        if ("homeroutes".equals(name)) return service;
        throw new AssertionError(name);
    }
    public static IBinder getService(String name) {
        if ("homeroutes".equals(name)) lookups++;
        return checkService(name);
    }
}
