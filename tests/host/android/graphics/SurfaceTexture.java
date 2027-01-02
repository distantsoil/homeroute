// Copyright 2026 distantsoil
// SPDX-License-Identifier: AGPL-3.0-only
package android.graphics;
/** Test-only callback identity; texture access is forbidden in these lifecycle tests. */
public final class SurfaceTexture {
    public interface OnFrameAvailableListener { void onFrameAvailable(SurfaceTexture source); }
    public boolean released;
    public SurfaceTexture() {}
    public SurfaceTexture(int texture) { throw new AssertionError("Unexpected decoder texture creation"); }
    public void setOnFrameAvailableListener(OnFrameAvailableListener listener) {
        throw new AssertionError("Unexpected decoder initialization");
    }
    public void updateTexImage() { throw new AssertionError("Unexpected texture update"); }
    public void getTransformMatrix(float[] matrix) { throw new AssertionError("Unexpected texture matrix read"); }
    public void release() { released = true; }
}
