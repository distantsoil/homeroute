// Copyright 2026 distantsoil
// SPDX-License-Identifier: AGPL-3.0-only
package ev.homeroutes;

import android.os.Binder;
import android.os.Handler;
import android.os.Looper;
import android.os.IBinder;
import android.os.Parcel;
import android.os.RemoteException;
import ev.homeroute.sdk.LiveClientTest;
import ev.homeroutes.LiveHomePolicy.Install;

/** Wire compatibility with the actual SDK, using a manually drained fake Android queue. */
public final class LiveHandoffTest {
    static final Handler queue = new Handler(Looper.getMainLooper());
    static final int HOME = 10123;
    static boolean safe = true, dropCallbacks;

    static final Install approved = new Install(HOME, "home", "Main", new byte[]{7}, 1);
    static Install installed = approved;

    static LiveHomePolicy policy() {
        return new LiveHomePolicy(approved, () -> installed, new LiveHomePolicy.Evidence() {
            public boolean consentCurrent() { return true; }
            public boolean peersAuthenticated() { return true; }
            public boolean foregroundHome() { return true; }
            public boolean safetyClear() { return safe; }
            public boolean factoryExcluded() { return true; }
        });
    }

    // Model the producer's identity on callbacks separately from the launcher's reply.
    static LiveHandoff open(LiveClientTest client) {
        IBinder owner = client.owner;
        IBinder endpoint = new Binder() {
            @Override protected boolean onTransact(int code, Parcel data, Parcel reply, int flags)
                    throws RemoteException {
                if (dropCallbacks) return true; // accepted one-way send, no delivery
                int prior = callingUid;
                callingUid = 1000;
                try { return owner.transact(code, data, reply, flags); }
                finally { callingUid = prior; }
            }
        };
        return LiveHandoff.open(queue, endpoint, policy(), 500);
    }

    static void admission() {
        Binder.callingUid = HOME;
        LiveClientTest first = new LiveClientTest(), next = new LiveClientTest();
        LiveHandoff link = open(first);
        assert link != null && open(next) == null : "two concurrent Home connections";
        LiveCoordinatorTest.Output aa = new LiveCoordinatorTest.Output();
        Bridge.LiveListener auto = link.coordinator.register(true, aa);
        auto.onPictureReady(5, true, 832, 720);
        queue.runAll();
        assert aa.surface != null;
        link.binderDied();
        queue.runAll();
        assert aa.revokes == 1 && open(next) == null : "reused slot before teardown";
        aa.retire(auto);
        assert open(next) != null;
        next.loseFocus();
        queue.runAll();
        LiveClientTest idle = new LiveClientTest();
        assert open(idle) != null : "focus lost before handshake retained connection";
        queue.runAll();
        idle.loseFocus();
        queue.runAll();
        LiveClientTest switching = new LiveClientTest();
        LiveHandoff prior = open(switching);
        LiveCoordinatorTest.Output out = new LiveCoordinatorTest.Output();
        Bridge.LiveListener old = prior.coordinator.register(true, out);
        Bridge.LiveListener replacement = prior.coordinator.register(false, new LiveCoordinatorTest.Output());
        old.onPictureReady(6, true, 832, 720);
        queue.runAll();
        replacement.onPictureReady(7, false, 624, 540);
        queue.runAll();
        switching.loseFocus();
        out.retire(old); // An offer is in flight while the SDK withdraws the old owner.
        queue.runAll();
        switching.hidden();
        LiveHandoff finalLink = open(new LiveClientTest());
        assert finalLink != null : "focus lost before first offer retained connection";
        finalLink.close();
        queue.runAll();
    }

    static void lostHandshake() {
        Binder.callingUid = HOME;
        dropCallbacks = true;
        LiveClientTest idle = new LiveClientTest();
        LiveHandoff link = open(idle);
        LiveCoordinatorTest.Output car = new LiveCoordinatorTest.Output();
        link.coordinator.register(false, car).onPictureReady(1, false, 624, 540);
        queue.runAll();
        assert car.surface == null;
        queue.runDelayed();
        assert car.closed : "unacknowledged connection retained its owner";
        idle.hidden();
        dropCallbacks = false;
        idle.rebind(); // A retained channel on this same live view would reject the new owner.
        LiveHandoff retry = open(idle);
        assert retry != null;
        LiveCoordinatorTest.Output fresh = new LiveCoordinatorTest.Output();
        Bridge.LiveListener ready = retry.coordinator.register(false, fresh);
        ready.onPictureReady(2, false, 624, 540);
        queue.runAll();
        assert fresh.surface != null;
        idle.waiting(false);
        retry.close();
        fresh.retire(ready);
        queue.runAll();
    }

