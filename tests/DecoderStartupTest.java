// Copyright 2026 distantsoil
// SPDX-License-Identifier: AGPL-3.0-only
package ev.homeroutes;

import android.content.Context;
import android.graphics.SurfaceTexture;
import android.opengl.EGL14;
import android.opengl.EGLSurface;
import android.opengl.GLES20;
import android.os.Binder;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.Parcel;
import android.os.ServiceManager;
import android.os.SystemProperties;
import android.util.Log;
import android.view.Surface;
import java.io.File;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

/** Production Java control flow with explicit JNI/EGL doubles; not native decode or graphics proof. */
public final class DecoderStartupTest {
    private static final byte[] CSD={0,0,0,1,0x67,0x42,0,0,0,1,0x68,0x12};
    private static final byte[] NAL={2,0x65,0x22};
    private final Context context=new Context();
    private final Video video=new Video(context);
    private final Handler gl;

    private DecoderStartupTest() throws Exception {
        gl=(Handler)get(Video.class,video,"gl");
        set(Bridge.class,null,"video",video);
        SystemProperties.values.put("sys.ehr.status","loaded");
    }
    private static void check(boolean value, String message) {
        if (!value) throw new AssertionError(message);
    }
    private static Object get(Class<?> type, Object object, String name) throws Exception {
        Field field=type.getDeclaredField(name); field.setAccessible(true); return field.get(object);
    }
    private static void set(Class<?> type, Object object, String name, Object value) throws Exception {
        Field field=type.getDeclaredField(name); field.setAccessible(true); field.set(object,value);
    }
    private static long start() throws Exception {
        Method method=Bridge.class.getDeclaredMethod("started"); method.setAccessible(true);
        return (Long)method.invoke(null);
    }
    private void initialize() throws Exception {
        gl.take().run();
        check((Boolean)get(Video.class,video,"initialized"),"Renderer startup failed");
        check(DecoderFixture.live.isEmpty(),"Allocation probe leaked");
    }
    private void status(String expected) {
        check(expected.equals(SystemProperties.values.get("sys.ehr.java")),"Wrong retained failure stage");
        check("loaded".equals(SystemProperties.values.get("sys.ehr.status")),"Java failure masked native status");
    }
    private int send(final long session, final boolean first) throws Exception {
        return send(session,first,800,480);
    }
    private int send(final long session, final boolean first, final int width, final int height) throws Exception {
        final ByteBuffer header=ByteBuffer.wrap(CSD), packet=ByteBuffer.wrap(NAL);
        final AtomicInteger result=new AtomicInteger(Integer.MIN_VALUE);
        final AtomicReference<Throwable> error=new AtomicReference<Throwable>();
        Thread producer=new Thread(new Runnable() { public void run() {
            try { result.set(video.frame(header,packet,1,width,height,first,session)); }
            catch (Throwable failure) { error.set(failure); }
        }},"decoder-packet-producer");
        producer.setDaemon(true); producer.start();
        Runnable input=gl.take();
        check(producer.isAlive(),"Native owner was released before input ran");
        try { input.run(); } finally { producer.join(2000); }
        check(!producer.isAlive(),"Native buffer owner left blocked");
        check(error.get() == null,"Frame producer failed: "+error.get());
        check(header.position() == 0 && packet.position() == 0,"Borrowed input buffers were consumed");
        check(get(Video.class,video,"header") == null && get(Video.class,video,"packet") == null,
            "Borrowed buffers retained after native callback returned");
        return result.get();
    }
    private static final class Owner extends Binder {
        final List<String> events=new ArrayList<String>();
        @Override protected boolean onTransact(int code, Parcel data, Parcel reply, int flags) {
            data.enforceInterface(HomeSurface.TOKEN);
            if (code == HomeSurface.REPLACE) {
                events.add(data.readInt()+":replace"); return true;
            }
            events.add(data.readInt()+":"+(data.readInt()!=0)); return true;
        }
        void expect(String... values) {
            check(events.equals(Arrays.asList(values)),"Wrong owner visibility: "+events);
        }
    }
    private Surface register(Owner owner, int serial) throws Exception {
        Surface surface=new Surface();
        check(register(owner,serial,surface),"Surface registration rejected");
        return surface;
    }
    private boolean register(Owner owner, int serial, Surface surface) throws Exception {
        Parcel data=Parcel.obtain();
        try {
            data.writeInterfaceToken(HomeSurface.TOKEN); data.writeInt(serial); data.writeStrongBinder(owner);
            data.writeInt(800); data.writeInt(480); data.writeInt(1); surface.writeToParcel(data,0);
            IBinder service=(IBinder)get(Bridge.class,null,"service");
            return service.transact(1,data,null,0);
        } finally { data.recycle(); }
    }
    private void unavailable(boolean linkage) throws Exception {
        set(Bridge.class,null,"loaded",true);
        DecoderFixture.unavailable=!linkage; DecoderFixture.missingSymbol=linkage;
        gl.take().run();
        check(DecoderFixture.readyCalls == 0 && !(Boolean)get(Video.class,video,"initialized"),
            "Unavailable decoder reported native readiness");
        check(EGL14.initializations == 0,"Graphics allocated before decoder availability was checked");
        status("Software decoder allocation failed");
        long session=start();
        for (int i=0;i<3;i++) check(send(session,true) == -1,"Unavailable decoder accepted frame");
        check(DecoderFixture.creates == 1 && DecoderFixture.live.isEmpty(),"Frame-time allocation loop or leak");
        check(Log.errors == 1,"Unavailable decoder logged repeatedly");
    }
    private void ready() throws Exception {
        set(Bridge.class,null,"loaded",true);
        initialize();
        check(DecoderFixture.readyCalls == 1 && DecoderFixture.creates == 1 && DecoderFixture.destroys == 1,
            "Native readiness did not follow real probe allocation and release");
        check(DecoderFixture.width == 832 && DecoderFixture.height == 720,"Probe missed the CarPlay map bounds");
        check(Log.errors == 0,"Successful initialization logged a failure");
    }
    private void probeRelease() throws Exception {
        set(Bridge.class,null,"loaded",true); DecoderFixture.rejectDestroy=true;
        gl.take().run();
        check(DecoderFixture.readyCalls == 0 && DecoderFixture.destroys == 1,"Failed probe release enabled native receiver");
        check(EGL14.initializations == 0,"Failed probe release continued startup");
        status("Software decoder release failed");
    }
    private void graphics() throws Exception {
        set(Bridge.class,null,"loaded",true); GLES20.failFragment=true;
        gl.take().run();
        check(DecoderFixture.readyCalls == 0 && DecoderFixture.live.isEmpty(),"GL failure enabled receiver or leaked probe");
        check(GLES20.deletedShaders == 2,"Partial shader setup leaked");
        check(EGL14.destroyedSurfaces == 1 && EGL14.destroyedContexts == 1 && EGL14.terminations == 0,
            "Partial graphics startup was not released");
        status("GL initialization failed");
    }
    private void allocation() throws Exception {
        initialize(); long session=start(); DecoderFixture.unavailable=true;
        check(send(session,true) == -1,"Session decoder allocation failure accepted");
        int attempts=DecoderFixture.creates;
        for (int i=0;i<3;i++) check(send(session,true) == -1,"Failed session retried");
        check(attempts == 2 && DecoderFixture.creates == attempts,"Per-frame native allocation loop");
        check(SurfaceTexture.releases == 1 && GLES20.deletedTextures == 1,"Failed setup leaked texture resources");
        check(get(Video.class,video,"decoderSurface") == null && get(Video.class,video,"frames") == null,
            "Failed setup retained Surface resources");
        status("AVC decoder session failed");
    }
    private void decodeError() throws Exception {
        initialize(); long session=start();
        DecoderFixture.results.add(0); DecoderFixture.results.add(-1); DecoderFixture.rejectDestroy=true;
        check(send(session,true) == -1,"Decoder error accepted");
        check("Software AVC decode failed".equals(Log.firstError.getMessage()),"Cleanup masked original decode failure");
        check(DecoderFixture.live.isEmpty() && DecoderFixture.surface.released && SurfaceTexture.releases == 1,
            "Decode error leaked decoder or Surface resources");
        check(send(session,false) == -1 && DecoderFixture.creates == 2,"Bad stream retried every frame");
        status("AVC decoder session failed");
    }
    private void frameTimeout(final boolean started) throws Exception {
        initialize(); Owner owner=new Owner(); register(owner,26); gl.runAll();
        final long session=start();
        final ByteBuffer header=ByteBuffer.wrap(CSD), packet=ByteBuffer.wrap(NAL);
        final AtomicInteger outcome=new AtomicInteger(Integer.MIN_VALUE);
        Thread producer=new Thread(new Runnable() { public void run() {
            outcome.set(video.frame(header,packet,1,800,480,true,session));
        }},"timed-packet");
        producer.setDaemon(true); producer.start();
        Runnable work=gl.take();
        if (started) {
            DecoderFixture.results.add(0); DecoderFixture.results.add(1);
            DecoderFixture.duringDecode=new Runnable() { public void run() {
                try { producer.join(4000); }
                catch (InterruptedException e) { throw new AssertionError(e); }
                check(!producer.isAlive(),"Borrowed frame pinned the caller during a stalled decode");
                check(outcome.get() == -1,"Stalled frame did not fail closed");
            }};
            work.run();
        } else {
            producer.join(4000);
            check(!producer.isAlive(),"Queued frame pinned the caller");
            work.run();
        }
        check(outcome.get() == -1 && !Bridge.active(session),"Timed out frame left its session active");
        check(get(Video.class,video,"header") == null && get(Video.class,video,"packet") == null,
            "Timed out frame retained borrowed input");
        check(DecoderFixture.packets.size() == (started ? 1 : 0) && EGL14.swaps == 0,
            "Expired frame decoded further input or became visible");
        owner.expect();
        gl.runAll();
        check(DecoderFixture.live.isEmpty(),"Timed out frame leaked decoder");
        DecoderFixture.results.clear();
        DecoderFixture.results.add(0); DecoderFixture.results.add(1);
        check(send(start(),true) == 0 && EGL14.swaps == 1,"Healthy later session could not render");
    }

