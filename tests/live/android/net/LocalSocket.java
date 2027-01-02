// Copyright 2026 distantsoil
// SPDX-License-Identifier: AGPL-3.0-only
package android.net;
public final class LocalSocket {
    public static final int SOCKET_STREAM = 2;
    public static LocalSocket held;
    public LocalSocket(int kind) {}
    public void bind(LocalSocketAddress address) throws java.io.IOException {
        if (held != null) throw new java.io.IOException("busy");
        held = this;
    }
    public void close() { if (held == this) held = null; }
}
