// Copyright 2026 distantsoil
// SPDX-License-Identifier: AGPL-3.0-only
package android.content;

import android.app.ActivityManager;
import android.app.KeyguardManager;
import android.content.pm.PackageManager;
import android.os.Bundle;
import android.os.Handler;
import android.os.IBinder;
import android.os.PowerManager;

// Only the live bootstrap test installs a receiver. No platform or process simulation elsewhere.
public class Context {
    public static final String CAR = "com.daudio.app.dipo", AA = "com.google.android.projection.sink";
    public static final int BIND_AUTO_CREATE = 1;
    public static ServiceConnection mapConnection;
    public static ComponentName mapComponent;
    public static int mapBinds, mapUnbinds;
    public static boolean bindRefuses, bindDenies;
    public static final PackageManager pm = new PackageManager();
    public static final ActivityManager tasks = new ActivityManager();
    public static final KeyguardManager keyguard = new KeyguardManager();
    public static final PowerManager power = new PowerManager();
    private static BroadcastReceiver endpoint;
    public static String target;
    private static Context provider;
    public Context getApplicationContext() { return this; }
    public String getPackageName() { return this == provider ? target : "home"; }
    public PackageManager getPackageManager() { return pm; }
    public Object getSystemService(String name) {
        if ("activity".equals(name)) return tasks;
        if ("keyguard".equals(name)) return keyguard;
        if ("power".equals(name)) return power;
        throw new AssertionError(name);
    }
    public Intent registerReceiver(BroadcastReceiver receiver, IntentFilter filter) {
        provider = this;
        endpoint = receiver;
        return null;
    }
    public boolean bindService(Intent intent, ServiceConnection connection, int flags) {
        assert flags == BIND_AUTO_CREATE && mapConnection == null;
        mapComponent = intent.getComponent();
        mapConnection = connection;
        mapBinds++;
        if (bindDenies) throw new SecurityException("Synthetic bind denial after dispatch registration");
        return !bindRefuses;
    }
    public void unbindService(ServiceConnection connection) {
        assert mapConnection == connection;
        mapUnbinds++;
        mapConnection = null;
    }
    public void sendOrderedBroadcast(Intent intent, String permission, BroadcastReceiver result,
                                    Handler ui, int code, String data, Bundle initial) {
        ui.post(() -> {
            if (endpoint != null && target.equals(intent.getPackage())) {
                endpoint.setResultExtras(null);
                endpoint.onReceive(provider, intent);
                result.setResultExtras(endpoint.getResultExtras(false));
            }
            result.onReceive(this, intent);
        });
    }
}
