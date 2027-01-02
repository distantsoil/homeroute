// Copyright 2026 distantsoil
// SPDX-License-Identifier: AGPL-3.0-only
package android.content.pm;

/** Host fixture for PackageManager's resolved service record. */
public final class ServiceInfo {
    public static final int FLAG_ISOLATED_PROCESS = 2;
    public boolean enabled = true, exported = true;
    public String name, packageName;
    public int flags;
    public ApplicationInfo applicationInfo = new ApplicationInfo();
}