    private void capture() throws Exception {
        context.filesDir=Files.createTempDirectory("homeroute-capture-").toFile();
        File file=new File(context.filesDir,"homeroute-map.cap");
        try {
            initialize();
            long unarmed=start();
            check(send(unarmed,true) == 0 && !file.exists(),"Unarmed decode wrote a capture");
            video.stop(unarmed); gl.runAll();
            SystemProperties.set("sys.ehr.capture","1");
            long armed=start();
            check(send(armed,true) == 0 && SystemProperties.get("sys.ehr.capture").isEmpty(),
                "Capture failed to consume one-shot arm");
            check(SystemProperties.get("sys.ehr.cap").equals("recording") && !file.exists(),
                "Capture did not remain in memory while rendering");
            gl.runDelayed();
            SystemProperties.await("sys.ehr.cap","ready");
            byte[] expected=Files.readAllBytes(file.toPath());
            ByteBuffer records=ByteBuffer.wrap(expected);
            byte[] magic=new byte[8]; records.get(magic);
            check(Arrays.equals(magic,new byte[]{'H','R','C','A','P','0','0','3'}),"Wrong capture signature");
            long firstTime=records.getLong();
            check(firstTime >= 0 && records.getInt() == 1 && records.getInt() == 1,
                "Invalid timestamp, NAL-length width or decoder configure flag");
            check(records.getInt() == CSD.length && records.getInt() == NAL.length,"Invalid capture lengths");
            byte[] config=new byte[CSD.length]; records.get(config);
            check(Arrays.equals(config,CSD),"Captured decoder configuration changed");
            byte[] au=new byte[NAL.length]; records.get(au);
            check(Arrays.equals(au,NAL) && !records.hasRemaining(),"Capture changed the incoming video record");
            check(SystemProperties.get("sys.ehr.cap").equals("ready bytes=47 records=1"),"Missing completed status");
            check(send(armed,false) == 0,"Live decoder did not resume after capture");
            video.stop(armed); gl.runAll();
            SystemProperties.set("sys.ehr.capture","1");
            long next=start();
            check(send(next,true) == 0,"Existing capture blocked live decoding");
            check(SystemProperties.get("sys.ehr.cap").equals("exists") &&
                Arrays.equals(expected,Files.readAllBytes(file.toPath())),"Existing capture was modified");
            video.stop(next); gl.runAll();
            Files.delete(file.toPath());
            SystemProperties.set("sys.ehr.capture","1");
            Capture cap=Capture.arm(context);
            ByteBuffer chunk=ByteBuffer.allocateDirect(2*1024*1024);
            try {
                for (int i=0;i<4;++i) { cap.stage(ByteBuffer.wrap(CSD),chunk,1,i==0); cap.finishIfBounded(); }
                SystemProperties.await("sys.ehr.cap","ready");
                check(file.length()==8+3L*(24+CSD.length+chunk.capacity()),"Capture exceeded byte budget or split a record");
                check(SystemProperties.get("sys.ehr.cap").endsWith("records=3"),"Size-limited capture stayed open");
            } finally { cap.run(); }
            Files.delete(file.toPath());
            context.failWrite=true;
            SystemProperties.set("sys.ehr.capture","1");
            Capture refused=Capture.arm(context);
            refused.stage(ByteBuffer.wrap(CSD),ByteBuffer.wrap(NAL),1,true);
            refused.run();
            SystemProperties.await("sys.ehr.cap","error");
            check(!file.exists(),"Failed capture left a private partial file behind");
        } finally {
            Files.deleteIfExists(file.toPath());
            Files.deleteIfExists(context.filesDir.toPath());
        }
    }

    private void calibration(final boolean liveFrameFirst) throws Exception {
        initialize(); Owner owner=new Owner(); register(owner,27); gl.runAll();
        long session=start();
        DecoderFixture.results.add(0); DecoderFixture.results.add(2);
        check(send(session,true) == 0,"Calibration frame rejected");
        owner.expect("27:true");
        check(SystemProperties.values.get("sys.ehr.render").startsWith("calibration"),"Calibrated swap not observed");
        if (liveFrameFirst) {
            DecoderFixture.results.add(1);
            check(send(session,false) == 0,"Live map did not resume");
            gl.runDelayed();
            owner.expect("27:true");
            check(DecoderFixture.calibrationEnds == 0,"Stale calibration timer hid live map");
        } else {
            gl.runDelayed();
            owner.expect("27:true","27:false");
            check(DecoderFixture.calibrationEnds == 1,"Calibration timeout did not end synthetic frames");
            DecoderFixture.results.add(1);
            check(send(session,false) == 0,"Live map did not recover after timeout");
            owner.expect("27:true","27:false","27:true");
        }
        check(SystemProperties.values.get("sys.ehr.render").startsWith("swap-ok"),"Live swap status not restored");
    }

