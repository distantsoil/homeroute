// Copyright 2026 distantsoil
// SPDX-License-Identifier: AGPL-3.0-only
package android.os;
import java.util.ArrayList;
/** Test-only ordered parcel values; Binder rewinds before delivery. */
public final class Parcel {
    private final ArrayList<Object> values = new ArrayList<Object>();
    private int position;
    private Parcel() {}
    public static Parcel obtain() { return new Parcel(); }
    public void recycle() { values.clear(); }
    public void setDataPosition(int value) { position = value; }
    public void writeInterfaceToken(String token) { values.add(token); }
    public void enforceInterface(String token) {
        if (!token.equals(values.get(position++))) throw new AssertionError("Wrong interface token");
    }
    public void writeInt(int value) { values.add(value); }
    public int readInt() { return (Integer) values.get(position++); }
    public int dataAvail() { return (values.size() - position) * 4; }
    public void writeNoException() { writeInt(0); }
    public void writeException(Exception failure) {
        if (!(failure instanceof SecurityException)) throw new AssertionError("Unsupported test exception");
        writeInt(-1);
        values.add(failure.getMessage());
    }
    public void writeStrongBinder(IBinder value) { values.add(value); }
    public IBinder readStrongBinder() { return (IBinder) values.get(position++); }
    public void writeValue(Object value) { values.add(value); }
    public Object readValue(ClassLoader loader) { return values.get(position++); }
}
