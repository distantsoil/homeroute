// Copyright 2026 distantsoil
// SPDX-License-Identifier: AGPL-3.0-only
package ev.homeroutes;

import android.graphics.SurfaceTexture;
import android.os.Binder;
import android.os.Handler;
import android.os.IBinder;
import android.os.Parcel;
import android.os.RemoteException;
import android.view.Surface;
import java.lang.reflect.Field;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

/** Host lifecycle checks against production Bridge/Video, never codec/EGL simulation. */
public final class LifecycleTest {
    private final Video video = new Video(null);
    private final Handler gl;

    private LifecycleTest() throws Exception {
        set(Bridge.class, null, "video", video);
        gl = (Handler) get(Video.class, video, "gl");
        gl.take(); // Discard only the constructor's hardware initialization runnable.
        check(!(Boolean) get(Bridge.class, null, "loaded"), "JNI must remain disabled");
    }

    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
    private static Object get(Class<?> type, Object instance, String name) throws Exception {
        Field field = type.getDeclaredField(name);
        field.setAccessible(true);
        return field.get(instance);
    }
    private static void set(Class<?> type, Object instance, String name, Object value) throws Exception {
        Field field = type.getDeclaredField(name);
        field.setAccessible(true);
        field.set(instance, value);
    }
    private static Object callback(String name, Class<?>[] types, Object... args) throws Exception {
        Method method = Bridge.class.getDeclaredMethod(name, types);
        method.setAccessible(true);
        try { return method.invoke(null, args); }
        catch (InvocationTargetException error) {
            Throwable cause = error.getCause();
            if (cause instanceof Error) throw (Error) cause;
            if (cause instanceof Exception) throw (Exception) cause;
            throw error;
        }
    }
    private static long start() throws Exception {
        long session = (Long) callback("started", new Class<?>[0]);
        check(session != 0, "Session start unexpectedly rejected");
        return session;
    }
    private static void stopped(long session) throws Exception {
        callback("stopped", new Class<?>[]{long.class}, session);
    }
    private static final class Owner extends Binder {
        final List<String> events = new ArrayList<String>();
        IBinder.DeathRecipient death;
        boolean alive = true, failVisibility;
        int links, unlinks;
        @Override public boolean isBinderAlive() { return alive; }
        @Override public void linkToDeath(IBinder.DeathRecipient recipient, int flags) throws RemoteException {
            if (!alive) throw new RemoteException("Launcher died");
            check(death == null, "Duplicate death registration");
            death=recipient; links++;
        }
        @Override public boolean unlinkToDeath(IBinder.DeathRecipient recipient, int flags) {
            check(death == recipient && links > 0, "Unlinked unrelated death recipient");
            if (--links == 0) death=null;
            unlinks++; return true;
        }
        @Override protected boolean onTransact(int code, Parcel data, Parcel reply, int flags) throws RemoteException {
            if (failVisibility) throw new RemoteException("Home callback unavailable");
            check(code == 1 && flags == IBinder.FLAG_ONEWAY, "Unexpected visibility delivery");
            data.enforceInterface(HomeSurface.TOKEN);
            events.add(data.readInt() + ":" + (data.readInt() != 0));
            return true;
        }
        void expect(String... expected) {
            check(events.equals(Arrays.asList(expected)), "Visibility: " + events + ", expected " + Arrays.toString(expected));
        }
    }
    private Surface rejectedSurface;
    private Surface register(Owner owner, int serial, int width) throws Exception {
        Surface surface = new Surface();
        Parcel data = Parcel.obtain();
        try {
            data.writeInterfaceToken(HomeSurface.TOKEN);
            data.writeInt(serial); data.writeStrongBinder(owner);
            data.writeInt(width); data.writeInt(480); data.writeInt(1);
            surface.writeToParcel(data, 0);
            IBinder service = (IBinder) get(Bridge.class, null, "service");
            if (!service.transact(1, data, null, 0)) {
                rejectedSurface=surface;
                throw new AssertionError("Target registration rejected");
            }
        } finally { data.recycle(); }
        return surface;
    }
    private void decoder(long session, Surface resource) throws Exception {
        set(Video.class, video, "decoderSession", session);
        set(Video.class, video, "decoderSurface", resource);
        set(Video.class, video, "frameReady", true);
    }