    private void frames() throws Exception {
        initialize(); Owner owner=new Owner(); register(owner,7); gl.runAll(); long session=start();
        DecoderFixture.results.add(0); DecoderFixture.results.add(1); DecoderFixture.results.add(1);
        check(send(session,true) == 0,"First frame rejected");
        ByteBuffer staging=DecoderFixture.buffer;
        check(send(session,false) == 0,"Second frame rejected");
        check(staging == DecoderFixture.buffer && staging.isDirect(),"Direct staging allocated per frame");
        check(DecoderFixture.packets.size() == 3 && Arrays.equals(DecoderFixture.packets.get(0),CSD),
            "Initial SPS/PPS framing changed or repeated");
        byte[] expected={0,0,0,1,0x65,0x22};
        check(Arrays.equals(DecoderFixture.packets.get(1),expected) && Arrays.equals(DecoderFixture.packets.get(2),expected),
            "Length-prefixed frame was not converted to exact Annex B");
        check(SurfaceTexture.updates == 2 && DecoderFixture.outstanding == 0 && EGL14.swaps == 2,
            "Posted output not consumed synchronously exactly once");
        owner.expect("7:true");
        video.stop(session); gl.runAll();
        check(DecoderFixture.live.isEmpty() && DecoderFixture.surface.released,"Session stop leaked decoder resources");
        owner.expect("7:true","7:false");
    }
    private void race(final boolean replaceSession) throws Exception {
        initialize(); final Owner old=new Owner(), next=new Owner();
        final Surface first=register(old,8); gl.runAll(); final long session=start();
        DecoderFixture.results.add(0); DecoderFixture.results.add(1);
        check(send(session,true) == 0,"Initial frame rejected"); old.expect("8:true");
        final long[] nextSession={session};
        DecoderFixture.duringDecode=new Runnable() { public void run() {
            try {
                if (replaceSession) { Bridge.ended(); nextSession[0]=start(); }
                register(next,9);
            } catch (Exception error) { throw new AssertionError(error); }
        }};
        DecoderFixture.results.add(1);
        check(send(session,false) == (replaceSession ? -1 : 0),"Wrong result after session/target replacement");
        check(EGL14.swaps == 1,"In-flight old frame swapped after ownership changed");
        old.expect("8:true","8:false"); next.expect();
        gl.runAll();
        check(first.released,"Replaced target was not released");
        if (replaceSession) {
            next.expect();
            check(DecoderFixture.live.isEmpty(),"Old decoder survived delayed session stop");
            DecoderFixture.results.add(0); DecoderFixture.results.add(1);
            check(send(nextSession[0],true) == 0,"New session did not recover independently");
        }
        next.expect("9:true"); old.expect("8:true","8:false");
        check(EGL14.swaps == 2,"Replacement target did not receive current-session frame");
    }
    private void release() throws Exception {
        initialize(); long session=start(); check(send(session,true) == 0,"Initial buffered frame rejected");
        Surface surface=DecoderFixture.surface; DecoderFixture.rejectDestroy=true;
        video.stop(session); gl.runAll();
        check(surface.released && SurfaceTexture.releases == 1 && GLES20.deletedTextures == 1,
            "Native release failure skipped Surface/texture cleanup");
        check((Long)get(Video.class,video,"decoder") == 0 && DecoderFixture.live.isEmpty(),"Released handle retained");
        video.stop(session); gl.runAll();
        check(DecoderFixture.destroys == 2 && Log.errors == 1,"Failed release repeated or diagnostic lost");
    }
    private void glError(boolean latch) throws Exception {
        initialize(); Owner owner=new Owner(); register(owner,10); gl.runAll(); long session=start();
        DecoderFixture.results.add(0); DecoderFixture.results.add(1);
        check(send(session,true) == 0,"Initial frame rejected");
        owner.expect("10:true");
        if (latch) GLES20.latchError=0x502; else GLES20.drawError=0x502;
        DecoderFixture.results.add(1);
        check(send(session,false) == -1,"GL failure reported successful output");
        check(EGL14.swaps == 1,"GL-failed output was swapped");
        owner.expect("10:true","10:false");
        status((latch ? "GL texture latch" : "GL draw")+" 0x502 failed");
        check("failed".equals(SystemProperties.values.get("sys.ehr.render")),"Missing retained render failure");
        check(DecoderFixture.live.isEmpty() && DecoderFixture.surface.released,"GL error leaked decoder resources");
        check(send(session,false) == -1 && DecoderFixture.creates == 2,"GL-failed session retried");
    }
    private void windowFailure(String operation, int error, boolean race) throws Exception {
        initialize(); final Owner owner=new Owner(), next=new Owner();
        final Surface first=register(owner,12); gl.runAll(); final long session=start();
        DecoderFixture.results.add(0); DecoderFixture.results.add(1);
        check(send(session,true) == 0,"Initial frame rejected"); owner.expect("12:true");
        long handle=(Long)get(Video.class,video,"decoder");
        String stage;
        if ("create".equals(operation)) {
            stage="Home surface"; EGL14.createError=error;
            register(next,13); gl.runAll();
        } else {
            stage="bind".equals(operation) ? "Home context" : "Home frame swap";
            if ("bind".equals(operation)) EGL14.bindError=error; else EGL14.swapError=error;
            if (race) EGL14.duringSwap=new Runnable() { public void run() {
                try { register(next,13); }
                catch (Exception failure) { throw new AssertionError(failure); }
            }};
            DecoderFixture.results.add(1);
            check(send(session,false) == (error == EGL14.EGL_CONTEXT_LOST ? -1 : 0),
                "Wrong packet result for window failure");
        }
        owner.expect("12:true","12:false");
        if (error == EGL14.EGL_BAD_ALLOC) {
            next.expect("13:replace");
            next.events.clear();
        } else next.expect();
        status(stage+" 0x"+Integer.toHexString(error)+" failed");
        if (error == EGL14.EGL_CONTEXT_LOST) {
            check(DecoderFixture.live.isEmpty(),"Fatal context loss retained decoder");
            check(send(session,false) == -1,"Fatal context loss retried decoding");
            check(EGL14.swaps == 1,"Fatal output became visible");
            return;
        }
        check((Long)get(Video.class,video,"decoder") == handle && DecoderFixture.live.contains(handle),
            "Temporary window loss discarded decoder references");
        check(SystemProperties.values.get("sys.ehr.render").startsWith("waiting-target"),
            "Lost window did not wait for replacement");
        check(EGL14.swaps == 1,"Lost window was presented");
        // Keep consuming the same stream with no Home window, then reopen while the phone is idle.
        if (!race) {
            DecoderFixture.results.add(1);
            check(send(session,false) == 0,"Hidden Home stopped consuming video");
            check(EGL14.swaps == 1 && DecoderFixture.outstanding == 0,"Hidden frame was not consumed off-screen");
            check(!SystemProperties.values.get("sys.ehr.java").isEmpty(),"Hidden progress erased the failure");
            register(next,14);
        }
        gl.runAll();
        next.expect(race ? "13:true" : "14:true");
        check(first.released && EGL14.swaps == 2,"Replacement Home did not receive the cached frame");
        check((Long)get(Video.class,video,"decoder") == handle && DecoderFixture.creates == 2,
            "Recovery allocated another decoder or needed another keyframe");
        check("".equals(SystemProperties.values.get("sys.ehr.java")),"Successful presentation retained current failure");
        DecoderFixture.results.add(1);
        check(send(session,false) == 0 && EGL14.swaps == 3,"Live video did not resume after replacement");
    }

    private void allocationReconnect(boolean disconnect) throws Exception {
        initialize();
        Owner owner=new Owner();
        long session=start();
        EGL14.createError=EGL14.EGL_BAD_ALLOC;
        register(owner,10); gl.runAll();
        owner.expect("10:replace");
        EGL14.createError=EGL14.EGL_BAD_ALLOC;
        register(owner,11); gl.runAll();
        owner.expect("10:replace","11:replace");
        EGL14.createError=EGL14.EGL_BAD_ALLOC;
        DecoderFixture.results.add(0); DecoderFixture.results.add(1);
        check(send(session,true) == 0,"Missing Home window blocked initial video");
        DecoderFixture.results.add(1);
        check(send(session,false) == 0 && EGL14.swaps == 0,"Retried failed allocation per frame");
        if (disconnect) Bridge.ended(); else Bridge.stopped(session);
        gl.runAll();
        long next=start();
        DecoderFixture.results.add(0); DecoderFixture.results.add(1);
        check(send(next,true) == 0 && EGL14.swaps == 1,"Reconnect left Home stranded");
        owner.expect("10:replace","11:replace","11:replace","11:true");
        check(EGL14.initializations == 1 && EGL14.primaryAlive,"Window retry rebuilt shared graphics");
    }

    private void targetBindFailure() throws Exception {
        initialize(); Owner old=new Owner(), next=new Owner();
        Surface first=register(old,15); gl.runAll(); long session=start();
        DecoderFixture.results.add(0); DecoderFixture.results.add(1);
        check(send(session,true) == 0,"Initial frame rejected");
        EGL14.pbufferError=EGL14.EGL_CONTEXT_LOST;
        Surface replacement=register(next,16); gl.runAll();
        check(first.released,"Failed context binding leaked the previous Home target");
        check(DecoderFixture.live.isEmpty(),"Context failure retained the decoder");
        old.expect("15:true","15:false"); next.expect();
        status("EGL pbuffer context 0x300e failed");
        Parcel detach=Parcel.obtain();
        try {
            detach.writeInterfaceToken(HomeSurface.TOKEN); detach.writeStrongBinder(next);
            IBinder service=(IBinder)get(Bridge.class,null,"service");
            check(service.transact(2,detach,null,0),"Replacement detach rejected");
        } finally { detach.recycle(); }
        gl.runAll();
        check(replacement.released,"Failed context binding orphaned the incoming Home target");
        check(get(Video.class,video,"target") == null,"Detached target retained");
    }

    private void detach(Owner owner) throws Exception {
        requestFactoryDetach(owner);
        gl.runAll();
    }

    private void requestFactoryDetach(Owner owner) throws Exception {
        Parcel data=Parcel.obtain();
        try {
            data.writeInterfaceToken(HomeSurface.TOKEN); data.writeStrongBinder(owner);
            check(((IBinder)get(Bridge.class,null,"service")).transact(2,data,null,0),"Detach rejected");
        } finally { data.recycle(); }
    }

    private void contextBeforePacket() throws Exception {
        initialize(); long session=start(); Owner owner=new Owner();
        EGL14.pbufferError=EGL14.EGL_CONTEXT_LOST;
        Surface target=register(owner,19); gl.runAll();
        check(send(session,true) == -1 && EGL14.initializations == 1 && DecoderFixture.creates == 1,
            "Context loss before first packet retried the same active session");
        DecoderFixture.results.add(0); DecoderFixture.results.add(1);
        long next=start();
        check(send(next,true) == 0 && EGL14.initializations == 1 && EGL14.displayReferences == 2 && EGL14.swaps == 1,
            "Later session did not recover a context lost before first packet");
        owner.expect("19:true");
        video.stop(next); gl.runAll(); detach(owner);
        check(target.released,"Recovered pre-packet target leaked");
    }

