// Copyright 2026 distantsoil
// SPDX-License-Identifier: AGPL-3.0-only
package android.view;
import android.graphics.SurfaceTexture;
import android.os.Parcel;
import android.os.Parcelable;
public final class Surface {
    private final SurfaceTexture texture;
    public boolean released;
    public Surface() { this(null); }
    public Surface(SurfaceTexture texture) { this.texture = texture; }
    public boolean isValid() { return !released; }
    public void release() { assert !released; released = true; }
    public void writeToParcel(Parcel p, int flags) { p.writeValue(texture); }
    public static final Parcelable.Creator<Surface> CREATOR = new Parcelable.Creator<Surface>() {
        public Surface createFromParcel(Parcel p) { return new Surface((SurfaceTexture) p.readValue(null)); }
        public Surface[] newArray(int count) { return new Surface[count]; }
    };
}
