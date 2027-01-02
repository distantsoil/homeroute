// Copyright 2026 distantsoil
// SPDX-License-Identifier: AGPL-3.0-only
package android.util;
/** Startup-only sink; lifecycle tests retain their fail-on-error Log fixture. */
public final class Log {
    public static Throwable firstError;
    public static int errors;
    public static String lastInfo;
    public static int i(String tag, String message) { lastInfo=message; return 0; }
    public static int w(String tag, String message, Throwable error) { return 0; }
    public static int e(String tag, String message, Throwable error) {
        if (firstError == null) firstError = error;
        errors++;
        return 0;
    }
}
