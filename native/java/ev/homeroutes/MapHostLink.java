// Copyright 2026 distantsoil
// SPDX-License-Identifier: AGPL-3.0-only
package ev.homeroutes;

import android.os.Binder;
import android.os.Handler;
import android.os.IBinder;
import android.os.Parcel;
import android.os.RemoteException;
import android.os.SystemClock;
import android.view.Surface;

/** Translates a verified MapHost v1 connection into the common live coordinator. */
final class MapHostLink implements LiveCoordinator.Host {
    private static final String HOST = "dev.ccnc.home.IMapHost";
    private static final String SINK = "dev.ccnc.home.IMapSink";
    private static final String OWNER = "dev.ccnc.home.IMapOwner";
    private static final int V1 = 1, OFFER = 1, ATTACH = 1, DETACH = 2, STATE = 1;
    private static final int WAITING = 0, VISIBLE = 1, HIDDEN = 2, BUSY = 3, DENIED = 4, FAILED = 5;
    private static final int WIDTH = 832, HEIGHT = 720;
    private enum OfferResult { ACCEPTED, REFUSED, INELIGIBLE }

    private final Handler queue, offers;
    private final IBinder host;
    private final int uid;
    private final LiveCoordinator.Policy policy;
    private final Runnable rearm, release;
    final LiveCoordinator coordinator;
    private Sink current;
    private int lastGeneration;
    private volatile boolean closed;
    private boolean coordinatorDrained, offerPending;
    private long offerStart;

    MapHostLink(Handler queue, Handler offers, IBinder host, int uid,
                LiveCoordinator.Policy policy, Runnable rearm, Runnable release) {
        this.queue = queue;
        this.offers = offers;
        this.host = host;
        this.uid = uid;
        this.policy = policy;
        this.rearm = rearm;
        this.release = release;
        coordinator = new LiveCoordinator(this::allowed, this);
    }

    private boolean allowed() {
        return !closed && host.isBinderAlive() && policy.allowed();
    }

    boolean offerExpired(long now, long timeout) {
        return offerPending && now - offerStart >= timeout;
    }

    private boolean post(Runnable action) {
        if (queue.post(action)) return true;
        coordinator.abort();
        return false;
    }

    void close() {
        if (closed) return;
        closed = true;
        coordinator.close();
    }

    private void policyLost() {
        rearm.run();
        close();
    }

    @Override public boolean offer(LiveCoordinator.Ticket ticket) {
        if (closed || offerPending) { close(); return false; }
        Sink next = new Sink(ticket);
        current = next;
        offerPending = true;
        offerStart = SystemClock.uptimeMillis();
        if (offers.post(() -> {
            OfferResult result = negotiate(next);
            post(() -> finishOffer(next, result));
        })) return true;
        offerPending = false;
        close();
        return false;
    }

    private OfferResult negotiate(Sink next) {
        Parcel data = Parcel.obtain(), reply = Parcel.obtain();
        try {
            if (!allowed()) return OfferResult.INELIGIBLE;
            data.writeInterfaceToken(HOST);
            data.writeInt(V1);
            data.writeStrongBinder(next);
            return host.transact(OFFER, data, reply, 0) && acceptsOffer(reply)
                    ? OfferResult.ACCEPTED : OfferResult.REFUSED;
        } catch (RemoteException | RuntimeException unavailable) {
            return OfferResult.REFUSED;
        } finally {
            data.recycle();
            reply.recycle();
        }
    }

    private static boolean acceptsOffer(Parcel reply) {
        int bytes = reply.dataAvail();
        // The published contract uses one int. ccNC writes a no-exception int before the version.
        if (bytes == 4) return reply.readInt() == V1;
        return bytes == 8 && reply.readInt() == 0 && reply.readInt() == V1;
    }

    private void finishOffer(Sink sink, OfferResult result) {
        offerPending = false;
        if (!closed) {
            if (result == OfferResult.REFUSED || current != sink) close();
            else if (result == OfferResult.INELIGIBLE || !allowed()) policyLost();
            else {
                sink.accepted = true;
                Attachment early = sink.takeEarly();
                if (early != null) attach(sink, early);
            }
        } else if (coordinatorDrained) release.run();
    }

    @Override public void visible(LiveCoordinator.Ticket ticket) {
        if (current != null && current.ticket == ticket && current.owner != null &&
                !state(current.owner, current.generation, VISIBLE)) close();
    }

