// Copyright 2026 distantsoil
// SPDX-License-Identifier: Apache-2.0
package ev.homeroute.sdk;

import static ev.homeroute.sdk.HomeRouteState.Availability.*;
import static ev.homeroute.sdk.HomeRouteState.Reason.*;
import static ev.homeroute.sdk.HomeRouteState.Source.*;

/** State for one map slot, confined to the view's UI thread. */
final class MapSession {
    static final int SOURCE_WIDTH = 832;
    static final int SOURCE_HEIGHT = 720;

    private enum Mode { OFF, LOCAL, REMOTE, LIVE }
    private Mode mode = Mode.OFF;
    private boolean pageActive;
    private boolean hostVisible;
    private int width;
    private int height;
    private long generation;
    private Picture picture;
    private HomeRouteState state = unavailable(SIMULATION_DISABLED);
    private HomeRouteState.Listener listener;

    void setListener(HomeRouteState.Listener next) {
        if (listener == next) return;
        listener = next;
        if (next != null) next.onStateChanged(state);
    }

    void setSimulationEnabled(boolean enabled) {
        Mode next = enabled ? Mode.LOCAL : Mode.OFF;
        if (next == mode) return;
        mode = next;
        update();
    }

    void connectSimulator() {
        if (remote() && picture != null) return;
        mode = Mode.REMOTE;
        update();
    }

    void connectLive() {
        mode = Mode.LIVE;
        update();
    }

    boolean live() { return mode == Mode.LIVE; }

    boolean canOfferLive() {
        return live() && pageActive && hostVisible && picture == null && width > 0 && height > 0;
    }

    // Only a new, authenticated offer can supply a picture after any eligibility change.
    boolean offerLive(boolean androidAuto, int w, int h) {
        if (!canOfferLive() || w <= 0 || w > 1920 || h <= 0 || h > 1080) return false;
        ++generation;
        fit(w, h);
        publish(new HomeRouteState(WAITING, androidAuto ? ANDROID_AUTO : CARPLAY,
                AWAITING_LIVE_FRAME, w, h, false));
        return true;
    }

    boolean remote() { return mode == Mode.REMOTE; }

    void remoteFailure(long target, HomeRouteState.Reason reason) {
        if ((!remote() && !live()) || target != generation || picture == null) return;
        ++generation;
        picture = null;
        publish(unavailable(reason));
    }

    void setPageActive(boolean active) {
        if (pageActive == active) return;
        pageActive = active;
        update();
    }

    void setHostVisible(boolean visible) {
        if (hostVisible == visible) return;
        hostVisible = visible;
        update();
    }

    void setBounds(int width, int height) {
        if (this.width == width && this.height == height) return;
        this.width = width;
        this.height = height;
        update();
    }

    Picture picture() {
        return picture;
    }

    long generation() {
        return generation;
    }

    void markPresented(long drawnGeneration) {
        if (drawnGeneration != generation || picture == null || state.availability == VISIBLE) return;
        HomeRouteState.Reason reason = live() ? LIVE_PICTURE : remote() ? REMOTE_PICTURE : SIMULATED_PICTURE;
        publish(new HomeRouteState(VISIBLE, state.source, reason, state.pictureWidth, state.pictureHeight, false));
    }

    private void update() {
        ++generation;
        picture = null;
        if (mode == Mode.LIVE) {
            publish(unavailable(LIVE_UNAVAILABLE));
        } else if (mode == Mode.OFF) {
            publish(unavailable(SIMULATION_DISABLED));
        } else if (!pageActive) {
            publish(unavailable(PAGE_INACTIVE));
        } else if (!hostVisible) {
            publish(unavailable(HOST_HIDDEN));
        } else if (width <= 0 || height <= 0) {
            publish(unavailable(EMPTY_BOUNDS));
        } else {
            fit(SOURCE_WIDTH, SOURCE_HEIGHT);
            publish(new HomeRouteState(WAITING, remote() ? REMOTE_SIMULATION : SIMULATION,
                    remote() ? AWAITING_PRODUCER : AWAITING_DRAW, SOURCE_WIDTH, SOURCE_HEIGHT, false));
        }
    }

    private void fit(int w, int h) {
        double scale = Math.min((double) width / w, (double) height / h);
        int fittedWidth = Math.max(1, (int) Math.round(w * scale));
        int fittedHeight = Math.max(1, (int) Math.round(h * scale));
        picture = new Picture((width - fittedWidth) / 2, (height - fittedHeight) / 2, fittedWidth, fittedHeight);
    }

    private void publish(HomeRouteState next) {
        if (state.reason == next.reason && state.source == next.source &&
                state.pictureWidth == next.pictureWidth && state.pictureHeight == next.pictureHeight) return;
        state = next;
        if (listener != null) listener.onStateChanged(next);
    }

    private static HomeRouteState unavailable(HomeRouteState.Reason reason) {
        return new HomeRouteState(UNAVAILABLE, NONE, reason, 0, 0, false);
    }

    static final class Picture {
        final int left;
        final int top;
        final int width;
        final int height;

        Picture(int left, int top, int width, int height) {
            this.left = left;
            this.top = top;
            this.width = width;
            this.height = height;
        }
    }
}
