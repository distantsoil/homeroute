// Copyright 2026 distantsoil
// SPDX-License-Identifier: AGPL-3.0-only
package ev.homeroutes;

import android.view.Surface;
import java.nio.ByteBuffer;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/** Host JNI boundary double. Does not decode video or establish Android compatibility. */
public final class DecoderFixture {
    public static int creates, destroys, readyCalls, outstanding, loads, initializations, width, height;
    public static int calibrationEnds;
    public static boolean unavailable, missingSymbol, rejectDestroy;
    public static Runnable duringDecode;
    public static Surface surface;
    public static ByteBuffer buffer;
    public static final Set<Long> live = new HashSet<Long>();
    public static final List<byte[]> packets = new ArrayList<byte[]>();
    public static final List<Integer> credits = new ArrayList<Integer>();
    public static final List<Integer> focus = new ArrayList<Integer>();
    public static boolean rejectSpare;
    public static final ArrayDeque<Integer> results = new ArrayDeque<Integer>();

    @SuppressWarnings("removal")
    public static void load(String path) {
        SecurityManager security=System.getSecurityManager();
        if (security != null) security.checkLink(path);
        loads++;
    }
    public static boolean initialize() { initializations++; return true; }
    public static long create(Surface target, int w, int h) {
        if (w < 1 || h < 1 || (w > 832 && !(w==1280 && h==720)) || h > 720 || (w & 1) != 0 || (h & 1) != 0)
            throw new AssertionError("Invalid decoder allocation dimensions");
        width=w; height=h;
        creates++;
        if (missingSymbol) throw new UnsatisfiedLinkError("Synthetic absent decoder symbol");
        if (unavailable) return 0;
        long handle=creates;
        live.add(handle); surface=target;
        return handle;
    }
    public static int decode(long handle, ByteBuffer data, int size) {
        if (!live.contains(handle) || surface == null || !data.isDirect() || size > data.capacity())
            throw new AssertionError("Invalid native decode arguments");
        if (outstanding != 0) throw new AssertionError("Producer decoded again before consuming the posted frame");
        buffer=data;
        byte[] packet=new byte[size];
        ByteBuffer view=data.duplicate(); view.clear(); view.get(packet);
        packets.add(packet);
        Runnable action=duringDecode; duringDecode=null;
        if (action != null) action.run();
        int result=results.isEmpty() ? 0 : results.removeFirst();
        if (result > 0) outstanding++;
        return result;
    }
    public static void endCalibration(long handle) {
        if (!live.contains(handle)) throw new AssertionError("Calibration survived its decoder");
        calibrationEnds++;
    }
    public static void destroy(long handle) {
        if (!live.remove(handle)) throw new AssertionError("Decoder released twice or never allocated");
        destroys++;
        if (rejectDestroy) throw new IllegalStateException("Synthetic decoder destruction failure");
    }
    public static void consumed() {
        if (outstanding != 1) throw new AssertionError("Texture consumed without exactly one posted frame");
        outstanding=0;
    }
}