    private void replacement(boolean resize) throws Exception {
        Owner old = new Owner(), next = resize ? old : new Owner();
        Surface first = register(old, 11, 800);
        gl.runAll();
        long session = start();
        Bridge.visible(first, session, true);
        old.expect("11:true");
        Surface second = register(next, 12, resize ? 960 : 800);
        old.expect("11:true", "11:false"); // Old owner/serial must be hidden synchronously.
        Bridge.visible(first, session, true); // Late swap completion from the old target.
        old.expect("11:true", "11:false");
        if (!resize) next.expect();
        gl.runAll();
        Bridge.visible(first, session, true);
        Bridge.visible(second, session, true);
        if (resize) next.expect("11:true", "11:false", "12:true");
        else next.expect("12:true");
        Bridge.visible(first, session, false); // Stale cleanup must not hide its replacement.
        if (resize) next.expect("11:true", "11:false", "12:true");
        else next.expect("12:true");
        check(first.released && !second.released, "Only the old target should be released");
        if (resize) check(old.links == 1 && old.unlinks == 0,"Resize changed the live death subscription");
    }

    private void ownerDiesDuringResize() throws Exception {
        Owner owner=new Owner();
        Surface first=register(owner,18,800);
        gl.runAll();
        long session=start();
        Bridge.visible(first,session,true);
        owner.alive=false; owner.failVisibility=true;
        rejectedSurface=null;
        try { register(owner,19,900); }
        catch (AssertionError e) {
            if (!"Target registration rejected".equals(e.getMessage())) throw e;
        }
        check(rejectedSurface != null && rejectedSurface.released,"Rejected registration leaked its surface");
        gl.runAll();
        check(first.released && get(Bridge.class,null,"owner") == null
                && get(Video.class,video,"target") == null, "Dead launcher retained a rendering target");
    }

    private void callbackFailure() throws Exception {
        Owner old = new Owner();
        Surface first = register(old, 60, 800);
        gl.runAll();
        long session = start();
        Surface resource = new Surface();
        SurfaceTexture frames = new SurfaceTexture();
        decoder(session, resource);
        set(Video.class, video, "decoder", 41L);
        set(Video.class, video, "frames", frames);
        Bridge.visible(first, session, true);
        IBinder.DeathRecipient delayedDeath = old.death;
        old.alive=false; old.failVisibility=true;
        Bridge.visible(first, session, false);
        check(old.death == null && old.unlinks == 1, "Failed callback retained death registration");
        gl.runAll(); // Cleanup cannot depend on the delayed death notification.
        check(first.released && get(Video.class, video, "target") == null,
            "Failed callback retained the old Home target");
        Owner next = new Owner();
        Surface second = register(next, 61, 800);
        delayedDeath.binderDied(); // Replacement is owned, but its GL work is still queued.
        Bridge.visible(first, session, false);
        gl.runAll();
        Bridge.visible(second, session, true);
        check(!second.released && get(Video.class, video, "target") == second,
            "Old owner death detached its replacement");
        check(get(Bridge.class, null, "owner") == next && next.death != null,
            "Old owner death removed replacement ownership");
        check((Long) get(Video.class, video, "decoder") == 41L
                && (Long) get(Video.class, video, "decoderSession") == session
                && get(Video.class, video, "decoderSurface") == resource
                && get(Video.class, video, "frames") == frames
                && (Boolean) get(Video.class, video, "frameReady")
                && !resource.released && !frames.released,
            "Home callback failure reset the live decoder");
        check(Bridge.active(session), "Home callback failure ended the stream");
        next.expect("61:true");
    }

    private void ending() throws Exception {
        Owner owner = new Owner();
        Surface target = register(owner, 20, 800);
        gl.runAll();
        long old = start();
        Bridge.visible(target, old, true);
        Bridge.ended();
        owner.expect("20:true", "20:false"); // No GL queue work has run.
        Bridge.visible(target, old, true);
        owner.expect("20:true", "20:false");
        long next = start();
        check(next != old, "A restarted stream must have a new session");
        Bridge.visible(target, old, true);
        owner.expect("20:true", "20:false");
        Bridge.visible(target, next, true);
        owner.expect("20:true", "20:false", "20:true");
        stopped(old);
        gl.runAll();
        owner.expect("20:true", "20:false", "20:true");
        stopped(next); // Positive control: the current native stop really hides.
        owner.expect("20:true", "20:false", "20:true", "20:false");
        gl.runAll();
    }

