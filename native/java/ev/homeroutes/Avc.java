// Copyright 2026 distantsoil
// SPDX-License-Identifier: AGPL-3.0-only
package ev.homeroutes;

import java.nio.ByteBuffer;

/** Bounds-checked AVC framing. No packet contents are retained or logged. */
public final class Avc {
    public static final int MAX_FRAME = 2 * 1024 * 1024;
    private Avc() {}

    public static void annexB(ByteBuffer source, int lengthBytes, ByteBuffer output) {
        if (lengthBytes < 1 || lengthBytes > 4 || source.remaining() > MAX_FRAME)
            throw new IllegalArgumentException("Invalid AVC framing");
        ByteBuffer scan = source.duplicate();
        long required = 0;
        while (scan.hasRemaining()) {
            if (scan.remaining() < lengthBytes) throw new IllegalArgumentException("Truncated NAL length");
            long length = 0;
            for (int i = 0; i < lengthBytes; i++) length = (length << 8) | (scan.get() & 255);
            if (length == 0 || length > scan.remaining()) throw new IllegalArgumentException("Truncated NAL");
            required += 4 + length;
            if (required > output.remaining()) throw new IllegalArgumentException("AVC input too large");
            scan.position(scan.position() + (int) length);
        }
        scan = source.duplicate();
        while (scan.hasRemaining()) {
            int length = 0;
            for (int i = 0; i < lengthBytes; i++) length = (length << 8) | (scan.get() & 255);
            output.putInt(1);
            int end = scan.position() + length;
            scan.limit(end);
            output.put(scan);
            scan.limit(source.limit());
        }
    }

    public static byte[][] configuration(ByteBuffer header) {
        if (header.remaining() > 65536) throw new IllegalArgumentException("AVC configuration too large");
        ByteBuffer data = header.duplicate();
        byte[][] result = new byte[2][];
        int start = data.position();
        while (start < data.limit()) {
            if (start + 5 > data.limit() || data.getInt(start) != 1)
                throw new IllegalArgumentException("Invalid Annex B configuration");
            int end = start + 4;
            while (end + 4 <= data.limit() && data.getInt(end) != 1) end++;
            if (end + 4 > data.limit()) end = data.limit();
            int kind = data.get(start + 4) & 31;
            if (kind == 7 || kind == 8) {
                int index = kind - 7;
                if (result[index] != null) throw new IllegalArgumentException("Multiple parameter sets unsupported");
                result[index] = new byte[end - start];
                data.position(start); data.get(result[index]);
            }
            start = end;
        }
        if (result[0] == null || result[1] == null) throw new IllegalArgumentException("Missing SPS or PPS");
        return result;
    }
}
