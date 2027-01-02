// Copyright 2026 distantsoil
// SPDX-License-Identifier: AGPL-3.0-only
package android.view;
import android.graphics.SurfaceTexture;
public final class TextureView extends View {
    public interface SurfaceTextureListener {
        void onSurfaceTextureUpdated(SurfaceTexture t);
        void onSurfaceTextureAvailable(SurfaceTexture t, int w, int h);
        void onSurfaceTextureSizeChanged(SurfaceTexture t, int w, int h);
        boolean onSurfaceTextureDestroyed(SurfaceTexture t);
    }
    public static TextureView latest;
    public SurfaceTextureListener listener;
    public float alpha = 1f;
    private final SurfaceTexture target = new SurfaceTexture();
    public TextureView(android.content.Context c) { super(c); latest = this; }
    public void setSurfaceTextureListener(SurfaceTextureListener next) { listener = next; }
    public void setAlpha(float value) { alpha = value; }
    public void setOpaque(boolean opaque) {}
    public boolean isAvailable() { return true; }
    public SurfaceTexture getSurfaceTexture() { return target; }
    public void update() { listener.onSurfaceTextureUpdated(target); }
}
