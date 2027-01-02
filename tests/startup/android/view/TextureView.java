// Copyright 2026 distantsoil
// SPDX-License-Identifier: AGPL-3.0-only
package android.view;
import android.content.Context;
import android.graphics.SurfaceTexture;
/** Surface availability is explicitly supplied by tests, never inferred from alpha. */
public class TextureView extends View {
    public interface SurfaceTextureListener {
        void onSurfaceTextureAvailable(SurfaceTexture surface, int width, int height);
        void onSurfaceTextureSizeChanged(SurfaceTexture surface, int width, int height);
        boolean onSurfaceTextureDestroyed(SurfaceTexture surface);
        void onSurfaceTextureUpdated(SurfaceTexture surface);
    }
    public SurfaceTextureListener listener;
    public SurfaceTexture surface;
    public TextureView(Context context) {}
    public void setOpaque(boolean value) {}
    public void setSurfaceTextureListener(SurfaceTextureListener value) { listener=value; }
    public boolean isAvailable() { return surface != null; }
    public SurfaceTexture getSurfaceTexture() { return surface; }
}
