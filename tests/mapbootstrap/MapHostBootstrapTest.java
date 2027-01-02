// Copyright 2026 distantsoil
// SPDX-License-Identifier: AGPL-3.0-only
package ev.homeroutes;

import android.content.ComponentName;
import android.content.Context;
import android.net.LocalSocket;
import android.net.LocalSocketAddress;
import android.os.Handler;
import android.os.Looper;
import java.util.Arrays;

/** Receiver registration through explicit bind, real coordinator and queued graphics retirement. */
public final class MapHostBootstrapTest {
    public static void main(String[] args) throws Exception {
        boolean aa = args[0].equals("aa");
        LiveBootstrapTest.set("video", new Video());
        LiveBootstrapTest.set("androidAuto", aa);
        LiveBootstrapTest.set("loaded", true);
        LiveBootstrapTest.set("rendererInitialized", true);
        LiveBootstrapTest.set("sessionOpen", true);
        LiveBootstrapTest.set("session", 1L);
        Handler policy = new Handler(new Looper()), offers = new Handler(new Looper());
        Handler gl = new Handler(Looper.getMainLooper());
        MapHostProvider provider = new MapHostProvider(new Context(), aa, policy, offers);
        Bridge.livePictureLatched(1, 832, 720);
        if (args.length > 1) {
            if (args[1].equals("reconnect")) rapidReconnect(provider, policy, offers, gl);
            else if (args[1].startsWith("foreground-"))
                foregroundRecovery(provider, policy, offers, gl, args[1].equals("foreground-offer"));
            else failedBind(provider, policy, args[1]);
            return;
        }
        provider.signal(); policy.runAll();
        assert Context.mapBinds == 0;
        MapHostTrust.consent = true;

        Context.tasks.top.topActivity = new ComponentName("another", "Main");
        provider.signal(); policy.runAll();
        assert Context.mapBinds == 0 : "Background Home got bound";
        Context.tasks.top.topActivity = new ComponentName("home", "Main");
        LocalSocket sdk = new LocalSocket(LocalSocket.SOCKET_STREAM);
        sdk.bind(new LocalSocketAddress(LiveProvider.SLOT, LocalSocketAddress.Namespace.ABSTRACT));
        provider.signal(); policy.runAll();
        assert Context.mapBinds == 0 : "MapHost bypassed SDK reservation";
        sdk.close();

        provider.signal(); policy.runAll();
        assert Context.mapBinds == 1;
        assert Context.mapComponent.getPackageName().equals("dev.ccnc.home");
        assert Context.mapComponent.getClassName().equals("dev.ccnc.home.MapHost");
        MapHostLinkTest.Home home = new MapHostLinkTest.Home();
        home.early = true;
        Context.mapConnection.onServiceConnected(Context.mapComponent, home);
        policy.runAll();
        assert home.sink == null : "Service connect performed synchronous offer on policy queue";
        offers.runAll(); policy.runAll(); gl.runAll(); policy.runAll();
        assert home.events.equals(Arrays.asList("1:0","1:1")) && Video.target != null;

        MapHostTrust.consent = false;
        provider.signal(); policy.runAll();
        assert home.events.equals(Arrays.asList("1:0","1:1","1:2"));
        assert LocalSocket.held != null && Context.mapConnection != null : "Slot released before graphics";
        gl.runAll(); policy.runAll();
        assert Video.target == null && LocalSocket.held == null && Context.mapConnection == null;

        MapHostTrust.consent = true;
        provider.signal(); policy.runAll();
        assert Context.mapBinds == 2;
        MapHostLinkTest.Home replacement = new MapHostLinkTest.Home();
        replacement.early = true;
        Context.mapConnection.onServiceConnected(Context.mapComponent, replacement);
        policy.runAll(); offers.runAll(); policy.runAll(); gl.runAll(); policy.runAll();
        assert Video.target != null;
        Context.mapConnection.onServiceDisconnected(Context.mapComponent);
        policy.runAll();
        assert LocalSocket.held != null && Video.target != null : "Service death skipped GL drain";
        gl.runAll(); policy.runAll();
        assert Context.mapConnection == null && LocalSocket.held == null;
        provider.signal(); policy.runAll();
        assert Context.mapBinds == 3 : "Service loss did not re-arm a fresh connection";
        System.out.println("MapHost explicit binding and teardown passed: "+args[0]);
    }

