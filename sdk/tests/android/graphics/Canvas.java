// Copyright 2026 distantsoil
// SPDX-License-Identifier: Apache-2.0
package android.graphics;

import java.util.ArrayList;
import java.util.List;

public class Canvas {
    public final List<String> text = new ArrayList<>();
    public boolean hasDrawing;

    public int save() { return 1; }
    public void restoreToCount(int count) {}
    public boolean clipRect(float left, float top, float right, float bottom) { return true; }
    public void translate(float x, float y) {}
    public void scale(float x, float y) {}
    public void drawRect(float left, float top, float right, float bottom, Paint paint) { hasDrawing = true; }
    public void drawLine(float x1, float y1, float x2, float y2, Paint paint) { hasDrawing = true; }
    public void drawCircle(float x, float y, float radius, Paint paint) { hasDrawing = true; }
    public void drawText(String value, float x, float y, Paint paint) {
        hasDrawing = true;
        text.add(value);
    }
}
