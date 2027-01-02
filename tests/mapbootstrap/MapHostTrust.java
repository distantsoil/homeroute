// Copyright 2026 distantsoil
// SPDX-License-Identifier: AGPL-3.0-only
package ev.homeroutes;

import android.content.ComponentName;
import android.content.Context;

/** Only for the MapHost provider lifecycle test. Actual signer/consent checks have their own tests. */
final class MapHostTrust {
    static final ComponentName COMPONENT = new ComponentName("dev.ccnc.home", "dev.ccnc.home.MapHost");
    static boolean consent;
    static boolean enabled() { return consent; }
    static boolean allowed(Context context, LiveHomePolicy.Install home) {
        return consent && home.matches(LiveHomePolicy.resolve(context.getPackageManager()));
    }
}
