// Copyright 2026 distantsoil
// SPDX-License-Identifier: AGPL-3.0-only
package android.os;
/** Test-only checked IPC failure; production compiles against the Android SDK. */
public class RemoteException extends Exception {
    public RemoteException(String message) { super(message); }
}
