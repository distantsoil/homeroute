// Copyright 2026 distantsoil
// SPDX-License-Identifier: AGPL-3.0-only
package ev.homeroutes;

import android.view.Surface;

/** No hardware or real receiver IPC. Each endpoint can hold its GL retirement indefinitely. */
public final class LiveCoordinatorTest implements LiveCoordinator.Host, LiveCoordinator.Policy {
    private boolean authorized;
    private LiveCoordinator.Ticket offer, visible;
    private int offers;
    private final LiveCoordinator coordinator = new LiveCoordinator(this, this);
    private final Output car = new Output(), aa = new Output();
    private final Bridge.LiveListener cp = coordinator.register(false, car);
    private final Bridge.LiveListener auto = coordinator.register(true, aa);

    static final class Output implements Bridge.LiveOutput {
        int revokes;
        boolean refuse, closed;
        Surface surface;
        long session, grant;
        public boolean attach(long s, long g, Surface target, int width, int height) {
            assert surface == null;
            if (refuse) return false;
            surface = target;
            session = s;
            grant = g;
            return true;
        }
        public void revoke(long s, long g) {
            assert session == s && grant == g;
            revokes++;
        }
        public void close() { closed = true; }
        void retire(Bridge.LiveListener listener) {
            surface.release();
            surface = null;
            listener.onRetired(session, grant);
        }
    }

    public void drained() {}
    public boolean allowed() { return authorized; }
    public boolean offer(LiveCoordinator.Ticket t) {
        assert offer == null && car.surface == null && aa.surface == null;
        offer = t;
        offers++;
        return true;
    }
    public void visible(LiveCoordinator.Ticket t) { assert t == offer; visible = t; }
    public void hide(LiveCoordinator.Ticket t) { assert t == offer; visible = offer = null; }

    void exercise() {
        auto.onPictureReady(1, true, 832, 720);
        assert offer == null;
        authorized = true;
        coordinator.refresh();
        LiveCoordinator.Ticket first = offer;
        assert first.androidAuto && first.width == 832 && first.height == 720;
        assert !first.attach(new Surface(), 0, 1);
        assert !first.attach(new Surface(), 1921, 1080);
        assert first.attach(new Surface(), 480, 415);
        assert !first.attach(new Surface(), 480, 415);
        auto.onPresented(1, aa.grant + 1);
        assert visible == null;
        auto.onPresented(1, aa.grant);
        assert visible == first;
        cp.onPictureReady(7, false, 624, 540);
        assert visible == null && offer == null && aa.revokes == 1;
        auto.onPresented(1, aa.grant);
        auto.onRetired(1, aa.grant + 1);
        coordinator.refresh();
        assert offer == null && offers == 1;
        aa.retire(auto);
        assert offer != null && !offer.androidAuto && offer.width == 624;
        assert !first.attach(new Surface(), 1, 1);
        first.detach();
        assert offer.attach(new Surface(), 624, 540);
        cp.onPresented(7, car.grant);
        assert visible == offer;
        cp.onPictureUnavailable(6, false);
        assert visible != null;
        authorized = false;
        coordinator.refresh();
        assert visible == null && car.revokes == 1;
        car.retire(cp);
        assert offer == null;
        authorized = true;
        coordinator.refresh();
        car.refuse = true;
        assert !offer.attach(new Surface(), 624, 540);
        assert offer.androidAuto;
        cp.onPictureReady(7, false, 624, 540);
        assert offer.androidAuto : "Failed CarPlay preempted Android Auto again";
        assert offer.attach(new Surface(), 480, 415);
        auto.onPictureUnavailable(1, true);
        assert offer == null && aa.revokes == 2;
        aa.retire(auto);
        car.refuse = false;
        cp.onPictureReady(8, false, 832, 720);
        assert offer.attach(new Surface(), 832, 720);
        authorized = false;
        cp.onPresented(8, car.grant);
        assert visible == null && car.revokes == 2;
        coordinator.close();
        car.retire(cp);
        authorized = true;
        coordinator.refresh();
        assert offer == null;
    }

    public static void main(String[] args) { new LiveCoordinatorTest().exercise(); }
}
