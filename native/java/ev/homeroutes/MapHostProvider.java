// Copyright 2026 distantsoil
// SPDX-License-Identifier: AGPL-3.0-only
package ev.homeroutes;

import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.ServiceConnection;
import android.net.LocalSocket;
import android.net.LocalSocketAddress;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.IBinder;
import android.os.Looper;
import android.os.SystemClock;
import java.io.IOException;

/** Optional outbound MapHost binding inside the existing DiPO or GPM process. */
final class MapHostProvider {
    private static final long CHECK_MS = 750, DEADLINE_MS = 4000;
    private static volatile MapHostProvider installed;
    private final Context context;
    private final boolean aa;
    private final Handler startup;
    private volatile Handler queue;
    private Handler offers;
    private Attempt active;
    private long attemptedSession;
    private final Runnable check = this::check;
    private final Runnable start = () -> {
        if (queue == null && Bridge.candidate()) {
            queue = worker("HomeRoute-map-policy");
            signal();
        }
    };

    static void install(Context receiver, boolean aa) {
        try {
            Context app = receiver.getApplicationContext();
            if (app != null) installed = new MapHostProvider(app, aa, null, null);
        } catch (RuntimeException | LinkageError unavailable) {
            // A launcher integration is never required to warm up a receiver.
        }
    }

    static void changed() {
        MapHostProvider provider = installed;
        if (provider != null) provider.signal();
    }

    private static Handler worker(String name) {
        HandlerThread thread = new HandlerThread(name);
        thread.start();
        return new Handler(thread.getLooper());
    }

    MapHostProvider(Context context, boolean aa, Handler queue, Handler offers) {
        this.context = context;
        this.aa = aa;
        this.startup = queue == null ? new Handler(Looper.getMainLooper()) : null;
        this.queue = queue;
        this.offers = offers;
    }

    void signal() {
        Handler target = queue;
        if (target == null) {
            if (Bridge.candidate()) {
                startup.removeCallbacks(start);
                startup.post(start);
            }
        } else {
            target.removeCallbacks(check);
            target.post(check);
        }
    }

    private void check() {
        queue.removeCallbacks(check);
        long candidate = candidateSession();
        if (active != null) {
            if (candidate != active.session || !allowed(active.home,active.session)) {
                active.policyLost();
            } else active.check();
        } else if (candidate != 0 && candidate != attemptedSession) {
            LiveHomePolicy.Install home = currentHome();
            if (allowed(home,candidate)) bind(home,candidate);
        }
        if (candidate != 0 && !queue.postDelayed(check, CHECK_MS) && active != null) active.close();
    }

    private long candidateSession() {
        try {
            long session = Bridge.candidateSession();
            return session != 0 && android.os.Process.myUid() == 1000 && MapHostTrust.enabled() ? session : 0;
        } catch (RuntimeException | LinkageError unavailable) { return 0; }
    }

    private LiveHomePolicy.Install currentHome() {
        try { return LiveHomePolicy.resolve(context.getPackageManager()); }
        catch (RuntimeException | LinkageError unavailable) { return null; }
    }

    private boolean allowed(LiveHomePolicy.Install home, long session) {
        try {
            return home != null && android.os.Process.myUid() == 1000 && Bridge.candidateSession() == session &&
                    MapHostTrust.allowed(context, home) && LiveProvider.foreground(context, home) &&
                    LiveProvider.safetyClear(context) && Bridge.otherFactoryIdle(aa);
        } catch (RuntimeException | LinkageError unavailable) {
            return false;
        }
    }

    private void bind(LiveHomePolicy.Install home, long session) {
        LocalSocket lock = null;
        try {
            lock = new LocalSocket(LocalSocket.SOCKET_STREAM);
            lock.bind(new LocalSocketAddress(LiveProvider.SLOT, LocalSocketAddress.Namespace.ABSTRACT));
            if (!allowed(home,session)) return;
            attemptedSession = session;
            Attempt next = new Attempt(home, session, lock);
            active = next;
            lock = null;
            Intent intent = new Intent().setComponent(MapHostTrust.COMPONENT);
            try {
                // The framework may register a dispatcher before refusing or throwing.
                next.unbindNeeded = true;
                if (!context.bindService(intent, next, Context.BIND_AUTO_CREATE)) next.close();
            } catch (RuntimeException | LinkageError unavailable) {
                next.close();
            }
        } catch (IOException | RuntimeException | LinkageError unavailable) {
            // A competing SDK connection or receiver keeps its reservation.
        } finally {
            if (lock != null) LiveProvider.release(lock);
        }
    }

    private final class Attempt implements ServiceConnection, IBinder.DeathRecipient {
        final LiveHomePolicy.Install home;
        final long session;
        final LocalSocket reservation;
        long last = SystemClock.uptimeMillis();
        boolean unbindNeeded, closing, checkingRenderer;
        IBinder service;
        volatile MapHostLink link;

        Attempt(LiveHomePolicy.Install home, long session, LocalSocket reservation) {
            this.home = home;
            this.session = session;
            this.reservation = reservation;
        }

        @Override public void onServiceConnected(ComponentName name, IBinder binder) {
            post(() -> connected(name,binder));
        }

        @Override public void onServiceDisconnected(ComponentName name) { post(this::disconnected); }

        @Override public void binderDied() { post(this::disconnected); }

        private void post(Runnable action) {
            if (queue.post(action)) return;
            MapHostLink current = link;
            if (current != null) current.coordinator.abort();
        }

        private void connected(ComponentName name, IBinder binder) {
            if (active != this || closing) return;
            ComponentName expected = MapHostTrust.COMPONENT;
            if (link != null || binder == null || name == null ||
                    !expected.getPackageName().equals(name.getPackageName()) ||
                    !expected.getClassName().equals(name.getClassName())) {
                close();
                return;
            }
            if (!allowed(home,session)) {
                policyLost();
                return;
            }
            try {
                binder.linkToDeath(this, 0);
                service = binder;
                if (offers == null) offers = worker("HomeRoute-map-offer");
                link = new MapHostLink(queue, offers, binder, home.uid,
                        () -> allowed(home,session), this::rearm, this::finish);
                if (!link.coordinator.registerLocal(aa, queue)) close();
            } catch (android.os.RemoteException | RuntimeException | LinkageError unavailable) {
                close();
            }
        }

        private void disconnected() {
            if (active != this) return;
            policyLost();
        }

        private void rearm() {
            if (active == this && attemptedSession == session) attemptedSession = 0;
        }

        private void policyLost() {
            rearm();
            close();
        }

        void check() {
            if (closing) return;
            long now = SystemClock.uptimeMillis();
            if (now - last >= DEADLINE_MS || (link != null && link.offerExpired(now,DEADLINE_MS))) {
                close();
                return;
            }
            if (link == null || checkingRenderer) return;
            link.coordinator.refresh();
            checkingRenderer = true;
            if (!Bridge.checkRenderer(() -> post(() -> {
                checkingRenderer = false;
                last = SystemClock.uptimeMillis();
            }))) close();
        }

        void close() {
            if (closing) return;
            closing = true;
            if (link == null) finish();
            else link.close();
        }

        private void finish() {
            if (active != this) return;
            closing = true;
            try {
                if (service != null) {
                    try { service.unlinkToDeath(this,0); }
                    catch (RuntimeException alreadyGone) { /* Still unbind the connection below. */ }
                }
                if (unbindNeeded) context.unbindService(this);
            } catch (RuntimeException unavailable) {
                // The revoked sink remains inert even if AMS already removed the connection.
            } finally {
                LiveProvider.release(reservation);
                active = null;
            }
        }
    }
}
