// Copyright 2026 distantsoil
// SPDX-License-Identifier: AGPL-3.0-only
package ev.homeroutes;

import android.content.ComponentName;
import android.content.pm.ApplicationInfo;
import android.content.pm.ServiceInfo;
import java.security.MessageDigest;
import android.os.Binder;
import android.os.Handler;
import android.os.Looper;
import ev.homeroutes.LiveHomePolicy.Install;

/** Exercise the production handoff's identity and cross-receiver reservation boundaries. */
public final class LiveAdmissionTest {
    private static final Handler ui = new Handler(Looper.getMainLooper());
    private static final int HOME = 10123;
    private static boolean released;

    private static void mapHostIdentity() throws Exception {
        String name = "dev.ccnc.home";
        byte[] signature = {1,2,3};
        byte[] pin = MessageDigest.getInstance("SHA-256").digest(signature);
        Install home = new Install(HOME, name, "Main", signature, 5);
        assert home.signedBy(name, pin);
        assert !home.signedBy("other", pin);
        pin[0] ^= 1;
        assert !home.signedBy(name, pin);
        assert !home.matches(new Install(HOME, name, "Main", signature, 6));

        ServiceInfo service = new ServiceInfo();
        service.name = "dev.ccnc.home.MapHost";
        service.packageName = name;
        service.applicationInfo.uid = HOME;
        assert !MapHostTrust.eligibleService(null, HOME);
        assert MapHostTrust.eligibleService(service, HOME);
        assert !MapHostTrust.eligibleService(service, HOME+1);
        service.exported = false;
        assert !MapHostTrust.eligibleService(service, HOME);
        service.exported = true;
        service.applicationInfo.flags = ApplicationInfo.FLAG_DEBUGGABLE;
        assert !MapHostTrust.eligibleService(service, HOME);
        service.applicationInfo.flags = 0;
        service.flags = ServiceInfo.FLAG_ISOLATED_PROCESS;
        assert !MapHostTrust.eligibleService(service, HOME);
        service.flags = 0;
        service.name = "dev.ccnc.home.Other";
        assert !MapHostTrust.eligibleService(service, HOME);
    }

    public static void main(String[] args) throws Exception {
        mapHostIdentity();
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
