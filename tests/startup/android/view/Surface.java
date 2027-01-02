// Copyright 2026 distantsoil
// SPDX-License-Identifier: AGPL-3.0-only
package android.view;
import android.graphics.SurfaceTexture;
import android.os.Parcel;
import android.os.Parcelable;
/** Host surface identity/lifetime double, not Android buffers. */
public final class Surface implements Parcelable {
    public boolean released;
    public Surface() {}
    public Surface(SurfaceTexture texture) {}
    public boolean isValid() { return !released; }
    public void release() {
        if (released) throw new AssertionError("Surface released twice");
        released=true;
    }
    public int describeContents() { return 0; }
    public void writeToParcel(Parcel parcel, int flags) { parcel.writeValue(this); }
    public static final Parcelable.Creator<Surface> CREATOR = new Parcelable.Creator<Surface>() {
        public Surface createFromParcel(Parcel parcel) { return (Surface) parcel.readValue(null); }
        public Surface[] newArray(int count) { return new Surface[count]; }
    };
}