    private void queuedPacket() throws Exception {
        Owner owner = new Owner();
        Surface target = register(owner, 30, 800);
        gl.runAll();
        final long old = start();
        Bridge.visible(target, old, true);
        set(Video.class, video, "initialized", true);
        final ByteBuffer header = ByteBuffer.wrap(new byte[]{0,0,0,1,0x67,0x42,0,0,0,1,0x68,0x12});
        final ByteBuffer packet = ByteBuffer.wrap(new byte[]{1,0x65});
        final AtomicInteger result = new AtomicInteger(Integer.MIN_VALUE);
        final AtomicReference<Throwable> failure = new AtomicReference<Throwable>();
        Thread producer = new Thread(new Runnable() { public void run() {
            try {
                result.set((Integer) callback("frame", new Class<?>[]{ByteBuffer.class, ByteBuffer.class,
                    int.class, int.class, int.class, boolean.class, long.class},
                    header, packet, 1, 800, 480, true, old));
            } catch (Throwable error) { failure.set(error); }
        }}, "packet-producer");
        producer.setDaemon(true);
        producer.start();
        Runnable input = gl.take(); // Posting establishes the race without sleeps.
        check(producer.isAlive(), "Producer must wait for its queued packet");
        Bridge.ended();
        owner.expect("30:true", "30:false");
        long next = start();
        Surface resource = new Surface();
        decoder(next, resource);
        Bridge.visible(target, next, true);
        try { input.run(); }
        finally { producer.join(2000); }
        check(!producer.isAlive(), "Rejected packet left its producer blocked");
        check(failure.get() == null, "Producer threw: " + failure.get());
        check(result.get() == -1, "Closed-session packet was accepted");
        check(header.position() == 0 && packet.position() == 0, "Rejected packet was consumed");
        check(!resource.released, "Stale packet released the new decoder surface");
        owner.expect("30:true", "30:false", "30:true");
        gl.runAll(); // Delayed stop from ended() must also leave the new decoder alone.
        check(!resource.released, "Delayed old stop released the new decoder surface");
        owner.expect("30:true", "30:false", "30:true");
    }

    private void presentFrame() throws Exception {
        Method method = Video.class.getDeclaredMethod("presentFrame");
        method.setAccessible(true);
        method.invoke(video);
    }

    private void lateFrames() throws Exception {
        Owner owner = new Owner();
        Surface target = register(owner, 40, 800);
        gl.runAll();
        long old = start();
        SurfaceTexture oldFrames = new SurfaceTexture();
        set(Video.class, video, "frames", oldFrames);
        decoder(old, new Surface());
        Bridge.visible(target, old, true);
        Bridge.ended();
        presentFrame();
        owner.expect("40:true", "40:false");
        start();
        presentFrame(); // Replaced session: reject before EGL or texture consumption.
        owner.expect("40:true", "40:false");
        check(!oldFrames.released, "Closed-session presentation performed decoder cleanup");
    }

    private void delayedStop() throws Exception {
        Owner owner = new Owner();
        Surface target = register(owner, 50, 800);
        gl.runAll();
        long old = start();
        video.stop(old);
        Runnable delayed = gl.take();
        long next = start();
        Surface resource = new Surface();
        SurfaceTexture frames = new SurfaceTexture();
        set(Video.class, video, "frames", frames);
        decoder(next, resource);
        Bridge.visible(target, next, true);
        delayed.run();
        check(!resource.released && !frames.released, "Old stop released current decoder resources");
        owner.expect("50:true");
        video.stop(next); // Positive control: matching stop releases and hides.
        gl.runAll();
        check(resource.released && frames.released, "Matching stop did not release decoder resources");
        owner.expect("50:true", "50:false");
    }

    public static void main(String[] args) throws Exception {
        LifecycleTest test = new LifecycleTest();
        switch (args[0]) {
            case "owner": test.replacement(false); break;
            case "resize": test.replacement(true); break;
            case "owner-dies-during-resize": test.ownerDiesDuringResize(); break;
            case "callback": test.callbackFailure(); break;
            case "ending": test.ending(); break;
            case "packet": test.queuedPacket(); break;
            case "frames": test.lateFrames(); break;
            case "stop": test.delayedStop(); break;
            default: throw new AssertionError("Unknown case: " + args[0]);
        }
        System.out.println("Lifecycle " + args[0] + ": passed");
    }
}
