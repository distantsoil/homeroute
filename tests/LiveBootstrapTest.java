// Copyright 2026 distantsoil
// SPDX-License-Identifier: AGPL-3.0-only
package ev.homeroutes;

import android.content.Context;
import android.net.LocalSocket;
import android.os.AsyncTask;
import android.os.Handler;
import android.os.Looper;
import android.view.TextureView;
import ev.homeroute.sdk.HomeRouteState;
import ev.homeroute.sdk.HomeRouteView;
import java.lang.reflect.Field;

/** Drive the public SDK entry through production discovery, registration and rechecks. */
public final class LiveBootstrapTest {
    static HomeRouteState state;

    static void set(String name, Object value) throws Exception {
        Field field = Bridge.class.getDeclaredField(name);
        field.setAccessible(true);
        field.set(null,value);
    }

    public static void main(String[] args) throws Exception {
        boolean aa = args[0].equals("aa");
        Context.target = aa ? Context.AA : Context.CAR;
        Context context = new Context();
        Handler ui = new Handler(Looper.getMainLooper());
        AsyncTask.caller = 10123;
        set("video",new Video());
        set("androidAuto",aa);
        set("loaded",true);
        set("rendererInitialized",true);
        set("sessionOpen",true);
        set("session",1L);
        LiveProvider.install(new Context(), aa);
        HomeRouteView view = new HomeRouteView(context);
        view.setListener(next -> state = next);
        view.setPageActive(true);
        view.layout(480,480);
        view.attach();
        view.focus(true);
        view.connectLive();
        ui.runAll();
        assert Video.target == null;
        Bridge.livePictureLatched(1,832,720);
        Context.pm.shared = true;
        ui.runDelayed();
        assert Video.target == null && LocalSocket.held == null;
        Context.pm.shared = false;
        Context.pm.system = false;
        view.connectLive();
        ui.runAll();
        assert Video.target == null;
        Context.pm.system = true;
        view.connectLive();
        ui.runAll();
        assert Video.target != null && LocalSocket.held != null : "live bootstrap did not attach";
        TextureView.latest.update();
        assert state.reason == HomeRouteState.Reason.LIVE_PICTURE;
        assert state.source == (aa ? HomeRouteState.Source.ANDROID_AUTO : HomeRouteState.Source.CARPLAY);
        Context.keyguard.locked = true;
        ui.runDelayed();
        assert Video.target == null && LocalSocket.held == null;
        Context.keyguard.locked = false;
        view.connectLive();
        ui.runAll();
        assert Video.target != null;
        view.focus(false);
        ui.runAll();
        assert Video.target == null && LocalSocket.held == null;
        System.out.println("SDK discovery through receiver handoff passed: "+args[0]);
    }
}
