// Copyright 2026 distantsoil
// SPDX-License-Identifier: Apache-2.0
package ev.homeroute.sdk;

/** Immutable snapshot of one map slot. Picture dimensions describe the source, in pixels. */
public final class HomeRouteState {
    public enum Availability { UNAVAILABLE, WAITING, VISIBLE }
    public enum Source { NONE, SIMULATION, REMOTE_SIMULATION, CARPLAY, ANDROID_AUTO }
    public enum Reason {
        SIMULATION_DISABLED, PAGE_INACTIVE, HOST_HIDDEN, EMPTY_BOUNDS, AWAITING_DRAW, SIMULATED_PICTURE,
        AWAITING_PRODUCER, REMOTE_PICTURE, PRODUCER_MISSING, PRODUCER_UNTRUSTED, PRODUCER_LOST,
        PRODUCER_TIMEOUT, SURFACE_UNAVAILABLE, LIVE_UNAVAILABLE, AWAITING_LIVE_FRAME, LIVE_PICTURE
    }

    /** Called with the current snapshot and subsequent changes on the Android UI thread. */
    public interface Listener {
        void onStateChanged(HomeRouteState state);
    }

    public final Availability availability;
    public final Source source;
    public final Reason reason;
    public final int pictureWidth;
    public final int pictureHeight;
    public final boolean tapEligible;

    HomeRouteState(Availability availability, Source source, Reason reason,
                   int pictureWidth, int pictureHeight, boolean tapEligible) {
        this.availability = availability;
        this.source = source;
        this.reason = reason;
        this.pictureWidth = pictureWidth;
        this.pictureHeight = pictureHeight;
        this.tapEligible = tapEligible;
    }
}