    @Override public void hide(LiveCoordinator.Ticket ticket) {
        Sink old = current;
        if (old == null || old.ticket != ticket) return;
        current = null;
        old.clearEarly();
        if (old.owner != null) {
            boolean delivered = state(old.owner, old.generation, HIDDEN);
            try { old.owner.unlinkToDeath(old, 0); }
            catch (RuntimeException alreadyGone) { /* It cannot claim another target. */ }
            old.owner = null;
            if (!delivered) close();
        }
    }

    @Override public void drained() {
        coordinatorDrained = true;
        // An outstanding synchronous offer could still replace a new receiver's sink.
        if (!offerPending) release.run();
    }

    private static boolean state(IBinder owner, int generation, int result) {
        Parcel data = Parcel.obtain();
        try {
            data.writeInterfaceToken(OWNER);
            data.writeInt(generation);
            data.writeInt(result);
            return owner.transact(STATE, data, null, IBinder.FLAG_ONEWAY);
        } catch (RemoteException | RuntimeException unavailable) {
            return false;
        } finally {
            data.recycle();
        }
    }

    private void accept(Sink sink, Attachment attachment) {
        if (closed || current != sink || attachment.generation <= lastGeneration) {
            attachment.surface.release();
            return;
        }
        lastGeneration = attachment.generation;
        if (!sink.accepted) {
            sink.clearEarly();
            sink.early = attachment;
        } else attach(sink, attachment);
    }

    private void attach(Sink sink, Attachment attachment) {
        boolean transferred = false;
        try {
            if (!allowed()) {
                state(attachment.owner, attachment.generation, DENIED);
                policyLost();
                return;
            }
            if (attachment.width != WIDTH || attachment.height != HEIGHT ||
                    !attachment.surface.isValid() || !attachment.owner.isBinderAlive()) {
                state(attachment.owner, attachment.generation, DENIED);
                close();
                return;
            }
            if (sink.owner != null) {
                state(attachment.owner, attachment.generation, BUSY);
                sink.ticket.detach();
                return;
            }
            attachment.owner.linkToDeath(sink, 0);
            sink.owner = attachment.owner;
            sink.generation = attachment.generation;
            if (!state(sink.owner, sink.generation, WAITING)) { close(); return; }
            transferred = sink.ticket.attach(attachment.surface, WIDTH, HEIGHT);
            if (!transferred) {
                state(attachment.owner, attachment.generation, FAILED);
                close();
            }
        } catch (RemoteException | RuntimeException unavailable) {
            close();
        } finally {
            if (!transferred) attachment.surface.release();
        }
    }

    private void detach(Sink sink, IBinder owner, int generation) {
        if (current != sink || closed) return;
        if (sink.early != null && sink.early.owner == owner && sink.early.generation == generation) {
            sink.clearEarly();
        } else if (sink.owner == owner && sink.generation == generation) {
            sink.ticket.detach();
        }
    }

    private static final class Attachment {
        final IBinder owner;
        final int generation, width, height;
        final Surface surface;
        Attachment(IBinder owner, int generation, Surface surface, int width, int height) {
            this.owner = owner; this.generation = generation; this.surface = surface;
            this.width = width; this.height = height;
        }
    }

    private final class Sink extends Binder implements IBinder.DeathRecipient {
        final LiveCoordinator.Ticket ticket;
        IBinder owner;
        int generation;
        boolean accepted;
        Attachment early;

        Sink(LiveCoordinator.Ticket ticket) { this.ticket = ticket; }

        Attachment takeEarly() {
            Attachment pending = early;
            early = null;
            return pending;
        }
        void clearEarly() {
            Attachment pending = takeEarly();
            if (pending != null) pending.surface.release();
        }

        @Override public void binderDied() {
            post(() -> { if (current == this) close(); });
        }

        @Override protected boolean onTransact(int code, Parcel data, Parcel reply, int flags) {
            if (Binder.getCallingUid() != uid || (code != ATTACH && code != DETACH) ||
                    (flags & IBinder.FLAG_ONEWAY) == 0) return false;
            Surface surface = null;
            try {
                data.enforceInterface(SINK);
                IBinder sender = data.readStrongBinder();
                int serial = data.readInt();
                if (sender == null || serial <= 0) return false;
                if (code == DETACH) return post(() -> detach(this, sender, serial));
                if (data.readInt() != 1) return false;
                surface = Surface.CREATOR.createFromParcel(data);
                if (surface == null) return false;
                Attachment next = new Attachment(sender, serial, surface, data.readInt(), data.readInt());
                if (!post(() -> accept(this, next))) return false;
                surface = null;
                return true;
            } catch (RuntimeException malformed) {
                return false;
            } finally {
                if (surface != null) surface.release();
            }
        }
    }
}
