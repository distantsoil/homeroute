// Copyright 2026 distantsoil
// SPDX-License-Identifier: AGPL-3.0-only
package ev.homeroutes;
import java.nio.ByteBuffer;
import java.util.Arrays;

public final class AvcTest {
    static void check(boolean value) { if (!value) throw new AssertionError(); }
    static void rejects(Runnable call) {
        try { call.run(); throw new AssertionError("Malformed frame accepted"); }
        catch (IllegalArgumentException expected) {}
    }
    public static void main(String[] args) {
        for (int width=1; width<=4; width++) {
            ByteBuffer source=ByteBuffer.allocate(width+2);
            for(int i=1;i<width;i++)source.put((byte)0);
            source.put((byte)2).put((byte)0x65).put((byte)0x22).flip();
            ByteBuffer output=ByteBuffer.allocate(6);
            Avc.annexB(source,width,output);
            check(source.position()==0);
            check(Arrays.equals(output.array(),new byte[]{0,0,0,1,0x65,0x22}));
        }
        ByteBuffer source=ByteBuffer.wrap(new byte[]{1,0x65,2,0x41,0x42});
        ByteBuffer output=ByteBuffer.allocate(11);
        Avc.annexB(source,1,output);
        check(Arrays.equals(output.array(),new byte[]{0,0,0,1,0x65,0,0,0,1,0x41,0x42}));
        for(final byte[] invalid:new byte[][]{{},{0},{2,0x65},{(byte)255,(byte)255,(byte)255,(byte)255}}) {
            if(invalid.length==0)continue;
            final int width=invalid.length==4 ? 4 : 1;
            rejects(new Runnable(){public void run(){Avc.annexB(ByteBuffer.wrap(invalid),width,ByteBuffer.allocate(20));}});
        }
        rejects(new Runnable(){public void run(){Avc.annexB(ByteBuffer.wrap(new byte[]{0}),4,ByteBuffer.allocate(20));}});
        final ByteBuffer small=ByteBuffer.allocate(4);
        rejects(new Runnable(){public void run(){Avc.annexB(ByteBuffer.wrap(new byte[]{1,0x65}),1,small);}});
        check(small.position()==0);
        rejects(new Runnable(){public void run(){Avc.annexB(ByteBuffer.allocate(Avc.MAX_FRAME+1),4,ByteBuffer.allocate(1));}});
        for(final int width:new int[]{0,5})rejects(new Runnable(){public void run(){Avc.annexB(ByteBuffer.allocate(0),width,ByteBuffer.allocate(0));}});
        byte[] header={0,0,0,1,0x67,0x42,0,0,0,1,0x68,0x12};
        byte[][] csd=Avc.configuration(ByteBuffer.wrap(header));
        check(Arrays.equals(csd[0],new byte[]{0,0,0,1,0x67,0x42}));
        check(Arrays.equals(csd[1],new byte[]{0,0,0,1,0x68,0x12}));
        rejects(new Runnable(){public void run(){Avc.configuration(ByteBuffer.wrap(new byte[]{0,0,0,1,0x67}));}});
        rejects(new Runnable(){public void run(){Avc.configuration(ByteBuffer.wrap(new byte[]{0,0,1,0x67}));}});
        System.out.println("AVC framing: valid NAL widths, multiple units, bounds, truncation and configuration passed");
    }
}