    private void contextLoss(String operation, String recovery) throws Exception {
        initialize(); Owner owner=new Owner(), next=new Owner();
        Surface target=register(owner,20); gl.runAll(); long session=start();
        DecoderFixture.results.add(0); DecoderFixture.results.add(1);
        check(send(session,true) == 0,"Initial context did not present");
        Object oldContext=get(Video.class,video,"context");
        Surface oldDecoderSurface=DecoderFixture.surface;
        if ("create".equals(operation)) {
            EGL14.createError=EGL14.EGL_CONTEXT_LOST;
            Surface oldTarget=target;
            target=register(next,21); gl.runAll();
            check(oldTarget.released,"Context loss during replacement leaked old target");
            owner=next;
        } else {
            if ("pbuffer".equals(operation)) EGL14.pbufferError=EGL14.EGL_CONTEXT_LOST;
            else if ("bind".equals(operation)) EGL14.bindError=EGL14.EGL_CONTEXT_LOST;
            else EGL14.swapError=EGL14.EGL_CONTEXT_LOST;
            DecoderFixture.results.add(1);
            check(send(session,false) == -1,"Context loss accepted output");
        }
        check(EGL14.lost.contains(oldContext),"Fixture did not permanently invalidate the original context");
        check(EGL14.contexts.isEmpty() && EGL14.surfaces.isEmpty(),"Lost private EGL resources survived");
        check(GLES20.programs.isEmpty() && GLES20.textures.isEmpty()
                && GLES20.reclaimedPrograms == 1 && GLES20.reclaimedTextures == 1,
            "Lost-context GL objects were not reclaimed with their owning context");
        check(EGL14.terminations == 0 && EGL14.primaryAlive,"Private recovery terminated the shared primary display");
        check(oldDecoderSurface.released && DecoderFixture.live.isEmpty() && !target.released,
            "Context loss leaked decoder resources or released the still-owned Home target");
        int allocations=DecoderFixture.creates, initializations=EGL14.initializations;
        for (int i=0;i<3;i++) check(send(session,true) == -1,"Failed session was restarted");
        check(DecoderFixture.creates == allocations && EGL14.initializations == initializations && EGL14.swaps == 1,
            "Failed session reconstructed or presented again");

        if ("replace".equals(recovery)) {
            Surface previous=target;
            owner=new Owner(); target=register(owner,22); gl.runAll();
            check(previous.released && !target.released,"Recovery target replacement has wrong ownership");
        } else if ("detach".equals(recovery)) {
            detach(owner);
            check(target.released && get(Video.class,video,"target") == null,"Detached recovery target retained");
        }

        session=start();
        if ("failed".equals(recovery)) {
            GLES20.failLink=true;
            check(send(session,true) == -1,"Failed reconstruction accepted a packet");
            check(EGL14.contexts.isEmpty() && EGL14.surfaces.isEmpty() && GLES20.programs.isEmpty(),
                "Partial reconstruction leaked private graphics");
            check(GLES20.deletedPrograms == 1,"Valid partial reconstruction program was not explicitly deleted");
            int attempts=EGL14.destroyedContexts;
            check(send(session,true) == -1 && EGL14.destroyedContexts == attempts,
                "Failed reconstruction repeated every packet");
            check(!target.released,"Failed reconstruction abandoned the Home owner");
            GLES20.failLink=false;
            session=start();
        }
        DecoderFixture.results.add(0); DecoderFixture.results.add(1);
        if ("allocation".equals(recovery)) EGL14.createError=EGL14.EGL_BAD_ALLOC;
        check(send(session,true) == 0,"Later session did not reconstruct private graphics");
        check(get(Video.class,video,"context") != oldContext && EGL14.contexts.size() == 1
                && DecoderFixture.live.size() == 1,"Recovery reused a permanently lost context");
        if ("allocation".equals(recovery)) {
            check(EGL14.swaps == 1 && owner.events.get(owner.events.size()-1).endsWith(":replace"),
                "Window failure during reconstruction did not request a new target");
            Surface previous=target;
            target=register(owner,23); gl.runAll();
            check(previous.released && (Boolean)get(Bridge.class,null,"showing"),
                "Reconstructed graphics could not present on replacement Home");
        } else if ("detach".equals(recovery)) {
            check(EGL14.swaps == 1,"Detached Home received recovered output");
            owner=new Owner(); target=register(owner,23); gl.runAll();
            owner.expect("23:true");
        } else {
            check(!target.released,"Presentation released its current Home target");
            check((Boolean)get(Bridge.class,null,"showing"),"Recovered output did not reveal overlay");
        }
        check(EGL14.swaps == 2 && EGL14.terminations == 0 && EGL14.primaryAlive,
            "Recovery did not present exactly once or disturbed primary display");
        for (int cycle=0;cycle<3;cycle++) {
            Object previousContext=get(Video.class,video,"context");
            EGL14.swapError=EGL14.EGL_CONTEXT_LOST;
            DecoderFixture.results.add(1);
            check(send(session,false) == -1,"Repeated context loss accepted a frame");
            session=start();
            DecoderFixture.results.add(0); DecoderFixture.results.add(1);
            check(send(session,true) == 0 && get(Video.class,video,"context") != previousContext,
                "Repeated recovery did not reconstruct its private context");
            check(EGL14.swaps == 3+cycle && EGL14.initializations == 1 && EGL14.displayReferences == 2
                    && EGL14.terminations == 0 && EGL14.primaryAlive,
                "Repeated recovery accumulated display references or disturbed primary rendering");
        }
        video.stop(session); gl.runAll();
        check(GLES20.textures.isEmpty() && DecoderFixture.live.isEmpty(),
            "Recovered decoder did not release its private texture");
        detach(owner);
        check(target.released,"Recovered target was not released on detach");
    }

    private void fatalGraphics(String operation) throws Exception {
        initialize(); Owner owner=new Owner(); Surface target=register(owner,24);
        gl.runAll(); long session=start();
        DecoderFixture.results.add(0); DecoderFixture.results.add(1);
        check(send(session,true) == 0,"Initial graphics did not present");
        Object oldContext=get(Video.class,video,"context");
        Surface decoderTarget=DecoderFixture.surface;
        boolean lost=operation.startsWith("lost-");
        if ("window".equals(operation)) {
            EGL14.createError=0x3005; // EGL_BAD_CONFIG is not a temporary window failure.
            Surface oldTarget=target;
            owner=new Owner(); target=register(owner,25); gl.runAll();
            check(oldTarget.released,"Fatal window allocation leaked replaced target");
        } else {
            if ("texture".equals(operation)) SurfaceTexture.rejectUpdate=true;
            else if (operation.endsWith("latch")) GLES20.latchError=lost ? 0x0507 : 0x0502;
            else GLES20.drawError=lost ? 0x0507 : 0x0502;
            DecoderFixture.results.add(1);
            check(send(session,false) == -1,"Fatal graphics error accepted output");
        }
        check(DecoderFixture.live.isEmpty() && decoderTarget.released && !target.released,
            "Fatal graphics cleanup leaked decoder or released owned Home target");
        check(EGL14.contexts.isEmpty() && EGL14.surfaces.isEmpty()
                && GLES20.programs.isEmpty() && GLES20.textures.isEmpty(),
            "Fatal graphics left unusable private resources");
        check(!((Boolean)get(Bridge.class,null,"showing")) && EGL14.swaps == 1,
            "Fatal graphics retained visible overlay");
        if (lost) {
            check(EGL14.lost.contains(oldContext) && GLES20.deletedTextures == 0
                    && GLES20.deletedPrograms == 0 && GLES20.reclaimedTextures == 1
                    && GLES20.reclaimedPrograms == 1,"GL context loss issued GL deletes or leaked context-owned objects");
        } else {
            check(GLES20.deletedTextures == 1 && GLES20.deletedPrograms == 1,
                "Live private GL objects were not deleted after fatal graphics error");
        }
        int destroyed=EGL14.destroyedContexts;
        SurfaceTexture.rejectUpdate=false; GLES20.latchError=0; GLES20.drawError=0;
        check(send(session,true) == -1 && EGL14.destroyedContexts == destroyed && DecoderFixture.creates == 2,
            "Fatal graphics retried the same session");
        session=start();
        DecoderFixture.results.add(0); DecoderFixture.results.add(1);
        check(send(session,true) == 0 && EGL14.swaps == 2
                && get(Video.class,video,"context") != oldContext,
            "Later session did not reconstruct and present after fatal graphics");
        check((Boolean)get(Bridge.class,null,"showing") && !target.released
                && "".equals(SystemProperties.values.get("sys.ehr.java")),
            "Recovered output did not restore visibility and clear the current error");
        check(EGL14.initializations == 1 && EGL14.displayReferences == 2
                && EGL14.terminations == 0 && EGL14.primaryAlive,
            "Fatal graphics recovery changed shared-display ownership");
        video.stop(session); gl.runAll(); detach(owner);
        check(target.released && DecoderFixture.live.isEmpty() && GLES20.textures.isEmpty(),
            "Recovered graphics leaked decoder or target on stop");
    }

