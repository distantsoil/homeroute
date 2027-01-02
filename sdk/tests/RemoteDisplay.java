// Copyright 2026 distantsoil
// SPDX-License-Identifier: Apache-2.0
package ev.homeroute.sdk;

/** Drives stale Android callbacks independently of the current view generation. */
final class RemoteDisplay {
    interface Listener {
        void frame();
        void failed(HomeRouteState.Reason reason);
    }
    static RemoteDisplay latest;
    final Listener listener;
    boolean closed;
    RemoteDisplay(HomeRouteView view, MapSession.Picture picture, long generation, android.os.IBinder sink, Listener listener) {
        this.listener = listener;
    }
    void start() { latest = this; }
    void swapped() {}
    void close() { closed = true; }
}

/** No provider is registered in the standalone view tests. */
final class LiveChannel { void close() {} }

final class LiveDiscovery {
    LiveDiscovery(HomeRouteView view) {}
    void start() {}
    void stop() {}
}
