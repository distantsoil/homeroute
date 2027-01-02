// Copyright 2026 distantsoil
// SPDX-License-Identifier: AGPL-3.0-only
package android.content.pm;
public class PackageManager {
    public static class NameNotFoundException extends Exception {}
    public final PackageInfo home = new PackageInfo();
    public boolean shared, system = true;
    public PackageManager() { home.applicationInfo.uid = 10123; }
    public ApplicationInfo getApplicationInfo(String name, int flags) throws NameNotFoundException {
        ApplicationInfo app = new ApplicationInfo();
        app.uid = 1000;
        app.flags = system ? 1 : 0;
        return app;
    }
    public ResolveInfo resolveActivity(android.content.Intent intent, int flags) {
        ResolveInfo result = new ResolveInfo();
        result.activityInfo.applicationInfo = home.applicationInfo;
        return result;
    }
    public String[] getPackagesForUid(int uid) {
        return shared ? new String[]{"home", "other"} : new String[]{"home"};
    }
    public PackageInfo getPackageInfo(String name, int flags) throws NameNotFoundException { return home; }
}