    private void partialGraphics(String operation) throws Exception {
        if ("initialize".equals(operation)) EGL14.rejectInitialize=true;
        else if ("context".equals(operation)) EGL14.contextError=0x3003;
        else if ("pbuffer".equals(operation)) EGL14.pbufferCreateError=0x3003;
        else GLES20.failLink=true;
        gl.take().run();
        check(!(Boolean)get(Video.class,video,"initialized") && DecoderFixture.readyCalls == 0,
            "Partial EGL initialization reported readiness");
        check(EGL14.contexts.isEmpty() && EGL14.surfaces.isEmpty() && GLES20.programs.isEmpty(),
            "Partial EGL initialization leaked owned objects");
        check(EGL14.terminations == 0 && EGL14.primaryAlive,"Partial initialization terminated the shared display");
        if ("initialize".equals(operation)) {
            check(get(Video.class,video,"display") == null && EGL14.displayReferences == 1,
                "Failed initialization retained an uninitialized display");
        } else {
            check(get(Video.class,video,"display") != null && EGL14.displayReferences == 2,
                "Partial setup lost its single process-lifetime display initialization");
        }
        if ("program".equals(operation)) check(GLES20.deletedPrograms == 1,"Partial program not deleted");
        status("GL initialization failed");
    }

    private void dimensions() throws Exception {
        initialize();
        check(send(start(),true,832,720) == 0 && DecoderFixture.width == 832 && DecoderFixture.height == 720,
            "Advertised decoder dimensions were not passed to JNI");
        check(send(start(),true,320,240) == 0 && DecoderFixture.width == 320 && DecoderFixture.height == 240,
            "Per-stream decoder dimensions were not passed to JNI");
        int allocations=DecoderFixture.creates;
        int[][] invalid={{0,720},{832,0},{-1,480},{800,-1},{833,720},{832,721},{1920,1080},
            {831,720},{832,719},{1,480},{800,1}};
        for (int[] size:invalid) {
            long session=start();
            check(send(session,true,size[0],size[1]) == -1,"Invalid decoder dimensions accepted");
            check(send(session,true,800,480) == -1,"Rejected stream retried with different dimensions");
        }
        check(DecoderFixture.creates == allocations && DecoderFixture.live.isEmpty(),
            "Unbounded packet allocated native decoder or left prior decoder alive");
    }

    private void diagnostics() throws Exception {
        initialize();
        check("waiting-frame".equals(SystemProperties.values.get("sys.ehr.render")),"Missing no-frame stage");
        SystemProperties.values.put("sys.ehr.java","retained failure");
        long session=start();
        DecoderFixture.results.add(0); DecoderFixture.results.add(1);
        check(send(session,true) == 0,"Targetless decoded frame rejected");
        List<String> stages=SystemProperties.writes.get("sys.ehr.render");
        check(stages.contains("frame-posted") && stages.contains("texture-latched;ts=nonzero"),
            "Posted and texture-latched stages were indistinguishable");
        check("waiting-target;ts=nonzero".equals(SystemProperties.values.get("sys.ehr.render")),
            "Missing-target stage was not retained");
        Owner owner=new Owner(); register(owner,11); gl.runAll();
        check("swap-ok;ts=nonzero".equals(SystemProperties.values.get("sys.ehr.render")),"Swap stage missing");
        DecoderFixture.results.add(1);
        check(send(session,false) == 0,"Unchanged timestamp suppressed a real frame");
        check("swap-ok;ts=nonzero,same".equals(SystemProperties.values.get("sys.ehr.render")),
            "Unchanged timestamp observation missing");
        int writes=stages.size();
        for (int i=0;i<4;i++) {
            DecoderFixture.results.add(1);
            check(send(session,false) == 0,"Repeated-timestamp frame suppressed");
        }
        check(stages.size() == writes,"Steady frames spammed retained properties");
        SurfaceTexture.timestamp=2; DecoderFixture.results.add(1);
        check(send(session,false) == 0,"Changed-timestamp frame rejected");
        check("swap-ok;ts=nonzero,same,changed".equals(SystemProperties.values.get("sys.ehr.render")),
            "Changed timestamp observation missing");
        check(EGL14.swaps == 7,"Timestamp observations changed rendering");
        check("".equals(SystemProperties.values.get("sys.ehr.java")),
            "Successful output did not clear the current failure");
        check(SystemProperties.writes.get("sys.ehr.java").size() == 1,"Steady frames rewrote the error marker");
        video.stop(session); gl.runAll();
        check("waiting-frame".equals(SystemProperties.values.get("sys.ehr.render")),"Stopped renderer status stale");
    }

    static final List<Integer> latched=new ArrayList<Integer>();
    private static int refusedFocus;

    static boolean focus(int ticket, boolean resume) {
        int request=resume ? -ticket : ticket;
        DecoderFixture.focus.add(request);
        return request!=refusedFocus;
    }

    private static void expectFocus(Integer... expected) {
        check(DecoderFixture.focus.equals(Arrays.asList(expected)),"Unexpected focus requests: "+DecoderFixture.focus);
    }

    private static void expectPressure(int peak, int nearFull) {
        Bridge.aaPrimaryFocus(2);
        String snapshot=Log.lastInfo+" ";
        check(snapshot.contains(" peak="+peak+" ") && snapshot.contains(" nearFull="+nearFull+" "),
            "Wrong AA slot pressure: "+snapshot);
    }

    private static void overflow(ByteBuffer idr, ByteBuffer delta, int loss) {
        check(Bridge.aaFrame(idr,loss-8),"Initial picture refused");
        for (int i=loss-7;i<loss;i++)
            check(Bridge.aaFrame(delta,i),"Burst refused before all eight slots were used");
        check(!Bridge.aaFrame(delta,loss),"Full queue accepted a ninth frame");
    }

    private static void androidAutoRecovery(String scenario) throws Exception {
        Context context=new Context();
        Bridge.bootAa(context);
        Video video=(Video)get(Bridge.class,null,"video");
        Handler gl=(Handler)get(Video.class,video,"gl");
        gl.runAll();
        check(Bridge.bootAa(context),"AA did not initialize");
        ByteBuffer idr=ByteBuffer.wrap(new byte[]{0,0,1,0x65,0x22});
        ByteBuffer delta=ByteBuffer.wrap(new byte[]{0,0,1,0x41,0x33});
        Bridge.aaStarted();
        overflow(idr,delta,9);
        if ("aa-replaced".equals(scenario)) {
            Bridge.aaStopped();
            Bridge.aaStarted();
            gl.runAll();
            gl.advance(30000);
            expectFocus();
            check(!gl.hasDelayed(),"Replaced session armed recovery");
            return;
        }
        gl.runAll();
        expectFocus(9);
        if ("aa-retry".equals(scenario)) {
            Bridge.aaStopped();
            refusedFocus=-9; // Native already resumed on STOP.
            gl.advance(999);
            expectFocus(9);
            gl.advance(1);
            expectFocus(9,-9);
            gl.advance(8999);
            expectFocus(9,-9);
            gl.advance(1);
            expectFocus(9,-9,9); // No START or data.
            refusedFocus=0;
            gl.advance(1000);
            expectFocus(9,-9,9,-9);
            Bridge.aaStarted();
            check(!Bridge.aaFrame(delta,10),"Delta accepted without a new keyframe");
            gl.advance(8999);
            expectFocus(9,-9,9,-9);
            gl.advance(1);
            expectFocus(9,-9,9,-9,9);
            gl.advance(1000);
            gl.advance(60000);
            expectFocus(9,-9,9,-9,9,-9);
            check(!gl.hasDelayed() && latched.isEmpty(),"Recovery kept polling or treated a delta as success");
            return;
        }

        gl.advance(1000);
        check(Bridge.aaFrame(idr,10),"Replacement keyframe refused");
        gl.runAll(); // Decoder accepted input but posted nothing.
        check(latched.isEmpty(),"Queued input was mistaken for a picture");
        gl.advance(9000);
        expectFocus(9,-9,9);
        DecoderFixture.results.add(1);
        check(Bridge.aaFrame(delta,11),"Hidden picture refused");
        gl.runAll();
        check(EGL14.swaps==0 && latched.equals(Arrays.asList(11)),"Hidden latch did not identify its picture");
        DecoderFixture.results.add(1);
        check(Bridge.aaFrame(delta,12),"Next hidden picture refused");
        gl.runAll();
        check(latched.equals(Arrays.asList(11,12)),"Missing hidden picture");
        overflow(idr,delta,21);
        gl.runAll();
        check(Bridge.aaFrame(idr,22),"IDR refused during throttle");
        gl.runAll();
        check(latched.equals(Arrays.asList(11,12)),"No-output IDR reported a stale picture during throttle");
        gl.advance(1000);
        expectFocus(9,-9,9,-9); // The latch must not cancel a pending resume.
        gl.advance(8999);
        expectFocus(9,-9,9,-9);
        gl.advance(1);
        expectFocus(9,-9,9,-9,21); // New stall, still subject to the global rate limit.
        gl.advance(1000);
        refusedFocus=21; // Endpoint closed before the timer fired.
        gl.advance(9000);
        gl.advance(30000);
        expectFocus(9,-9,9,-9,21,-21,21);
        check(!gl.hasDelayed(),"Rejected retry scheduled more work");
    }

