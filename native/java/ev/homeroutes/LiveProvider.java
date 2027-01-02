// Copyright 2026 distantsoil
// SPDX-License-Identifier: AGPL-3.0-only
package ev.homeroutes;

import android.app.ActivityManager;
import android.app.KeyguardManager;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.net.LocalSocket;
import android.net.LocalSocketAddress;
import android.os.Binder;
import android.os.Bundle;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.Parcel;
import android.os.PowerManager;
import android.os.SystemClock;
import android.util.Log;
import java.io.IOException;
import java.util.List;

/** An optional endpoint inside the existing receiver process. No exported Android service. */
final class LiveProvider extends BroadcastReceiver {
    static final String ACTION = "ev.homeroute.live.DISCOVER_V1";
    static final String ENDPOINT = "ev.homeroute.live.endpoint";
    static final String OPEN = "ev.homeroute.live.open.v1";
    static final String SLOT = "ev.homeroute.live.slot.v1";
    private static final long CHECK_MS = 750, DEADLINE_MS = 4000;
    private final Context context;
    private final Handler queue = new Handler(Looper.getMainLooper());
    private final boolean aa;
    private LiveHandoff active;

    private LiveProvider(Context context, boolean aa) {
        this.context = context;
        this.aa = aa;
    }

    static void install(Context context, boolean aa) {
        try {
            Context app = context.getApplicationContext();
            if (app != null) app.registerReceiver(new LiveProvider(app, aa), new IntentFilter(ACTION));
        } catch (RuntimeException | LinkageError unavailable) {
            // Failure here must never change receiver admission or stock Home.
            Log.w("HomeRoute", "Optional Home connection unavailable");
        }
    }

    @Override public void onReceive(Context ignored, Intent intent) {
        if (!ACTION.equals(intent.getAction()) || !isOrderedBroadcast() ||
                !context.getPackageName().equals(intent.getPackage()) || !Bridge.candidate()) return;
        Bundle result = new Bundle();
        result.putBinder(ENDPOINT, endpoint);
        setResultExtras(result);
    }

    private final Binder endpoint = new Binder() {
        @Override protected boolean onTransact(int code, Parcel p, Parcel reply, int flags) {
            if (code != FIRST_CALL_TRANSACTION) return false;
            p.enforceInterface(OPEN);
            final int uid = Binder.getCallingUid();
            IBinder owner = p.readStrongBinder();
            return owner != null && uid >= 10000 && uid <= 19999 &&
                    queue.post(() -> connect(uid, owner));
        }
    };

    private void connect(int caller, IBinder owner) {
        if (active != null || !Bridge.candidate()) return;
        LocalSocket lock = null;
        try {
            LiveHomePolicy.Install home = LiveHomePolicy.resolve(context.getPackageManager());
            if (home == null || home.uid != caller) return;
            Eligibility state = new Eligibility(home, owner);
            LiveHomePolicy policy = new LiveHomePolicy(home,
                    () -> LiveHomePolicy.resolve(context.getPackageManager()), state);
            if (!policy.allowed()) return;
            // Both receivers contend for one kernel name. Never listen, connect or send data.
            // The winning coordinator owns it until exact GL retirement or process death.
            lock = new LocalSocket(LocalSocket.SOCKET_STREAM);
            lock.bind(new LocalSocketAddress(SLOT, LocalSocketAddress.Namespace.ABSTRACT));
            LiveHandoff link = LiveHandoff.openFrom(caller, queue, owner, policy, DEADLINE_MS);
            if (link == null) return;
            final LocalSocket reservation = lock;
            active = link;
            link.whenDrained(() -> { release(reservation); active = null; });
            lock = null;
            if (!link.coordinator.registerLocal(aa, queue)) { link.close(); return; }
            new Health(link, policy).run();
        } catch (IOException | RuntimeException | LinkageError unavailable) {
            if (active != null) active.close();
        } finally {
            if (lock != null) release(lock);
        }
    }

    static void release(LocalSocket socket) {
        try { socket.close(); } catch (IOException ignored) { /* Remain unavailable on failure. */ }
    }

    static boolean foreground(Context context, LiveHomePolicy.Install home) {
        ActivityManager tasks = (ActivityManager) context.getSystemService(Context.ACTIVITY_SERVICE);
        List<ActivityManager.RunningTaskInfo> top = tasks.getRunningTasks(1);
        return top != null && !top.isEmpty() && home.isTop(top.get(0).topActivity);
    }

    static boolean safetyClear(Context context) {
        PowerManager power = (PowerManager) context.getSystemService(Context.POWER_SERVICE);
        KeyguardManager lock = (KeyguardManager) context.getSystemService(Context.KEYGUARD_SERVICE);
        return power.isScreenOn() && !lock.isKeyguardLocked();
    }

    private final class Eligibility implements LiveHomePolicy.Evidence {
        private final LiveHomePolicy.Install home;
        private final IBinder owner;
        Eligibility(LiveHomePolicy.Install home, IBinder owner) { this.home = home; this.owner = owner; }

        // The driver's selected default HOME and that installation's explicit live request.
        // LiveHomePolicy re-resolves the component, unique UID, signer and update on each check.
        public boolean consentCurrent() { return owner.isBinderAlive(); }
        public boolean peersAuthenticated() { return android.os.Process.myUid() == 1000 && Bridge.candidate(); }
        public boolean foregroundHome() { return foreground(context, home); }
        public boolean safetyClear() { return LiveProvider.safetyClear(context); }
        public boolean factoryExcluded() { return Bridge.factoryIdle() && Bridge.otherFactoryIdle(aa); }
    }

    private final class Health implements Runnable {
        final LiveHandoff link;
        final LiveHomePolicy policy;
        long last = SystemClock.uptimeMillis();
        boolean pending;
        Health(LiveHandoff link, LiveHomePolicy policy) { this.link = link; this.policy = policy; }
        public void run() {
            if (link.isClosed()) return;
            if (!policy.allowed() || SystemClock.uptimeMillis() - last >= DEADLINE_MS) {
                link.close();
                return;
            }
            if (!pending) {
                pending = true;
                if (!Bridge.checkRenderer(() -> queue.post(() -> {
                    if (link.isClosed()) return;
                    pending = false;
                    last = SystemClock.uptimeMillis();
                    link.renew();
                }))) { link.close(); return; }
            }
            if (!queue.postDelayed(this, CHECK_MS)) link.close();
        }
    }
}
