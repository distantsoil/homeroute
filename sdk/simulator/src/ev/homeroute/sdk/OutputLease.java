// Copyright 2026 distantsoil
// SPDX-License-Identifier: Apache-2.0
package ev.homeroute.sdk;

/** Confined to the producer render thread. A late detach cannot retire a replacement. */
final class OutputLease {
    private Object owner;
    private long generation;

    boolean claim(Object next, long serial, int width, int height) {
        if (owner != null || next == null || serial <= 0 ||
                width < 1 || width > 1920 || height < 1 || height > 1080) return false;
        owner = next;
        generation = serial;
        return true;
    }

    boolean retire(Object current, long serial) {
        if (owner == null || owner != current || serial != generation) return false;
        owner = null;
        return true;
    }
}
