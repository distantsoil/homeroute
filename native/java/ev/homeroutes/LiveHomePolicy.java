// Copyright 2026 distantsoil
// SPDX-License-Identifier: AGPL-3.0-only
package ev.homeroutes;

import android.content.ComponentName;
import android.content.Intent;
import android.content.pm.ActivityInfo;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import java.util.Arrays;

/** A single consented installation. Never derive approval from the launcher's request. */
final class LiveHomePolicy implements LiveCoordinator.Policy {
    interface Resolver { Install current(); }
    interface Evidence {
        boolean consentCurrent();
        boolean peersAuthenticated();
        boolean foregroundHome();
        boolean safetyClear();
        boolean factoryExcluded();
    }

    static final class Install {
        final int uid;
        private final String name, activity;
        private final byte[] signer;
        private final long updated;

        Install(int uid, String name, String activity, byte[] signer, long updated) {
            this.uid = uid;
            this.name = name;
            this.activity = activity;
            this.signer = signer.clone();
            this.updated = updated;
        }

        boolean isTop(ComponentName component) {
            return component != null && name.equals(component.getPackageName()) &&
                    activity.equals(component.getClassName());
        }

        boolean signedBy(String expectedPackage, byte[] digest) {
            if (!expectedPackage.equals(name) || signer.length == 0) return false;
            try {
                return Arrays.equals(digest, java.security.MessageDigest.getInstance("SHA-256").digest(signer));
            } catch (java.security.NoSuchAlgorithmException unavailable) {
                return false;
            }
        }

        boolean matches(Install other) {
            return other != null && uid >= 10000 && uid <= 19999 && uid == other.uid &&
                    name.equals(other.name) && activity.equals(other.activity) &&
                    signer.length > 0 && Arrays.equals(signer, other.signer) &&
                    updated > 0 && updated == other.updated;
        }
    }

    // Invoke on the non-GL policy handler at consent and again on each eligibility check.
    static Install resolve(PackageManager pm) {
        Intent home = new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME);
        ResolveInfo result = pm.resolveActivity(home, PackageManager.MATCH_DEFAULT_ONLY);
        ActivityInfo activity = result == null ? null : result.activityInfo;
        if (activity == null || activity.applicationInfo == null || !activity.enabled ||
                !activity.exported || !activity.applicationInfo.enabled) return null;
        int uid = activity.applicationInfo.uid;
        if (uid < 10000 || uid > 19999) return null;
        String[] packages = pm.getPackagesForUid(uid);
        if (packages == null || packages.length != 1 || !packages[0].equals(activity.packageName)) return null;
        try {
            PackageInfo info = pm.getPackageInfo(activity.packageName, PackageManager.GET_SIGNATURES);
            if (info.applicationInfo == null || info.applicationInfo.uid != uid || info.sharedUserId != null ||
                    info.signatures == null || info.signatures.length != 1 || info.signatures[0] == null)
                return null;
            return new Install(uid, activity.packageName, activity.name,
                    info.signatures[0].toByteArray(), info.lastUpdateTime);
        } catch (PackageManager.NameNotFoundException gone) {
            return null;
        }
    }

    private final Install approved;
    private final Resolver resolver;
    private final Evidence evidence;
    private boolean revoked;

    LiveHomePolicy(Install approved, Resolver resolver, Evidence evidence) {
        this.approved = approved;
        this.resolver = resolver;
        this.evidence = evidence;
    }

    int uid() { return approved.uid; }

    @Override public boolean allowed() {
        if (revoked) return false;
        try {
            if (!evidence.consentCurrent() || !evidence.peersAuthenticated() ||
                    !approved.matches(resolver.current())) {
                revoked = true;
                return false;
            }
            return evidence.foregroundHome() && evidence.safetyClear() && evidence.factoryExcluded();
        } catch (RuntimeException unknown) {
            revoked = true;
            return false;
        }
    }
}
