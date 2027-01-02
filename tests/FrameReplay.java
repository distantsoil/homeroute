// Copyright 2026 distantsoil
// SPDX-License-Identifier: AGPL-3.0-only
package ev.homeroutes;

import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.nio.ByteBuffer;

/** Run receiver callback bytes through the same framing code as Video.input. */
public final class FrameReplay {
    public static void main(String[] args) throws Exception {
        DataInputStream in = new DataInputStream(System.in);
        DataOutputStream out = new DataOutputStream(System.out);
        ByteBuffer frame = ByteBuffer.allocate(Avc.MAX_FRAME);
        for (int width; (width = in.read()) != -1;) {
            byte[] header = new byte[in.readInt()];
            in.readFully(header);
            byte[][] config = Avc.configuration(ByteBuffer.wrap(header));
            byte[] data = new byte[in.readInt()];
            in.readFully(data);
            frame.clear();
            Avc.annexB(ByteBuffer.wrap(data), width, frame);
            out.writeInt(config[0].length + config[1].length);
            out.write(config[0]);
            out.write(config[1]);
            out.writeInt(frame.position());
            out.write(frame.array(), 0, frame.position());
        }
        out.flush();
    }
}
