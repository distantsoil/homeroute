// Copyright 2026 distantsoil
// SPDX-License-Identifier: Apache-2.0
package android.graphics;

public class Paint {
    public static final int ANTI_ALIAS_FLAG = 1;
    public enum Align { LEFT, CENTER, RIGHT }
    public enum Cap { ROUND }

    public Paint(int flags) {}
    public void setColor(int color) {}
    public void setStrokeWidth(float width) {}
    public void setStrokeCap(Cap cap) {}
    public void setTextSize(float size) {}
    public void setTextAlign(Align align) {}
}
