// Copyright 2026 distantsoil
// SPDX-License-Identifier: Apache-2.0
package android.os;
public class AsyncTask {
    public static int caller = -1;
    public static final java.util.concurrent.Executor SERIAL_EXECUTOR = action -> {
        int previous = Binder.callingUid;
        if (caller != -1) Binder.callingUid = caller;
        try { action.run(); } finally { Binder.callingUid = previous; }
    };
}