    static void lostCallbacks() {
        Binder.callingUid = HOME;
        LiveClientTest client = new LiveClientTest();
        LiveHandoff link = open(client);
        LiveCoordinatorTest.Output car = new LiveCoordinatorTest.Output();
        Bridge.LiveListener cp = link.coordinator.register(false, car);
        cp.onPictureReady(7, false, 624, 540);
        queue.runAll();
        cp.onPresented(7, car.grant);
        queue.runAll();
        client.textureUpdated();
        client.visible(false);
        link.renew();
        queue.runAll();
        client.visible(false);
        dropCallbacks = true;
        link.close();
        queue.runAll();
        client.visible(false);
        queue.runDelayed();
        client.hidden();
        car.retire(cp);
        dropCallbacks = false;
    }

    static void rejectedQueue() {
        Binder.callingUid = HOME;
        LiveClientTest client = new LiveClientTest();
        LiveHandoff link = open(client);
        LiveCoordinatorTest.Output car = new LiveCoordinatorTest.Output();
        Bridge.LiveListener cp = link.coordinator.register(false, car);
        cp.onPictureReady(9, false, 624, 540);
        queue.runAll();
        assert car.surface != null;
        queue.rejecting = true;
        link.binderDied();
        assert car.closed;
        queue.rejecting = false;
        assert open(new LiveClientTest()) == null : "dead handler allowed reuse";
    }

    public static void main(String[] args) throws Exception {
        LiveClientTest client = new LiveClientTest();
        assert open(client) == null;
        Binder.callingUid = HOME;
        for (Install replacement : new Install[]{null,
                new Install(HOME, "other", "Main", new byte[]{7}, 1),
                new Install(HOME, "home", "Other", new byte[]{7}, 1),
                new Install(HOME + 1, "home", "Main", new byte[]{7}, 1),
                new Install(HOME, "home", "Main", new byte[]{8}, 1),
                new Install(HOME, "home", "Main", new byte[]{7}, 2)}) {
            LiveHomePolicy check = policy();
            assert check.allowed();
            installed = replacement;
            assert !check.allowed();
            installed = approved;
            assert !check.allowed() : "expired approval recovered";
        }
        safe = false;
        assert open(client) == null;
        safe = true;
        LiveHandoff link = open(client);
        Binder.callingUid = 1000;
        LiveCoordinatorTest.Output car = new LiveCoordinatorTest.Output();
        LiveCoordinatorTest.Output aa = new LiveCoordinatorTest.Output();
        Bridge.LiveListener cp = link.coordinator.register(false, car);
        Bridge.LiveListener auto = link.coordinator.register(true, aa);
        auto.onPictureReady(2, true, 832, 720);
        Binder.callingUid = HOME;
        queue.runAll();
        assert aa.surface != null;
        client.waiting(true);
        client.textureUpdated();
        client.waiting(true);
        Binder.callingUid = 1000;
        auto.onPresented(2, aa.grant);
        queue.runAll();
        client.visible(true);
        cp.onPictureReady(4, false, 624, 540);
        queue.runAll();
        client.hidden();
        assert aa.revokes == 1 && car.surface == null;
        aa.retire(auto);
        Binder.callingUid = HOME;
        queue.runAll();
        assert car.surface != null;
        Binder.callingUid = 1000;
        cp.onPresented(4, car.grant);
        queue.runAll();
        client.waiting(false);
        client.textureUpdated();
        client.visible(false);
        safe = false;
        link.coordinator.refresh();
        queue.runAll();
        assert car.revokes == 1;
        client.hidden();
        car.retire(cp);
        safe = true;
        link.coordinator.refresh();
        Binder.callingUid = HOME + 1;
        queue.runAll();
        assert car.surface == null : "accepted surface from wrong UID";
        Binder.callingUid = 1000;
        link.close();
        queue.runAll();
        client.lost();
        admission();
        lostHandshake();
        lostCallbacks();
        rejectedQueue();
    }
}
