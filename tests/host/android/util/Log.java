// Copyright 2026 distantsoil
// SPDX-License-Identifier: AGPL-3.0-only
package android.util;
/** Test-only: caught SDK placeholder errors must not masquerade as rejection. */
public final class Log {
    public static int i(String tag, String message) { return 0; }
    public static int e(String tag, String message, Throwable error) {
        throw new AssertionError(tag + ": " + message, error);
    }
}