    private static void androidAuto(boolean configChange) throws Exception {
        Method boot=Bridge.class.getMethod("bootAa",Context.class);
        IBinder cp=new Binder();
        ServiceManager.service=cp;
        check(!(Boolean)boot.invoke(null,new Context()),"AA advertised before the renderer warmed up");
        Video video=(Video)get(Bridge.class,null,"video");
        Handler gl=(Handler)get(Video.class,video,"gl");
        gl.runAll();
        check((Boolean)boot.invoke(null,new Context()),"AA renderer did not become available");
        IBinder aa=ServiceManager.checkService("homeroutes.aa");
        check(aa != null && aa != cp && ServiceManager.checkService("homeroutes") == cp,
            "GPM did not publish its own separate surface service");
        check(DecoderFixture.loads == 1 && DecoderFixture.initializations == 0 && DecoderFixture.readyCalls == 0,
            "GPM initialized the CarPlay receiver");
        check(DecoderFixture.width == 800 && DecoderFixture.height == 480,"Probe missed the GPM map bounds");

        Owner owner=new Owner();
        Surface target=new Surface();
        Parcel data=Parcel.obtain();
        try {
            data.writeInterfaceToken(HomeSurface.TOKEN);
            data.writeInt(73); data.writeStrongBinder(owner);
            data.writeInt(832); data.writeInt(720); data.writeInt(1); target.writeToParcel(data,0);
            check(aa.transact(1,data,null,0),"AA surface rejected");
        } finally { data.recycle(); }
        gl.runAll();
        byte[] config={0,0,1,0x67,0x42,0,0,0,1,0x68,0x12};
        byte[] idr={0,0,1,0x65,0x22};
        byte[] delta={0,0,0,1,0x41,0x33};
        ByteBuffer borrowed=ByteBuffer.allocateDirect(config.length+2);
        borrowed.put((byte)99).put(config).put((byte)98);
        borrowed.position(1); borrowed.limit(1+config.length);
        Bridge.aaConfig(borrowed.asReadOnlyBuffer());
        borrowed.put(1,(byte)99); // The native owner may overwrite these bytes after JNI returns.
        gl.runAll();
        check(DecoderFixture.packets.isEmpty(),"Config decoded before the auxiliary stream started");
        Bridge.aaStarted();
        Bridge.aaConfig(ByteBuffer.allocate(65537));
        ByteBuffer tooLarge=ByteBuffer.allocate(2*1024*1024+1);
        tooLarge.put(idr).position(0);
        check(!Bridge.aaFrame(tooLarge,1),"Oversized frame held a credit");
        gl.runAll();
        check(DecoderFixture.packets.isEmpty(),"Oversized AA input reached the codec");

        byte[] expected=ByteBuffer.allocate(config.length+idr.length).put(config).put(idr).array();
        borrowed.clear(); borrowed.put((byte)99).put(idr).put((byte)98);
        borrowed.position(1); borrowed.limit(1+idr.length);
        ByteBuffer view=borrowed.asReadOnlyBuffer();
        DecoderFixture.results.add(1);
        check(Bridge.aaFrame(view,2),"First AA picture refused");
        check(view.position() == 1 && view.limit() == 1+idr.length,"AA consumed the borrowed view");
        borrowed.put(1,(byte)99);
        check(DecoderFixture.packets.isEmpty() && DecoderFixture.credits.isEmpty(),
            "Router waited for decode or acknowledged borrowed input early");
        gl.runAll();
        check(DecoderFixture.width == 800 && DecoderFixture.height == 480,"AA decoder lost its fixed bounds");
        check(DecoderFixture.packets.size() == 1 && Arrays.equals(expected,DecoderFixture.packets.get(0)),
            "AA altered Annex B, used stale native storage, or queued an extra picture");
        check(DecoderFixture.credits.equals(Arrays.asList(2)) && DecoderFixture.outstanding==0,
            "First credit was not returned after consuming the texture");
        check(Arrays.equals(new int[]{0,110,832,499},GLES20.viewport) && GLES20.colorClears == 1,
            "AA picture was stretched, cropped, or did not clear the letterbox");
        owner.expect("73:true");

        for (int i=3;i<=10;i++) {
            DecoderFixture.results.add(1);
            check(Bridge.aaFrame(ByteBuffer.wrap(delta),i),"Dependent picture rejected after credit return");
            gl.runAll();
            check(DecoderFixture.credits.get(i-2)==i && Arrays.equals(delta,DecoderFixture.packets.get(i-2)),
                "Lost or reordered a dependent picture after the logo");
        }
        check(EGL14.swaps==9,"AA froze at the first keyframe");
        Bridge.aaPrimaryFocus(2);
        DecoderFixture.results.add(1);
        DecoderFixture.results.add(1);
        byte[] next={0,0,1,0x41,0x44};
        DecoderFixture.duringDecode=() -> {
            check(Bridge.aaFrame(ByteBuffer.wrap(next),12),"Frame arriving during a swap was lost");
            next[4]=0;
        };
        check(Bridge.aaFrame(ByteBuffer.wrap(delta),11),"Native focus stopped the Home stream");
        gl.runAll();
        check(EGL14.swaps==11 && DecoderFixture.packets.get(10)[4]==0x44 &&
            DecoderFixture.credits.subList(9,11).equals(Arrays.asList(11,12)) && DecoderFixture.focus.isEmpty(),
            "Burst corrupted borrowed input, reordered credits or triggered unnecessary recovery");
        for (int i=20;i<28;i++)
            check(Bridge.aaFrame(ByteBuffer.wrap(delta),i),"Burst during a slow picture broke the reference chain");
        if (configChange) {
            Bridge.aaConfig(ByteBuffer.wrap(config));
            check(!Bridge.aaFrame(ByteBuffer.wrap(delta),28),"Decoded delta after new config");
        }
        int loss=configChange ? 29 : 28;
        check(!Bridge.aaFrame(ByteBuffer.wrap(configChange ? idr : delta),loss),"Overflow overwrote a pending picture");
        expectPressure(8,configChange ? 4 : 3);
        gl.runAll();
        owner.expect("73:true","73:false");
        gl.advance(999);
        expectFocus(loss);
        gl.advance(1);
        check(DecoderFixture.credits.subList(11,19).equals(Arrays.asList(20,21,22,23,24,25,26,27)),
            "Queued burst was reordered or lost a credit");
        check(DecoderFixture.focus.equals(Arrays.asList(loss,-loss)),"Lost reference did not cycle auxiliary focus once");
        check(!Bridge.aaFrame(ByteBuffer.wrap(delta),13),"Broken reference chain decoded after an overrun");
        DecoderFixture.results.add(1);
        check(Bridge.aaFrame(ByteBuffer.wrap(idr),14),"Replacement keyframe refused");
        gl.runAll();
        check(Arrays.equals(expected,DecoderFixture.packets.get(19)) && DecoderFixture.credits.get(19)==14,
            "AA did not resume on the next IDR with owned config");
        owner.expect("73:true","73:false","73:true");
        gl.advance(20000);
        expectFocus(loss,-loss);
        check(latched.get(latched.size()-1)==14 && !gl.hasDelayed(),"Fresh picture did not cancel the retry");
        check(Bridge.aaFrame(ByteBuffer.wrap(delta),15),"Final frame refused");
        Bridge.aaStopped();
        owner.expect("73:true","73:false","73:true","73:false");
        check(!Bridge.aaFrame(ByteBuffer.wrap(idr),16),"Frame accepted after stop");
        gl.runAll();
        check(DecoderFixture.live.isEmpty() && DecoderFixture.packets.size()==20,"AA decoded a stale callback");
        owner.expect("73:true","73:false","73:true","73:false");
        for (int[] mode : new int[][]{{7,-224,0,1280,720},{15,0,0,1280,720},{11,0,-30,1300,780}}) {
            Bridge.aaOptions(mode[0]);
            Bridge.aaStarted();
            expectPressure(0,0);
            Bridge.aaConfig(ByteBuffer.wrap(config));
            DecoderFixture.results.add(1);
            check(Bridge.aaFrame(ByteBuffer.wrap(idr),30),"New profile rejected first picture");
            gl.runAll();
            check(DecoderFixture.width==((mode[0]&4)!=0 ? 1280 : 800) &&
                Arrays.equals(GLES20.viewport,Arrays.copyOfRange(mode,1,5)),
                "Incorrect Home framing for "+mode[0]+": "+Arrays.toString(GLES20.viewport));
            Bridge.aaStopped();
            gl.runAll();
        }
    }

