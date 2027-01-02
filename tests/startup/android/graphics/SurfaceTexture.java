// Copyright 2026 distantsoil
// SPDX-License-Identifier: AGPL-3.0-only
package android.graphics;
import ev.homeroutes.DecoderFixture;
import android.opengl.GLES20;
/** Host texture lifetime/queue double, not graphics. */
public final class SurfaceTexture {
    public static int updates, releases;
    public static long timestamp=1;
    public static boolean rejectUpdate;
    public boolean released;
    public SurfaceTexture(int texture) {}
    public void updateTexImage() {
        if (released) throw new AssertionError("Consumed released texture");
        if (rejectUpdate) throw new IllegalStateException("Synthetic abandoned texture");
        DecoderFixture.consumed(); updates++;
        GLES20.error=GLES20.latchError;
    }
    public void getTransformMatrix(float[] matrix) { matrix[0]=matrix[5]=matrix[10]=matrix[15]=1; }
    public long getTimestamp() { return timestamp; }
    public void release() {
        if (released) throw new AssertionError("Texture released twice");
        released=true; releases++; DecoderFixture.outstanding=0;
    }
}
