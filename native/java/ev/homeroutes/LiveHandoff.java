// Copyright 2026 distantsoil
// SPDX-License-Identifier: AGPL-3.0-only
package ev.homeroutes;

import android.os.Binder;
import android.os.Handler;
import android.os.IBinder;
import android.os.Parcel;
import android.os.RemoteException;
import android.view.Surface;

/**
 * One already-authenticated Home connection. No service, lookup or public registration.
 * The trusted lifecycle must supply the verified, unique app UID and signal every policy edge.
 */
final class LiveHandoff extends Binder implements LiveCoordinator.Host, IBinder.DeathRecipient {
    private static final String TOKEN = "ev.homeroute.live.v1";
    private static final int OFFER = 1, PRESENTED = 2, HIDE = 3, CONNECTED = 4, CLOSED = 5, RENEW = 6;
    private static final int ATTACH = 1, DETACH = 2, ACK = 3;
    // Only in the single coordinator process. Receiver processes must not open their own links.
    private static LiveHandoff occupied;
    private final Handler queue;
    private final IBinder owner;
    private final int uid;
    final LiveCoordinator coordinator;
    private Sink active;
    private boolean closed, acknowledged;
    private Runnable release;
    private final Runnable timeout = () -> { if (!acknowledged) close(); };

    static LiveHandoff open(Handler queue, IBinder owner, LiveHomePolicy policy, long handshakeMillis) {
        return openFrom(Binder.getCallingUid(), queue, owner, policy, handshakeMillis);
    }

    // The discovery Binder captures the kernel caller before posting to the policy handler.
    static LiveHandoff openFrom(int caller, Handler queue, IBinder owner,
                                LiveHomePolicy policy, long handshakeMillis) {
        if (queue == null || owner == null || policy == null || handshakeMillis <= 0) return null;
        try {
            if (caller != policy.uid() || !policy.allowed()) return null;
            LiveHandoff link = new LiveHandoff(queue, owner, policy.uid(), policy);
            synchronized (LiveHandoff.class) {
                if (occupied != null) return null;
                owner.linkToDeath(link, 0);
                occupied = link;
            }
            if (!queue.postDelayed(link.timeout, handshakeMillis) || !link.send(CONNECTED)) {
                link.close();
                return null;
            }
            return link;
        } catch (RemoteException | RuntimeException unavailable) {
            return null;
        }
    }

    private LiveHandoff(Handler queue, IBinder owner, int uid, LiveCoordinator.Policy policy) {
        this.queue = queue;
        this.owner = owner;
        this.uid = uid;
        coordinator = new LiveCoordinator(() -> acknowledged && !closed && owner.isBinderAlive() && policy.allowed(), this);
    }

    @Override public void binderDied() { withdraw(); }

    private boolean withdraw() {
        if (queue.post(this::close)) return true;
        coordinator.abort();
        return false;
    }

    @Override protected boolean onTransact(int code, Parcel data, Parcel reply, int flags) {
        if (Binder.getCallingUid() != uid || (code != DETACH && code != ACK)) return false;
        data.enforceInterface(TOKEN);
        if (code == DETACH) return withdraw();
        if (queue.post(() -> {
            if (closed || acknowledged) return;
            acknowledged = true;
            queue.removeCallbacks(timeout);
            coordinator.refresh();
        })) return true;
        coordinator.abort();
        return false;
    }

    void whenDrained(Runnable callback) { release = callback; }
    boolean isClosed() { return closed; }

    @Override public void drained() {
        synchronized (LiveHandoff.class) {
            if (occupied != this) return;
            occupied = null;
            if (release != null) release.run();
        }
    }

    // Invoked by the trusted lifecycle after an independent producer health check.
    void renew() {
        coordinator.refresh();
        if (!closed && active != null && active.ticket.presented() && !send(RENEW)) close();
    }

    void close() {
        if (closed) return;
        closed = true;
        queue.removeCallbacks(timeout);
        coordinator.close();
        send(CLOSED);
        owner.unlinkToDeath(this, 0);
    }

    @Override public boolean offer(LiveCoordinator.Ticket ticket) {
        active = new Sink(ticket);
        if (send(OFFER)) return true;
        close();
        return false;
    }

    @Override public void visible(LiveCoordinator.Ticket ticket) {
        if (active != null && active.ticket == ticket && !send(PRESENTED)) close();
    }

    @Override public void hide(LiveCoordinator.Ticket ticket) {
        if (active == null || active.ticket != ticket) return;
        boolean delivered = send(HIDE);
        active = null;
        if (!delivered) close();
    }

    private boolean send(int code) {
        Parcel p = Parcel.obtain();
        try {
            p.writeInterfaceToken(TOKEN);
            p.writeStrongBinder(code == CONNECTED || code == CLOSED ? this : active);
            if (code == OFFER) {
                p.writeInt(active.ticket.androidAuto ? 1 : 0);
                p.writeInt(active.ticket.width);
                p.writeInt(active.ticket.height);
            }
            return owner.transact(code, p, null, IBinder.FLAG_ONEWAY);
        } catch (RemoteException | RuntimeException unavailable) {
            return false;
        } finally {
            p.recycle();
        }
    }

    // A fresh capability per ticket. Do not use caller-provided IDs to select a session.
    private final class Sink extends Binder {
        final LiveCoordinator.Ticket ticket;
        Sink(LiveCoordinator.Ticket ticket) { this.ticket = ticket; }

        @Override protected boolean onTransact(int code, Parcel data, Parcel reply, int flags) {
            if (Binder.getCallingUid() != uid || (code != ATTACH && code != DETACH)) return false;
            data.enforceInterface(TOKEN);
            if (code == DETACH) {
                if (queue.post(() -> { if (active == this) close(); })) return true;
                coordinator.abort();
                return false;
            }
            int w = data.readInt(), h = data.readInt();
            Surface surface = Surface.CREATOR.createFromParcel(data);
            if (surface == null) return false;
            boolean queued = queue.post(() -> {
                boolean transferred = false;
                try {
                    if (active == this) transferred = ticket.attach(surface, w, h);
                } finally {
                    if (!transferred) surface.release();
                }
            });
            if (!queued) { surface.release(); coordinator.abort(); }
            return queued;
        }
    }
}
