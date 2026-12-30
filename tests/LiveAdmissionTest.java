package ev.homeroutes;

import android.content.ComponentName;
import android.os.Binder;
import android.os.Handler;
import android.os.Looper;
import ev.homeroutes.LiveHomePolicy.Install;

/** Exercise the production handoff's identity and cross-receiver reservation boundaries. */
public final class LiveAdmissionTest {
    private static final Handler ui = new Handler(Looper.getMainLooper());
    private static final int HOME = 10123;
    private static boolean released;

    public static void main(String[] args) {
        Install approved = new Install(HOME, "home", "Main", new byte[]{1}, 5);
        assert approved.isTop(new ComponentName("home","Main"));
        assert !approved.isTop(new ComponentName("home","Preview"));
        assert !approved.isTop(null);
        assert !approved.isTop(new ComponentName("other","Main"));
        LiveCoordinatorTest.Output out = new LiveCoordinatorTest.Output();
        LiveHandoffTest.installed = LiveHandoffTest.approved;
        Binder.callingUid = HOME;
        ev.homeroute.sdk.LiveClientTest client = new ev.homeroute.sdk.LiveClientTest();
        LiveHandoff active = LiveHandoffTest.open(client);
        active.whenDrained(() -> released = true);
        Bridge.LiveListener aa = active.coordinator.register(true, out);
        aa.onPictureReady(1, true, 832, 720);
        ui.runAll();
        assert out.surface != null;
        active.close();
        ui.runAll();
        assert !released;
        out.retire(aa);
        assert released;
    }
}
