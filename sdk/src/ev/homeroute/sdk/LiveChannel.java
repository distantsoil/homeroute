// Copyright 2026 distantsoil
// SPDX-License-Identifier: Apache-2.0
package ev.homeroute.sdk;

import android.os.AsyncTask;
import android.os.Binder;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.Parcel;
import android.os.RemoteException;
import android.view.Surface;

/** Per-page callback capability. Only a trusted bootstrap can supply an authenticated Peer. */
final class LiveChannel extends Binder {
    interface Peer {
        // Must verify the provider independently. The shared system UID is insufficient.
        boolean authenticated(int actualUid);
    }
    private static final String TOKEN = "ev.homeroute.live.v1";
    private static final int OFFER = 1, PRESENTED = 2, HIDE = 3, CONNECTED = 4, CLOSED = 5, RENEW = 6;
    private static final int ATTACH = 1, DETACH = 2, ACK = 3;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private final Peer peer;
    private final long leaseMillis;
    private HomeRouteView view;
    private IBinder connection, current;
    private final Runnable expired = () -> {
        if (view != null) view.endLive(this);
    };
    private final IBinder.DeathRecipient death = () -> ui.post(() -> expired.run());

    LiveChannel(HomeRouteView view, Peer peer, long leaseMillis) {
        if (peer == null || leaseMillis <= 0) throw new IllegalArgumentException();
        this.view = view;
        this.peer = peer;
        this.leaseMillis = leaseMillis;
        view.bindLive(this);
        renew();
    }

    @Override protected boolean onTransact(int code, Parcel p, Parcel reply, int flags) {
        if (code < OFFER || code > RENEW || !peer.authenticated(Binder.getCallingUid())) return false;
        p.enforceInterface(TOKEN);
        IBinder sink = p.readStrongBinder();
        if (sink == null) return false;
        if (code == OFFER) {
            int source = p.readInt(), w = p.readInt(), h = p.readInt();
            if (source != 0 && source != 1) return false;
            return ui.post(() -> {
                if (view == null || connection == null || current != null ||
                        !view.acceptLive(this, sink, source == 1, w, h)) {
                    withdraw(sink);
                    return;
                }
                current = sink;
                renew();
            });
        }
        return ui.post(() -> control(code, sink));
    }

    private void control(int code, IBinder sink) {
        if (code == CONNECTED) {
            if (view == null || connection != null) { withdraw(sink); return; }
            try {
                sink.linkToDeath(death, 0);
                connection = sink;
                ui.removeCallbacks(expired);
                AsyncTask.SERIAL_EXECUTOR.execute(() -> {
                    try {
                        if (transact(sink, ACK, null, 0, 0)) return;
                    } catch (RemoteException | RuntimeException unavailable) { /* Fall back below. */ }
                    ui.post(() -> expired.run());
                });
            } catch (RemoteException dead) {
                expired.run();
            }
        } else if (view != null && code == CLOSED && sink == connection) {
            expired.run();
        } else if (view != null && current == sink) {
            if (code == PRESENTED) view.presentLive(this);
            if (code == RENEW) renew();
            if (code == HIDE) {
                ui.removeCallbacks(expired);
                current = null;
                view.hideLive(this);
            }
        }
    }

    // A paused map can be valid. Only independent health checks extend the lease.
    private void renew() {
        ui.removeCallbacks(expired);
        ui.postDelayed(expired, leaseMillis);
    }

    void close() {
        view = null;
        current = null;
        ui.removeCallbacks(expired);
        if (connection != null) {
            connection.unlinkToDeath(death, 0);
            withdraw(connection);
            connection = null;
        }
    }

    private static void withdraw(IBinder sink) {
        AsyncTask.SERIAL_EXECUTOR.execute(() -> {
            try { send(sink, null, 0, 0); }
            catch (RemoteException | RuntimeException gone) { /* Already hidden locally. */ }
        });
    }

    static boolean send(IBinder sink, Surface surface, int width, int height) throws RemoteException {
        return transact(sink, surface == null ? DETACH : ATTACH, surface, width, height);
    }

    private static boolean transact(IBinder sink, int code, Surface surface, int width, int height)
            throws RemoteException {
        Parcel p = Parcel.obtain();
        try {
            p.writeInterfaceToken(TOKEN);
            if (surface != null) {
                p.writeInt(width);
                p.writeInt(height);
                surface.writeToParcel(p, 0);
            }
            return sink.transact(code, p, null, IBinder.FLAG_ONEWAY);
        } finally {
            p.recycle();
        }
    }
}
