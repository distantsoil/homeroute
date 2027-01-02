// Copyright 2026 distantsoil
// SPDX-License-Identifier: Apache-2.0
package android.view;

import android.content.Context;
import android.graphics.Canvas;

/** Android lifecycle and one pending UI callback, driven deterministically by the host test. */
public class View {
    public static final int VISIBLE = 0;
    public static final int GONE = 8;
    public static final int IMPORTANT_FOR_ACCESSIBILITY_NO = 2;
    public Runnable pendingFrame;
    private boolean focus;
    private boolean shown = true;
    private boolean clickable;
    private int windowVisibility = VISIBLE;
    private int width;
    private int height;

    public View(Context context) {}
    public void setClickable(boolean value) { clickable = value; }
    public boolean isClickable() { return clickable; }
    public void setFocusable(boolean value) {}
    public void setImportantForAccessibility(int value) {}
    public boolean hasWindowFocus() { return focus; }
    public boolean isShown() { return shown; }
    public int getWindowVisibility() { return windowVisibility; }
    public void invalidate() {}

    public boolean postDelayed(Runnable frame, long millis) {
        assert pendingFrame == null : "View posted multiple animation callbacks";
        assert millis > 0 : "View scheduled an unbounded redraw";
        pendingFrame = frame;
        return true;
    }

    public boolean removeCallbacks(Runnable frame) {
        if (pendingFrame == frame) pendingFrame = null;
        return true;
    }

    public void attach() { onAttachedToWindow(); }
    public void detach() { onDetachedFromWindow(); }
    public void focus(boolean value) { focus = value; onWindowFocusChanged(value); }
    public void shown(boolean value) { shown = value; onVisibilityChanged(this, value ? VISIBLE : GONE); }
    public void windowVisibility(int value) { windowVisibility = value; onWindowVisibilityChanged(value); }

    public void layout(int width, int height) {
        int oldWidth = this.width;
        int oldHeight = this.height;
        this.width = width;
        this.height = height;
        onSizeChanged(width, height, oldWidth, oldHeight);
    }

    public Canvas draw() {
        Canvas canvas = new Canvas();
        onDraw(canvas);
        return canvas;
    }

    protected void onAttachedToWindow() {}
    protected void onDetachedFromWindow() {}
    public void onWindowFocusChanged(boolean hasWindowFocus) {}
    protected void onWindowVisibilityChanged(int visibility) {}
    protected void onVisibilityChanged(View changedView, int visibility) {}
    protected void onSizeChanged(int w, int h, int oldw, int oldh) {}
    protected void onDraw(Canvas canvas) {}
}
