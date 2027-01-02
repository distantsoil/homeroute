// Copyright 2026 distantsoil
// SPDX-License-Identifier: AGPL-3.0-only
package android.content;
public final class ComponentName {
    private final String name, cls;
    public ComponentName(String name, String cls) { this.name = name; this.cls = cls; }
    public String getPackageName() { return name; }
    public String getClassName() { return cls; }
}
