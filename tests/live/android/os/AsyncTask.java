// Copyright 2026 distantsoil
// SPDX-License-Identifier: AGPL-3.0-only
package android.os;
public class AsyncTask {
    public static int caller = -1;
    public static final java.util.concurrent.Executor SERIAL_EXECUTOR = action -> {
        int previous = Binder.callingUid;
        if (caller != -1) Binder.callingUid = caller;
        try { action.run(); } finally { Binder.callingUid = previous; }
    };
}
