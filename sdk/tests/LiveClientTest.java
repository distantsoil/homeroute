// Copyright 2026 distantsoil
// SPDX-License-Identifier: Apache-2.0
package ev.homeroute.sdk;

import android.content.Context;
import android.os.IBinder;
import android.view.TextureView;
import static ev.homeroute.sdk.HomeRouteState.Reason.*;

/** Host-side driver for the package-private client. */
public final class LiveClientTest {
    private final HomeRouteView map = new HomeRouteView(new Context());
    private HomeRouteState state;
    public IBinder owner;

    public LiveClientTest() {
        map.setListener(next -> state = next);
        map.setPageActive(true);
        map.layout(480, 480);
        map.attach();
        map.focus(true);
        map.connectLive();
        hidden();
        rebind();
    }

    public void rebind() {
        owner = new LiveChannel(map, uid -> uid == 1000, 500); // Fixture stands in for authenticated firmware.
    }

    public void loseFocus() { map.focus(false); hidden(); }
    public void textureUpdated() { TextureView.latest.update(); }
    public void lost() {
        assert state.reason == PRODUCER_LOST : state.reason;
        assert !map.draw().hasDrawing && !map.requestNavigation();
    }
    public void hidden() {
        assert state.reason == LIVE_UNAVAILABLE : state.reason;
        assert !map.draw().hasDrawing && !map.requestNavigation();
    }
    public void waiting(boolean aa) {
        assert state.reason == AWAITING_LIVE_FRAME : state.reason;
        assert state.pictureWidth == (aa ? 832 : 624);
        assert !map.draw().hasDrawing && !map.requestNavigation();
    }
    public void visible(boolean aa) {
        assert state.reason == LIVE_PICTURE : state.reason;
        assert state.source == (aa ? HomeRouteState.Source.ANDROID_AUTO : HomeRouteState.Source.CARPLAY);
        assert TextureView.latest.alpha == 1f && !state.tapEligible;
    }
}
