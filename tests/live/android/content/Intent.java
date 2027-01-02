// Copyright 2026 distantsoil
// SPDX-License-Identifier: AGPL-3.0-only
package android.content;
public class Intent {
    private final String action;
    private String name;
    private ComponentName component;
    public Intent() { this(null); }
    public Intent(String action) { this.action = action; }
    public String getAction() { return action; }
    public Intent setPackage(String value) { name = value; return this; }
    public String getPackage() { return name; }
    public Intent setComponent(ComponentName value) { component = value; return this; }
    public ComponentName getComponent() { return component; }
    public Intent addCategory(String value) { return this; }
    public Intent addFlags(int value) { return this; }
}
