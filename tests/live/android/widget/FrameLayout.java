// Copyright 2026 distantsoil
// SPDX-License-Identifier: AGPL-3.0-only
package android.widget;
import android.content.Context;
import android.view.*;
public class FrameLayout extends View {
    public static class LayoutParams extends android.view.ViewGroup.LayoutParams {
        public LayoutParams(int w, int h, int gravity) { assert w == 480 && h == 415; }
    }
    private final Context context;
    public FrameLayout(Context c) { super(c); context = c; }
    public Context getContext() { return context; }
    public void setWillNotDraw(boolean b) {}
    public void addView(View child, android.view.ViewGroup.LayoutParams params) {
        TextureView view = (TextureView) child;
        view.listener.onSurfaceTextureAvailable(view.getSurfaceTexture(), 480, 415);
    }
    public void removeView(View child) {}
    public boolean isHardwareAccelerated() { return true; }
}