    private static final class LiveEvents implements Bridge.LiveListener {
        final Handler callbacks=new Handler(Looper.getMainLooper());
        final List<String> events=new ArrayList<String>();

        @Override public void onPictureReady(long session, boolean aa, int width, int height) {
            events.add("ready:"+session+":"+aa+":"+width+"x"+height);
        }
        @Override public void onPictureUnavailable(long session, boolean aa) {
            events.add("unavailable:"+session+":"+aa);
        }
        @Override public void onPresented(long session, long grant) {
            events.add("presented:"+session+":"+grant);
        }
        @Override public void onRetired(long session, long grant) {
            events.add("retired:"+session+":"+grant);
        }
        void expect(String... expected) {
            callbacks.runAll();
            check(events.equals(Arrays.asList(expected)), "Wrong live events: "+events);
            events.clear();
        }
    }

    private void liveCarPlay() throws Exception {
        set(Bridge.class,null,"loaded",true);
        initialize();
        long session=start();
        LiveEvents initial=new LiveEvents();
        Bridge.LiveReceiver first=Bridge.openLiveReceiver(initial.callbacks,initial);
        check(first != null && Bridge.openLiveReceiver(initial.callbacks,initial) == null,
            "Receiver admitted competing live listeners");
        Surface premature=new Surface();
        check(!first.attach(session,1,premature,480,415) && !premature.released,
            "Grant acquired or released a target without a current picture");
        DecoderFixture.results.add(0); DecoderFixture.results.add(2);
        check(send(session,true,624,540) == 0,"Calibration frame rejected");
        initial.expect();
        check(!first.attach(session,1,premature,480,415) && !premature.released,
            "Calibration qualified for live output");
        premature.release();
        DecoderFixture.results.add(1);
        check(send(session,false,624,540) == 0,"Real picture rejected");
        first.close();
        initial.expect();

        LiveEvents events=new LiveEvents();
        Bridge.LiveReceiver receiver=Bridge.openLiveReceiver(events.callbacks,events);
        events.expect("ready:"+session+":false:624x540");
        Surface target=new Surface(), spare=new Surface();
        check(!receiver.attach(session-1,1,spare,480,415) &&
            !receiver.attach(session,1,spare,1921,415) && !spare.released,
            "Invalid attach reached the renderer");
        check(receiver.attach(session,1,target,480,415),"Authorized CarPlay target refused");
        events.expect();
        check(!receiver.attach(session,2,spare,480,415) && !target.released,
            "Authorized grant was replaced without retirement");
        gl.runAll();
        events.expect("presented:"+session+":1");
        check(EGL14.swaps == 1 && Arrays.equals(GLES20.viewport,new int[]{0,0,480,415}),
            "CarPlay did not swap an aspect-fitted cached frame");
        receiver.revoke(session,2);
        DecoderFixture.results.add(1);
        check(send(session,false,624,540) == 0,"Current CarPlay frame rejected");
        check(EGL14.swaps == 2,"A stale revoke affected the current grant");
        events.expect();

        int destroyed=EGL14.destroyedSurfaces;
        GLES20.duringDraw=() -> receiver.revoke(session,1);
        DecoderFixture.results.add(1);
        check(send(session,false,624,540) == 0,"Revocation stopped the decoder");
        check(EGL14.swaps == 2 && !target.released,"Revoked grant swapped or acknowledged before GL cleanup");
        events.expect();
        check(!receiver.attach(session,2,spare,480,415),"New grant accepted while retirement was pending");
        gl.runAll();
        check(target.released && EGL14.destroyedSurfaces == destroyed+1 && DecoderFixture.live.size() == 1,
            "Retirement did not release both outputs or disturbed offscreen decode");
        events.expect("retired:"+session+":1");
        check(!receiver.attach(session,1,spare,480,415),"Retired grant was replayed");

        check(receiver.attach(session,2,spare,480,415),"Retired output did not allow a fresh grant");
        Bridge.stopped(session);
        events.expect("unavailable:"+session+":false");
        gl.runAll();
        check(spare.released && EGL14.swaps == 2 && DecoderFixture.live.isEmpty(),
            "A queued target survived session end or published cached pixels");
        events.expect("retired:"+session+":2");
        receiver.close();
    }

    private void liveFactoryConflict() throws Exception {
        set(Bridge.class,null,"loaded",true); initialize();
        long session=start();
        DecoderFixture.results.add(0); DecoderFixture.results.add(1);
        check(send(session,true) == 0,"Initial ready picture failed");
        LiveEvents events=new LiveEvents();
        Bridge.LiveReceiver receiver=Bridge.openLiveReceiver(events.callbacks,events);
        events.expect("ready:"+session+":false:800x480");
        Surface custom=new Surface();
        check(receiver.attach(session,10,custom,800,480),"Custom grant was refused");
        gl.runAll();
        Owner factory=new Owner();
        Surface denied=new Surface();
        Binder.callingUid=12345;
        try {
            check(!register(factory,102,denied) && !denied.released && !custom.released,
                "Non-system caller altered the private factory bridge");
        } finally {
            Binder.callingUid=1000;
            denied.release();
        }
        Surface builtin=register(factory,103);
        events.expect("unavailable:"+session+":false");
        gl.runAll();
        check(custom.released && !builtin.released && EGL14.surfaces.size() == 2,
            "Factory request did not retire the custom target first");
        factory.expect("103:true");
        events.expect("retired:"+session+":10");
        Surface other=new Surface();
        check(!receiver.attach(session,11,other,800,480) && !other.released,
            "Custom output displaced the factory owner");
        requestFactoryDetach(factory);
        events.expect();
        check(!receiver.attach(session,11,other,800,480),"Queued factory detach allowed custom output");
        gl.runAll();
        events.expect("ready:"+session+":false:800x480");
        check(receiver.attach(session,11,other,800,480),"Factory release did not allow custom output");
        receiver.close();
        gl.runAll();
        check(other.released,"Close retained the custom target");
        events.expect("retired:"+session+":11");
    }

    private void liveFactoryRetirementFailure(String failurePath) throws Exception {
        set(Bridge.class,null,"loaded",true); initialize();
        long session=start();
        Owner factory=new Owner();
        Surface factoryTarget=register(factory,105); gl.runAll();
        DecoderFixture.results.add(0); DecoderFixture.results.add(1);
        check(send(session,true) == 0,"Factory startup frame failed");
        EGLSurface oldWindow=(EGLSurface)get(Video.class,video,"window");
        LiveEvents events=new LiveEvents();
        Bridge.LiveReceiver receiver=Bridge.openLiveReceiver(events.callbacks,events);
        events.expect();

        boolean contextLost="context".equals(failurePath) || "release-exception".equals(failurePath);
        if (!"detach".equals(failurePath)) {
            EGL14.swapError=contextLost ? EGL14.EGL_CONTEXT_LOST : EGL14.EGL_BAD_SURFACE;
            if ("release-exception".equals(failurePath)) {
                EGL14.duringUnbind=() -> { throw new IllegalStateException("Synthetic EGL unbind exception"); };
            } else EGL14.destroyError=EGL14.EGL_BAD_SURFACE;
            DecoderFixture.results.add(1);
            send(session,false);
            check(EGL14.surfaces.contains(oldWindow),"Fault failed to retain the unconfirmed window");
        }
        requestFactoryDetach(factory);
        if ("detach".equals(failurePath)) EGL14.destroyError=EGL14.EGL_BAD_SURFACE;
        gl.runAll();
        check(factoryTarget.released && EGL14.surfaces.contains(oldWindow),
            "Failed factory destroy did not leave the old window unconfirmed");
        if (contextLost) {
            session=start();
            DecoderFixture.results.add(0); DecoderFixture.results.add(1);
            check(send(session,true) == 0,"CarPlay could not decode after graphics reconstruction");
        }
        Surface custom=new Surface();
        int swaps=EGL14.swaps;
        check(!receiver.attach(session,1,custom,800,480) && !custom.released,
            "Custom grant accepted with factory teardown unconfirmed");
        events.expect();
        check(EGL14.swaps == swaps,"Custom renderer swapped despite unconfirmed factory release");

        register(factory,106); gl.runAll();
        detach(factory);
        factory.expect("105:true","105:false","106:true","106:false");
        check(EGL14.surfaces.contains(oldWindow) && EGL14.swaps == swaps+1,
            "A later factory lifecycle retried a stale handle or lost factory rendering");
        check(!receiver.attach(session,1,custom,800,480) && !custom.released,
            "A clean release of a new factory window hid an earlier unconfirmed teardown");
        events.expect();
        custom.release();
        receiver.close();
    }

