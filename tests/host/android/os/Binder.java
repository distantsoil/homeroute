// Copyright 2026 distantsoil
// SPDX-License-Identifier: AGPL-3.0-only
package android.os;

import java.io.FileDescriptor;

/** Test-only in-process Binder; no Android runtime or IPC. */
public class Binder implements IBinder {
    public static int callingUid=1000;
    public static int getCallingUid() { return callingUid; }
    public boolean isBinderAlive() { return true; }
    public boolean pingBinder() { return true; }
    public void linkToDeath(DeathRecipient recipient, int flags) throws RemoteException {}
    public boolean unlinkToDeath(DeathRecipient recipient, int flags) { return true; }
    public boolean transact(int code, Parcel data, Parcel reply, int flags) throws RemoteException {
        data.setDataPosition(0);
        return onTransact(code, data, reply, flags);
    }
    protected boolean onTransact(int code, Parcel data, Parcel reply, int flags) throws RemoteException {
        throw new AssertionError("Unexpected Binder transaction: " + code);
    }
    public String getInterfaceDescriptor() { throw new AssertionError("Unexpected descriptor lookup"); }
    public IInterface queryLocalInterface(String descriptor) { throw new AssertionError("Unexpected local interface lookup"); }
    public void dump(FileDescriptor fd, String[] args) { throw new AssertionError("Unexpected Binder dump"); }
    public void dumpAsync(FileDescriptor fd, String[] args) { throw new AssertionError("Unexpected Binder dump"); }
}
