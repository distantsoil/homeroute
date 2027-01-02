// Copyright 2026 distantsoil
// SPDX-License-Identifier: Apache-2.0
package android.content.pm;
public class PackageInfo {
    public ApplicationInfo applicationInfo = new ApplicationInfo();
    public String sharedUserId;
    public Signature[] signatures = {new Signature()};
    public long lastUpdateTime = 5;
}