    private static void rapidReconnect(MapHostProvider provider, Handler policy, Handler offers, Handler gl)
            throws Exception {
        MapHostTrust.consent = true;
        provider.signal(); policy.runAll();
        MapHostLinkTest.Home refused = new MapHostLinkTest.Home();
        refused.version = 0;
        Context.mapConnection.onServiceConnected(Context.mapComponent, refused);
        policy.runAll(); offers.runAll(); policy.runAll();
        assert Context.mapBinds == 1 && Context.mapConnection == null;
        provider.signal(); policy.runAll();
        assert Context.mapBinds == 1 : "Same refused projection session retried";

        switchSession(provider, 1, 2);
        policy.runAll();
        assert Context.mapBinds == 2 : "A coalesced reconnect inherited the prior offer refusal";
        MapHostLinkTest.Home home = new MapHostLinkTest.Home();
        home.early = true;
        Context.mapConnection.onServiceConnected(Context.mapComponent, home);
        policy.runAll(); offers.runAll(); policy.runAll(); gl.runAll(); policy.runAll();
        assert Video.target != null;
        switchSession(provider, 2, 3);
        policy.runAll();
        assert home.events.equals(Arrays.asList("1:0","1:1","1:2")) &&
                LocalSocket.held != null && Context.mapBinds == 2;
        gl.runAll(); policy.runAll();
        provider.signal(); policy.runAll();
        assert Context.mapBinds == 3 && Video.target == null : "New session reused the active offer";
    }

    private static void switchSession(MapHostProvider provider, long old, long next) throws Exception {
        Bridge.livePictureUnavailable(old);
        provider.signal();
        LiveBootstrapTest.set("session", next);
        Bridge.livePictureLatched(next, 832, 720);
        provider.signal();
    }

    private static void failedBind(MapHostProvider provider, Handler policy, String failure) {
        MapHostTrust.consent = true;
        Context.bindRefuses = failure.equals("refuses");
        Context.bindDenies = failure.equals("denies");
        provider.signal(); policy.runAll();
        assert Context.mapBinds == 1 && Context.mapUnbinds == 1 && Context.mapConnection == null &&
                LocalSocket.held == null : "Bind failure leaked the dispatcher or reservation";
        provider.signal(); policy.runAll();
        assert Context.mapBinds == 1 : "Same failed bind retried";
    }

    private static void foregroundRecovery(MapHostProvider provider, Handler policy, Handler offers,
                                           Handler gl, boolean beforeOffer) {
        MapHostTrust.consent = true;
        provider.signal(); policy.runAll();
        MapHostLinkTest.Home aborted = new MapHostLinkTest.Home();
        if (beforeOffer) {
            Context.mapConnection.onServiceConnected(Context.mapComponent, aborted);
            policy.runAll();
        }
        Context.tasks.top.topActivity = new ComponentName("another", "Main");
        if (beforeOffer) {
            offers.runAll();
            // Home can already be back when the policy queue receives the worker's result.
            Context.tasks.top.topActivity = new ComponentName("home", "Main");
        } else {
            Context.mapConnection.onServiceConnected(Context.mapComponent, aborted);
        }
        policy.runAll();
        assert aborted.sink == null && Context.mapConnection == null && LocalSocket.held == null;

        Context.tasks.top.topActivity = new ComponentName("home", "Main");
        provider.signal(); policy.runAll();
        assert Context.mapBinds == 2 : "Foreground interruption suppressed a new attempt";
        MapHostLinkTest.Home resumed = new MapHostLinkTest.Home();
        resumed.early = true;
        Context.mapConnection.onServiceConnected(Context.mapComponent, resumed);
        policy.runAll(); offers.runAll(); policy.runAll(); gl.runAll(); policy.runAll();
        assert resumed.events.equals(Arrays.asList("1:0","1:1")) && Video.target != null;
    }
}
