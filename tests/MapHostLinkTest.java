// Copyright 2026 distantsoil
// SPDX-License-Identifier: AGPL-3.0-only
package ev.homeroutes;

import android.os.Binder;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.Parcel;
import android.view.Surface;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.function.Consumer;

/** Jacob's MapHost v1 wire layout and ownership. No Android or vehicle IPC. */
public final class MapHostLinkTest {
    private static final int UID = 10123;
    private final Handler policy = new Handler(new Looper());
    private final Handler offers = new Handler(new Looper());
    private final Home home = new Home();
    private final Output output = new Output();
    private boolean allowed = true, drained;
    private MapHostLink link;
    private Bridge.LiveListener listener;

    public static void main(String[] args) {
        new MapHostLinkTest().handoff(false, true);
        new MapHostLinkTest().handoff(true, false);
        rejectsUnexpectedReplies();
        new MapHostLinkTest().refusalAndPendingClose(0);
        new MapHostLinkTest().refusalAndPendingClose(-1);
        new MapHostLinkTest().invalidSize();
        new MapHostLinkTest().revokedBeforeOffer();
    }

    private void start(boolean aa) {
        link = new MapHostLink(policy, offers, home, UID, () -> allowed, () -> {}, () -> drained = true);
        listener = link.coordinator.register(aa, output);
        listener.onPictureReady(1, aa, aa ? 512 : 624, aa ? 480 : 540);
        assert home.sink == null : "Synchronous offer ran on policy queue";
    }

    private void handoff(boolean aa, boolean raw) {
        start(aa);
        if (raw) home.replyShape = p -> p.writeInt(1);
        home.early = true;
        offers.runAll();
        assert output.surface == null : "Pixels before protocol acceptance";
        policy.runAll();
        assert output.surface != null && output.width == 832 && output.height == 720
                : "Expected " + (raw ? "raw" : "writeNoException-framed") + " offer reply to attach";
        assert home.events.equals(Arrays.asList("1:0"));
        listener.onPresented(1, output.grant);
        assert home.events.equals(Arrays.asList("1:0", "1:1"));
        IBinder first = home.sink;
        assert !home.attach(first, UID+1, 2);
        home.detach(first, UID, 2, home.owner);
        home.detach(first, UID, 1, new Binder());
        policy.runAll();
        assert !output.revoked : "Wrong owner or generation withdrew the grant";
        home.detach(first, UID, 1, home.owner);
        policy.runAll();
        assert output.revoked && home.events.get(2).equals("1:2");
        offers.runAll();
        assert home.sink == first : "Second offer before GL retirement";
        output.surface.release(); output.surface = null;
        listener.onRetired(1, output.grant);
        home.early = false;
        offers.runAll(); policy.runAll();
        assert home.sink != first;
        home.attach(first, UID, 3);
        home.attach(home.sink, UID, 1);
        policy.runAll();
        assert output.surface == null : "Stale offer or generation attached";
        home.attach(home.sink, UID, 2);
        policy.runAll();
        assert output.surface != null;
        allowed = false;
        link.close();
        assert !drained && output.revoked : "Slot released before GL retirement";
        output.surface.release(); output.surface = null;
        listener.onRetired(1, output.grant);
        assert drained;
    }

    private static void rejectsUnexpectedReplies() {
        rejects("empty reply", p -> {});
        rejects("truncated success header", Parcel::writeNoException);
        rejects("raw refusal", p -> p.writeInt(0));
        rejects("raw unknown version", p -> p.writeInt(2));
        rejects("raw version with trailing data", p -> { p.writeInt(1); p.writeInt(1); });
        rejects("framed refusal", p -> { p.writeNoException(); p.writeInt(0); });
        rejects("framed unknown version", p -> { p.writeNoException(); p.writeInt(2); });
        rejects("framed reply with trailing data", p -> { p.writeNoException(); p.writeInt(1); p.writeInt(1); });
        rejects("security exception", p -> p.writeException(new SecurityException("system callers only")));
        rejects("malformed exception header", p -> { p.writeInt(-1); p.writeInt(1); });
    }

