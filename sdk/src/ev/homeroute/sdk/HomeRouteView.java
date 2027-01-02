// Copyright 2026 distantsoil
// SPDX-License-Identifier: Apache-2.0
package ev.homeroute.sdk;

import android.content.Context;
import android.graphics.Canvas;
import android.os.IBinder;
import android.widget.FrameLayout;
import android.view.View;

/** One launcher map slot. Create and configure it on the UI thread. */
public final class HomeRouteView extends FrameLayout {
    static final String ORIGIN =
            "HomeRoute by distantsoil, Apache-2.0, https://github.com/distantsoil/homeroute";
    private static final long FRAME_DELAY_MS = 80;
    private final MapSession session = new MapSession();
    private final SimulatedMap simulation = new SimulatedMap();
    private final Runnable nextFrame = new Runnable() {
        @Override
        public void run() {
            framePending = false;
            if (session.picture() != null) invalidate();
        }
    };
    private RemoteDisplay display;
    private LiveChannel channel;
    private LiveDiscovery discovery;
    private IBinder liveSink;
    private long renderGeneration;
    private boolean attached;
    private boolean framePending;
    private long animationStart;

    public HomeRouteView(Context context) {
        super(context);
        setWillNotDraw(false);
        setClickable(false);
        setFocusable(false);
        setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
    }

    /** Select this slot only when its page is active and allowed to display a map. */
    public void setPageActive(boolean active) {
        long before = session.generation();
        session.setPageActive(active);
        targetChanged(before);
    }

    /** Enable a local animated sample. The default leaves the slot transparent. */
    public void setSimulationEnabled(boolean enabled) {
        long before = session.generation();
        session.setSimulationEnabled(enabled);
        targetChanged(before);
    }

    /** Select the separate, test-signed synthetic producer. Call again to retry after failure. */
    public void connectSimulator() {
        long before = session.generation();
        session.connectSimulator();
        targetChanged(before);
    }

    /** Request live output as the selected Home app. Keep fallback until a picture arrives. */
    public void connectLive() {
        long before = session.generation();
        session.connectLive();
        targetChanged(before);
    }

    boolean needsLive() { return session.canOfferLive() && channel == null; }

    // A provider must request a fresh channel after any host eligibility change.
    void bindLive(LiveChannel next) {
        if (!session.canOfferLive() || channel != null) throw new IllegalStateException();
        channel = next;
    }

    boolean acceptLive(LiveChannel sender, IBinder sink, boolean aa, int w, int h) {
        if (channel != sender || liveSink != null) return false;
        long before = session.generation();
        if (!session.offerLive(aa, w, h) || channel != sender || session.generation() != before + 1)
            return false;
        liveSink = sink;
        renderTarget();
        return true;
    }

    void presentLive(LiveChannel sender) {
        if (channel == sender && liveSink != null && display != null) display.swapped();
    }

    void endLive(LiveChannel sender) {
        if (channel == sender) connectLive();
    }

    void hideLive(LiveChannel sender) {
        if (channel != sender || liveSink == null) return;
        liveSink = null;
        session.connectLive();
        if (channel == sender) renderTarget();
    }

    /** Retire the current output and leave only the launcher's fallback. */
    public void disconnect() {
        setSimulationEnabled(false);
    }

    /** Install a listener and deliver its initial snapshot, or pass null to stop observing. */
    public void setListener(HomeRouteState.Listener listener) {
        session.setListener(listener);
    }

    /** The preview always declines navigation requests. */
    public boolean requestNavigation() {
        return false;
    }

    @Override
    protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        attached = true;
        updateHostVisibility();
    }

    @Override
    protected void onDetachedFromWindow() {
        attached = false;
        updateHostVisibility();
        super.onDetachedFromWindow();
    }

    @Override
    public void onWindowFocusChanged(boolean hasWindowFocus) {
        super.onWindowFocusChanged(hasWindowFocus);
        updateHostVisibility();
    }

    @Override
    protected void onWindowVisibilityChanged(int visibility) {
        super.onWindowVisibilityChanged(visibility);
        updateHostVisibility();
    }

    @Override
    protected void onVisibilityChanged(View changedView, int visibility) {
        super.onVisibilityChanged(changedView, visibility);
        updateHostVisibility();
    }

    @Override
    protected void onSizeChanged(int width, int height, int oldWidth, int oldHeight) {
        super.onSizeChanged(width, height, oldWidth, oldHeight);
        long before = session.generation();
        session.setBounds(width, height);
        targetChanged(before);
    }

    private void updateHostVisibility() {
        // View callbacks may run before field initialization in the Android constructor.
        if (session == null) return;
        long before = session.generation();
        session.setHostVisible(attached && hasWindowFocus() && getWindowVisibility() == VISIBLE && isShown());
        targetChanged(before);
    }

    private void targetChanged(long previousGeneration) {
        final long generation = session.generation();
        if (generation == previousGeneration || generation == renderGeneration) return;
        if (discovery != null) discovery.stop();
        discovery = null;
        if (channel != null) channel.close();
        channel = null;
        liveSink = null;
        renderTarget();
        if (needsLive()) {
            discovery = new LiveDiscovery(this);
            discovery.start();
        }
    }

    private void renderTarget() {
        final long generation = session.generation();
        renderGeneration = generation;
        if (display != null) {
            display.close();
            display = null;
        }
        removeCallbacks(nextFrame);
        framePending = false;
        if ((session.remote() || liveSink != null) && session.picture() != null) {
            display = new RemoteDisplay(this, session.picture(), generation, liveSink, new RemoteDisplay.Listener() {
                @Override public void frame() {
                    session.markPresented(generation);
                }
                @Override public void failed(HomeRouteState.Reason reason) {
                    session.remoteFailure(generation, reason);
                    targetChanged(generation);
                }
            });
            display.start();
        }
        animationStart = System.nanoTime();
        invalidate();
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        MapSession.Picture picture = session.picture();
        if (picture == null || session.remote() || session.live()) return;

        long generation = session.generation();
        int save = canvas.save();
        canvas.clipRect(picture.left, picture.top, picture.left + picture.width, picture.top + picture.height);
        canvas.translate(picture.left, picture.top);
        canvas.scale((float) picture.width / MapSession.SOURCE_WIDTH, (float) picture.height / MapSession.SOURCE_HEIGHT);
        double seconds = (System.nanoTime() - animationStart) / 1_000_000_000.0;
        simulation.draw(canvas, seconds);
        canvas.restoreToCount(save);
        session.markPresented(generation);

        // A synchronous listener can retire or replace the target during markPresented.
        if (session.generation() == generation && !framePending) {
            framePending = postDelayed(nextFrame, FRAME_DELAY_MS);
        }
    }
}
