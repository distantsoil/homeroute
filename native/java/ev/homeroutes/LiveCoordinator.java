// Copyright 2026 distantsoil
// SPDX-License-Identifier: AGPL-3.0-only
package ev.homeroutes;

import android.os.Handler;
import android.view.Surface;

/**
 * One coordinator for an authenticated Home connection, never one authority per receiver.
 * All callbacks, policy changes and requests run on the same non-GL handler. No app discovery
 * or service publication here. A remote output must use an independently authenticated channel.
 */
final class LiveCoordinator {
    interface Policy { boolean allowed(); }
    interface Host {
        boolean offer(Ticket ticket);
        void visible(Ticket ticket);
        void hide(Ticket ticket);
        void drained();
    }

    private final Policy policy;
    private final Host host;
    private final Source car = new Source(false), aa = new Source(true);
    private Ticket current;
    private long sequence;
    private boolean closed;
    private volatile boolean aborted;

    LiveCoordinator(Policy policy, Host host) {
        this.policy = policy;
        this.host = host;
    }

    Bridge.LiveListener register(boolean androidAuto, Bridge.LiveOutput output) {
        Source source = androidAuto ? aa : car;
        if (closed || output == null || source.output != null) throw new IllegalStateException();
        source.output = output;
        if (aborted) output.close();
        return source;
    }

    boolean registerLocal(boolean androidAuto, Handler callbacks) {
        Source source = androidAuto ? aa : car;
        if (closed || source.output != null) return false;
        source.output = Bridge.openLiveReceiver(callbacks, source);
        if (aborted && source.output != null) source.output.close();
        return !aborted && source.output != null;
    }

    private boolean allowed() {
        if (closed || aborted) return false;
        try { return policy.allowed(); }
        catch (RuntimeException unavailable) { return false; }
    }

    // Call on every trusted policy edge, including camera takeover, owner loss and revocation.
    void refresh() {
        Source best = !allowed() ? null : car.ready() ? car : aa.ready() ? aa : null;
        if (current != null) {
            if (current.retiring) return;
            if (current.source == best && current.matches()) return;
            invalidate();
            if (current != null) return; // Wait for actual graphics teardown.
        }
        if (best == null || closed) return;
        current = new Ticket(best, ++sequence);
        if (!host.offer(current)) close();
    }

    private void invalidate() {
        Ticket old = current;
        if (old == null || old.retiring) return;
        old.retiring = true;
        if (!old.attached) current = null;
        if (old.attached) old.source.output.revoke(old.session, old.grant);
        host.hide(old);
    }

    void close() {
        if (closed) return;
        closed = true;
        invalidate();
        if (car.output != null) car.output.close();
        if (aa.output != null) aa.output.close();
        if (current == null) host.drained();
    }

    // The handler is gone. Cut off both thread-safe outputs and quarantine the slot.
    void abort() {
        aborted = true;
        if (car.output != null) car.output.close();
        if (aa.output != null) aa.output.close();
    }

    /** A single-use object identity binds a fresh surface to one format, source and session. */
    final class Ticket {
        final boolean androidAuto;
        final int width, height;
        private final Source source;
        private final long session, grant;
        private boolean attached, retiring, shown;

        private Ticket(Source source, long grant) {
            this.source = source;
            this.grant = grant;
            session = source.session;
            androidAuto = source.androidAuto;
            width = source.width;
            height = source.height;
        }

        private boolean matches() {
            return session == source.session && width == source.width && height == source.height;
        }

        // Only true transfers ownership of the wrapper to the receiver.
        boolean attach(Surface surface, int w, int h) {
            if (this != current || retiring || attached || surface == null ||
                    w < 1 || h < 1 || w > 1920 || h > 1080) return false;
            if (!allowed()) { invalidate(); return false; }
            if (source.output.attach(session, grant, surface, w, h)) {
                attached = true;
                return true;
            }
            source.failed = session;
            refresh();
            return false;
        }

        boolean presented() { return shown && !retiring && current == this; }

        void detach() {
            if (this == current) invalidate();
        }
    }

    private final class Source implements Bridge.LiveListener {
        final boolean androidAuto;
        volatile Bridge.LiveOutput output;
        long session, failed;
        int width, height;

        Source(boolean androidAuto) { this.androidAuto = androidAuto; }

        boolean ready() { return output != null && width > 0 && width <= 1920 && height > 0 && height <= 1080 && session > failed; }

        public void onPictureReady(long token, boolean aaSource, int w, int h) {
            if (closed || aaSource != androidAuto || token <= 0 || token < session) return;
            session = token;
            width = w;
            height = h;
            refresh();
        }

        public void onPictureUnavailable(long token, boolean aaSource) {
            if (closed || aaSource != androidAuto || token < session) return;
            session = token;
            width = height = 0;
            refresh();
        }

        private boolean owns(long token, long grant) {
            return current != null && current.source == this && current.attached &&
                    current.session == token && current.grant == grant;
        }

        public void onPresented(long token, long grant) {
            if (!owns(token, grant) || current.retiring || current.shown) return;
            if (!allowed()) { invalidate(); return; }
            current.shown = true;
            host.visible(current);
        }

        public void onRetired(long token, long grant) {
            if (!owns(token, grant)) return;
            Ticket old = current;
            current = null;
            if (closed) { host.drained(); return; }
            if (!old.retiring) {
                failed = token;
                host.hide(old);
            }
            refresh();
        }
    }
}
