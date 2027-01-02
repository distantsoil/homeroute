// Copyright 2026 distantsoil
// SPDX-License-Identifier: AGPL-3.0-only
package android.content.pm;
public class PackageInfo {
    public ApplicationInfo applicationInfo = new ApplicationInfo();
    public String sharedUserId;
    public Signature[] signatures = {new Signature()};
    public long lastUpdateTime = 5;
}