    private void liveSwapRace() throws Exception {
        set(Bridge.class,null,"loaded",true); initialize();
        long session=start();
        DecoderFixture.results.add(0); DecoderFixture.results.add(1);
        check(send(session,true) == 0,"Initial ready picture failed");
        LiveEvents events=new LiveEvents();
        Bridge.LiveReceiver receiver=Bridge.openLiveReceiver(events.callbacks,events);
        events.expect("ready:"+session+":false:800x480");
        Surface inFlight=new Surface();
        check(receiver.attach(session,25,inFlight,800,480),"First surface refused");
        EGL14.duringSwap=() -> receiver.revoke(session,25);
        gl.take().run();
        check(EGL14.swaps == 1 && !inFlight.released,"In-flight call did not complete before retirement");
        events.expect();
        gl.runAll();
        events.expect("retired:"+session+":25");

        Surface queued=new Surface();
        check(receiver.attach(session,26,queued,800,480),"Second surface refused");
        gl.runAll();
        check(EGL14.swaps == 2,"Current output did not swap");
        receiver.revoke(session,26); // Invalidate before the listener queue is drained.
        events.expect();
        gl.runAll();
        events.expect("retired:"+session+":26");
        check(inFlight.released && queued.released,"Retired outputs survived the presentation race");
    }

    private void liveWindowFailure(boolean retirementFails) throws Exception {
        set(Bridge.class,null,"loaded",true); initialize();
        long session=start();
        DecoderFixture.results.add(0); DecoderFixture.results.add(1);
        check(send(session,true) == 0,"Initial ready picture failed");
        LiveEvents events=new LiveEvents();
        Bridge.LiveReceiver receiver=Bridge.openLiveReceiver(events.callbacks,events);
        events.expect("ready:"+session+":false:800x480");
        Surface target=new Surface();
        if (!retirementFails) EGL14.swapError=EGL14.EGL_BAD_SURFACE;
        check(receiver.attach(session,15,target,800,480),"Custom grant was refused");
        gl.runAll();
        if (retirementFails) {
            events.expect("presented:"+session+":15");
            EGL14.destroyError=EGL14.EGL_BAD_SURFACE;
            receiver.revoke(session,15);
            gl.runAll();
            events.expect();
            Surface spare=new Surface();
            check(!receiver.attach(session,16,spare,800,480) && !spare.released,
                "Failed destruction acknowledged retirement or enabled another target");
            Owner factory=new Owner(); register(factory,104); gl.runAll();
            factory.expect();
            check(EGL14.surfaces.size() == 2 && EGL14.swaps == 1,
                "Factory created a second window after unconfirmed custom teardown");
            spare.release();
        } else {
            events.expect("unavailable:"+session+":false","retired:"+session+":15");
            check(target.released && EGL14.swaps == 0 && DecoderFixture.live.size() == 1,
                "Failed custom swap presented, leaked the target or stopped decoding");
        }
    }

    private static void liveAndroidAuto() throws Exception {
        Context context=new Context();
        Bridge.bootAa(context);
        Video video=(Video)get(Bridge.class,null,"video");
        Handler gl=(Handler)get(Video.class,video,"gl");
        gl.runAll();
        check(Bridge.bootAa(context),"AA did not initialize");
        LiveEvents events=new LiveEvents();
        Bridge.LiveReceiver receiver=Bridge.openLiveReceiver(events.callbacks,events);
        int ticket=100;
        long grant=20;
        for (int[] format : new int[][]{{0,800,480,0,1000},{8,512,480,0,640},
                                        {4,832,720,175,825},{12,832,720,0,650}}) {
            Bridge.aaOptions(format[0]);
            Bridge.aaStarted();
            long session=Bridge.currentSession();
            Bridge.aaConfig(ByteBuffer.wrap(CSD));
            DecoderFixture.results.add(1);
            check(Bridge.aaFrame(ByteBuffer.wrap(new byte[]{0,0,1,0x65,0x22}),ticket++),"AA refused a picture");
            gl.runAll();
            events.expect("ready:"+session+":true:"+format[1]+"x"+format[2]);
            Surface target=new Surface();
            check(receiver.attach(session,grant,target,format[1],format[2]),"AA refused its custom target");
            gl.runAll();
            check(Arrays.equals(GLES20.viewport,new int[]{0,0,format[1],format[2]}),"AA custom target recropped the effective picture");
            check(Math.abs(GLES20.uvLeft-format[3]/1000f)<0.00001f &&
                Math.abs(GLES20.uvRight-format[4]/1000f)<0.00001f,
                "Custom picture did not keep the right AA columns");
            events.expect("presented:"+session+":"+grant);
            Bridge.aaStopped();
            events.expect("unavailable:"+session+":true");
            check(!target.released,"AA acknowledged stop synchronously");
            gl.runAll();
            check(target.released && DecoderFixture.live.isEmpty(),"AA stop retained the live grant");
            events.expect("retired:"+session+":"+grant++);
        }
        receiver.close();
    }

    public static void main(String[] args) throws Exception {
        if ("live-aa".equals(args[0])) { liveAndroidAuto(); return; }
        if ("aa".equals(args[0])) { androidAuto(false); return; }
        if ("aa-new-config".equals(args[0])) { androidAuto(true); return; }
        if ("aa-retry".equals(args[0]) || "aa-hidden".equals(args[0]) || "aa-replaced".equals(args[0])) {
            androidAutoRecovery(args[0]); return;
        }
        if ("aa-memory".equals(args[0])) {
            DecoderFixture.rejectSpare=true;
            Bridge.bootAa(new Context());
            Video video=(Video)get(Bridge.class,null,"video");
            ((Handler)get(Video.class,video,"gl")).runAll();
            check(!Bridge.bootAa(new Context()) && get(Video.class,video,"aaSlots")==null &&
                DecoderFixture.live.isEmpty(),"Partial AA allocation retained memory or advertised readiness");
            return;
        }
        DecoderStartupTest test=new DecoderStartupTest();
        switch (args[0]) {
            case "missing": test.unavailable(false); break;
            case "linkage": test.unavailable(true); break;
            case "ready": test.ready(); break;
            case "probe-release": test.probeRelease(); break;
            case "graphics": test.graphics(); break;
            case "allocation": test.allocation(); break;
            case "decode-error": test.decodeError(); break;
            case "frames": test.frames(); break;
            case "capture": test.capture(); break;
            case "calibration": test.calibration(false); break;
            case "calibration-live": test.calibration(true); break;
            case "timeout-queued": test.frameTimeout(false); break;
            case "timeout-started": test.frameTimeout(true); break;
            case "session-race": test.race(true); break;
            case "target-race": test.race(false); break;
            case "release": test.release(); break;
            case "gl-latch": test.glError(true); break;
            case "gl-draw": test.glError(false); break;
            case "diagnostics": test.diagnostics(); break;
            case "target-bind": test.targetBindFailure(); break;
            case "allocation-reconnect": test.allocationReconnect(false); break;
            case "allocation-disconnect": test.allocationReconnect(true); break;
            case "context": test.contextLoss(args[1],args[2]); break;
            case "context-before-packet": test.contextBeforePacket(); break;
            case "dimensions": test.dimensions(); break;
            case "fatal-graphics": test.fatalGraphics(args[1]); break;
            case "partial-initialize": test.partialGraphics("initialize"); break;
            case "partial-context": test.partialGraphics("context"); break;
            case "partial-pbuffer": test.partialGraphics("pbuffer"); break;
            case "partial-program": test.partialGraphics("program"); break;
            case "live-cp": test.liveCarPlay(); break;
            case "live-factory": test.liveFactoryConflict(); break;
            case "live-factory-retire-failure": test.liveFactoryRetirementFailure(args[1]); break;
            case "live-swap-race": test.liveSwapRace(); break;
            case "live-swap-failure": test.liveWindowFailure(false); break;
            case "live-retire-failure": test.liveWindowFailure(true); break;
            case "window":
                test.windowFailure(args[1],Integer.decode(args[2]),args.length > 3); break;
            default: throw new AssertionError(args[0]);
        }
        System.out.println("Decoder Java "+args[0]+": passed (host boundary doubles)");
    }
}
