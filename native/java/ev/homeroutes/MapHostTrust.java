// Copyright 2026 distantsoil
// SPDX-License-Identifier: AGPL-3.0-only
package ev.homeroutes;

import android.content.ComponentName;
import android.content.Context;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.content.pm.ServiceInfo;
import java.io.IOException;

/** Additional checks for renderer-initiated offers. Never use a certificate supplied by the service. */
final class MapHostTrust {
    private static final String PACKAGE = "dev.ccnc.home";
    static final ComponentName COMPONENT = new ComponentName(PACKAGE, PACKAGE + ".MapHost");
    // SHA-256 of the DER signer of files/apks/home.apk in JacobPantuso/ccnc-gen5w v2.1.2.1.
    // Recheck the official release before accepting any rotation. A subject name is not a pin.
    private static final byte[] SIGNER = decode(
            "66b4aeed24b4dca6c0e15b87078049be8d206ec6ca507c6f5f1146407c227848");

    private MapHostTrust() {}

    private static byte[] decode(String hex) {
        byte[] bytes = new byte[hex.length() / 2];
        for (int i = 0; i < bytes.length; ++i)
            bytes[i] = (byte)Integer.parseInt(hex.substring(2*i, 2*i + 2), 16);
        return bytes;
    }

    // Only on the policy worker. Missing, unreadable or malformed preferences mean no offer.
    static boolean enabled() {
        try {
            return AaSession.readSettings(AaSession.SETTINGS).shareWithCcnc;
        } catch (IOException | SecurityException unavailable) {
            return false;
        }
    }

    static boolean allowed(Context context, LiveHomePolicy.Install home) {
        if (home == null || !enabled() || !home.signedBy(PACKAGE, SIGNER)) return false;
        try {
            PackageManager pm = context.getPackageManager();
            ServiceInfo service = pm.getServiceInfo(COMPONENT, 0);
            return eligibleService(service, home.uid) && home.matches(LiveHomePolicy.resolve(pm));
        } catch (PackageManager.NameNotFoundException | RuntimeException unavailable) {
            return false;
        }
    }

    static boolean eligibleService(ServiceInfo service, int uid) {
        return service != null && service.enabled && service.exported &&
                PACKAGE.equals(service.packageName) && COMPONENT.getClassName().equals(service.name) &&
                (service.flags & ServiceInfo.FLAG_ISOLATED_PROCESS) == 0 &&
                service.applicationInfo != null && service.applicationInfo.enabled &&
                (service.applicationInfo.flags & ApplicationInfo.FLAG_DEBUGGABLE) == 0 &&
                service.applicationInfo.uid == uid;
    }
}
