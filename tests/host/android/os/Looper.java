// Copyright 2026 distantsoil
// SPDX-License-Identifier: Apache-2.0
package android.os;
import java.util.ArrayDeque;
/** Test-only queue: never starts an Android or host event thread. */
public final class Looper {
    private static final Looper MAIN = new Looper();
    public static Looper getMainLooper() { return MAIN; }
    final ArrayDeque<Runnable> queue = new ArrayDeque<Runnable>();
    final ArrayDeque<Runnable> delayed = new ArrayDeque<Runnable>();
}
