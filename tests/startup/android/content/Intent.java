// Copyright 2026 distantsoil
// SPDX-License-Identifier: AGPL-3.0-only
package android.content;

import java.util.HashMap;
import java.util.Map;

/** Host envelope for the OEM shortcut broadcast. */
public class Intent {
    private final String action;
    private String targetPackage;
    private final Map<String,Integer> extras=new HashMap<String,Integer>();
    public Intent(String action) { this.action=action; }
    public String getAction() { return action; }
    public Intent setPackage(String value) { targetPackage=value; return this; }
    public String getPackage() { return targetPackage; }
    public Intent putExtra(String name, int value) { extras.put(name,value); return this; }
    public int getIntExtra(String name, int fallback) {
        Integer value=extras.get(name);
        return value == null ? fallback : value;
    }
}
