// Copyright 2026 distantsoil
// SPDX-License-Identifier: AGPL-3.0-only
package ev.homeroutes;

import android.content.Context;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;

/** One locally authorized capture. Recording never writes to disk on the renderer thread. */
final class Capture implements Runnable {
    static final long DURATION_MS = 18000;
    private static final int LIMIT = 8 * 1024 * 1024;
    private static final int RECORD_HEADER = 24;
    private static final String NAME = "homeroute-map.cap";
    private static final byte[] MAGIC = {'H','R','C','A','P','0','0','3'};
    private static final String ARM = "sys.ehr.capture", STATE = "sys.ehr.cap";
    private final Context context;
    private final File file;
    private final long started = System.nanoTime();
    private ByteBuffer staged = ByteBuffer.allocateDirect(LIMIT);
    private int records;
    private boolean end;

    private Capture(Context context, File file) {
        this.context=context;
        this.file=file;
        staged.put(MAGIC);
    }

    static Capture arm(Context context) {
        try {
            Class<?> properties=Class.forName("android.os.SystemProperties");
            if (!"1".equals(properties.getMethod("get",String.class).invoke(null,ARM))) return null;
            properties.getMethod("set",String.class,String.class).invoke(null,ARM,"");
            File directory=context.getFilesDir();
            if (directory == null) throw new IOException("App-private capture directory is unavailable");
            File file=new File(directory,NAME);
            if (file.exists()) {
                Bridge.status(STATE,"exists");
                return null;
            }
            Capture capture=new Capture(context,file);
            Bridge.status(STATE,"recording");
            return capture;
        } catch (ReflectiveOperationException | IOException | RuntimeException | OutOfMemoryError e) {
            Bridge.failure("Local map capture",e);
            Bridge.status(STATE,"error");
            return null;
        }
    }

    void stage(ByteBuffer config, ByteBuffer video, int nalLength, boolean configure) {
        if (staged == null) return;
        long elapsed=System.nanoTime()-started;
        int size=RECORD_HEADER+config.remaining()+video.remaining();
        if (elapsed >= DURATION_MS*1_000_000L || size > staged.remaining()) {
            end=true;
            return;
        }
        staged.putLong(elapsed).putInt(nalLength).putInt(configure ? 1 : 0)
            .putInt(config.remaining()).putInt(video.remaining());
        staged.put(config.duplicate()).put(video.duplicate());
        ++records;
    }

    void finishIfBounded() { if (end) run(); }

    @Override public void run() {
        final ByteBuffer data=staged;
        if (data == null) return;
        staged=null;
        if (records == 0) { Bridge.status(STATE,"empty"); return; }
        data.flip();
        Bridge.status(STATE,"saving");
        try {
            Thread writer=new Thread(new Runnable() { public void run() { save(data); } },"HomeRoute-capture");
            writer.setPriority(Thread.MIN_PRIORITY);
            writer.start();
        } catch (RuntimeException | OutOfMemoryError e) {
            Bridge.failure("Local map capture writer",e);
            Bridge.status(STATE,"error");
        }
    }

    private void save(ByteBuffer data) {
        boolean created=false;
        int size=data.remaining();
        try {
            created=file.createNewFile();
            if (!created) { Bridge.status(STATE,"exists"); return; }
            try (FileOutputStream stream=context.openFileOutput(NAME,Context.MODE_PRIVATE)) {
                FileChannel output=stream.getChannel();
                while (data.hasRemaining()) {
                    if (output.write(data) <= 0) throw new IOException("Capture write made no progress");
                }
            }
            Bridge.status(STATE,"ready bytes="+size+" records="+records);
        } catch (IOException | RuntimeException e) {
            if (created && !file.delete()) Bridge.failure("Local map capture cleanup",e);
            Bridge.failure("Local map capture write",e);
            Bridge.status(STATE,"error");
        }
    }
}
