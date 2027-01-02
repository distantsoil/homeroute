// Copyright 2026 distantsoil
// SPDX-License-Identifier: Apache-2.0
package ev.homeroute.sdk;

import android.os.IBinder;
import android.os.Parcel;
import android.os.RemoteException;
import android.view.Surface;

/** Synthetic protocol only. The version is part of the Binder interface token. */
final class SimulatorProtocol {
    static final String PACKAGE = "ev.homeroute.simulator";
    static final String SERVICE = "ev.homeroute.sdk.SimulatorService";
    static final String TOKEN = "ev.homeroute.simulator.surface.v1";
    static final int ATTACH = IBinder.FIRST_CALL_TRANSACTION;
    static final int DETACH = ATTACH + 1;

    static boolean send(IBinder producer, IBinder owner, long generation, Surface surface, int w, int h)
            throws RemoteException {
        Parcel request = Parcel.obtain();
        try {
            request.writeInterfaceToken(TOKEN);
            request.writeStrongBinder(owner);
            request.writeLong(generation);
            if (surface != null) {
                request.writeInt(w);
                request.writeInt(h);
                surface.writeToParcel(request, 0);
            }
            return producer.transact(surface == null ? DETACH : ATTACH, request, null, IBinder.FLAG_ONEWAY);
        } finally {
            request.recycle();
        }
    }

    private SimulatorProtocol() {}
}