    private static void rejects(String label, Consumer<Parcel> replyShape) {
        MapHostLinkTest test = new MapHostLinkTest();
        test.home.replyShape = replyShape;
        test.home.early = true;
        test.start(false);
        test.offers.runAll();
        test.policy.runAll();
        assert test.drained && test.output.surface == null && test.home.events.isEmpty()
                : label + " authorized a target or left the reservation held";
    }

    private void refusalAndPendingClose(int replyVersion) {
        start(false);
        home.early = true;
        home.version = replyVersion;
        offers.runAll();
        link.close();
        assert !drained : "An outstanding offer can still replace a newer connection";
        policy.runAll();
        assert drained && output.surface == null && home.events.isEmpty();
    }

    private void invalidSize() {
        start(false);
        offers.runAll(); policy.runAll();
        assert home.attach(home.sink, UID, 1, 831);
        policy.runAll();
        assert drained && output.surface == null && home.events.equals(Arrays.asList("1:4"));
    }

    private void revokedBeforeOffer() {
        start(false);
        allowed = false;
        offers.runAll(); policy.runAll();
        assert home.sink == null && drained : "A stale offer still reached Home";
    }

    private static final class Output implements Bridge.LiveOutput {
        Surface surface;
        long grant;
        int width, height;
        boolean revoked;
        @Override public boolean attach(long session, long id, Surface target, int w, int h) {
            assert surface == null;
            surface = target; grant = id; width = w; height = h; revoked = false;
            return true;
        }
        @Override public void revoke(long session, long id) { assert id == grant; revoked = true; }
        @Override public void close() {}
    }

    static final class Home extends Binder {
        IBinder sink;
        int version = 1;
        boolean early;
        Consumer<Parcel> replyShape;
        final List<String> events = new ArrayList<>();
        final Binder owner = new Binder() {
            @Override protected boolean onTransact(int code, Parcel p, Parcel reply, int flags) {
                assert code == 1 && flags == FLAG_ONEWAY;
                p.enforceInterface("dev.ccnc.home.IMapOwner");
                events.add(p.readInt() + ":" + p.readInt());
                return true;
            }
        };
        @Override protected boolean onTransact(int code, Parcel p, Parcel reply, int flags) {
            assert code == 1 && flags == 0;
            p.enforceInterface("dev.ccnc.home.IMapHost");
            assert p.readInt() == 1;
            sink = p.readStrongBinder();
            if (early) attach(sink, UID, 1);
            if (replyShape != null) replyShape.accept(reply);
            else if (version >= 0) {
                reply.writeNoException();
                reply.writeInt(version);
            }
            return true;
        }
        boolean attach(IBinder endpoint, int uid, int generation) {
            return attach(endpoint, uid, generation, 832);
        }
        boolean attach(IBinder endpoint, int uid, int generation, int width) {
            Parcel p = Parcel.obtain();
            p.writeInterfaceToken("dev.ccnc.home.IMapSink");
            p.writeStrongBinder(owner);
            p.writeInt(generation);
            p.writeInt(1);
            new Surface().writeToParcel(p, 0);
            p.writeInt(width);
            p.writeInt(720);
            return transaction(endpoint, 1, uid, p);
        }
        void detach(IBinder endpoint, int uid, int generation, IBinder sender) {
            Parcel p = Parcel.obtain();
            p.writeInterfaceToken("dev.ccnc.home.IMapSink");
            p.writeStrongBinder(sender);
            p.writeInt(generation);
            transaction(endpoint, 2, uid, p);
        }
        private boolean transaction(IBinder endpoint, int code, int uid, Parcel p) {
            int previous = Binder.callingUid;
            try {
                Binder.callingUid = uid;
                return endpoint.transact(code, p, null, IBinder.FLAG_ONEWAY | 0x10);
            } catch (android.os.RemoteException failure) {
                throw new AssertionError(failure);
            } finally {
                Binder.callingUid = previous;
                p.recycle();
            }
        }
    }
}
