package ev.homeroutes;

import android.content.Context;
import android.os.Binder;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.Parcel;
import android.os.RemoteException;
import android.util.Log;
import android.view.Surface;
import java.nio.ByteBuffer;

/** Runs independently in DiPO and GPM. Only the system UID can supply a rendering surface. */
public final class Bridge {
    private static Video video;
    private static IBinder owner;
    private static int serial;
    private static boolean showing;
    private static Surface surface;
    private static long session;
    private static boolean sessionOpen;
    private static int stopping;
    private static boolean loaded, rendererInitialized;
    private static volatile boolean androidAuto;
    private static final IBinder.DeathRecipient death = new IBinder.DeathRecipient() {
        public void binderDied() { synchronized (Bridge.class) {
            if (owner != null && !owner.isBinderAlive()) {
                owner=null; surface=null; showing=false; if (video != null) video.target(null,0,0);
            }
        }}
    };

    private static final Binder service = new Binder() {
        @Override protected boolean onTransact(int code, Parcel data, Parcel reply, int flags) throws RemoteException {
            if (Binder.getCallingUid() != 1000 || (code != 1 && code != 2)) return false;
            data.enforceInterface(HomeSurface.TOKEN);
            synchronized (Bridge.class) {
                if (code == 2) {
                    if (owner != null && data.readStrongBinder() == owner) {
                        notifyVisible(false);
                        if (owner != null) owner.unlinkToDeath(death,0);
                        owner=null; surface=null; showing=false; video.target(null,0,0);
                    }
                    return true;
                }
                int nextSerial=data.readInt(); IBinder next=data.readStrongBinder();
                int width=data.readInt(), height=data.readInt();
                Surface surface=data.readInt() != 0 ? Surface.CREATOR.createFromParcel(data) : null;
                if (next == null || surface == null || width < 1 || height < 1 || width > 1920 || height > 1080) {
                    if (surface != null) surface.release();
                    return false;
                }
                final boolean newOwner=next != owner;
                if (newOwner) {
                    try { next.linkToDeath(death,0); }
                    catch (RemoteException e) { surface.release(); throw e; }
                }
                notifyVisible(false);
                if (newOwner) {
                    if (owner != null) owner.unlinkToDeath(death,0);
                } else if (owner != next) {
                    surface.release();
                    return false;
                }
                owner=next; serial=nextSerial; showing=false; Bridge.surface=surface;
                video.target(surface,width,height);
            }
            return true;
        }
    };

    public static synchronized void boot(Context context) {
        if (loaded || androidAuto) return;
        boolean first = video == null;
        if (!first || startRenderer(context)) publishSurfaceService(first);
    }

    public static synchronized boolean bootAa(Context context) {
        if (video != null && !androidAuto) return false;
        androidAuto=true;
        if (video == null && !startRenderer(context)) return false;
        if (!loaded) publishSurfaceService(false);
        return loaded && rendererInitialized;
    }

    private static boolean startRenderer(Context context) {
        String stage="Native receiver load";
        try {
            status("sys.ehr.java","");
            if (!androidAuto) {
                System.load("/data/nemesis/apps/homeroute/files/libhomeroutes.so");
                stage="Receiver bindings";
                if (!initialize()) throw new IllegalStateException("Receiver bindings unavailable");
            }
            stage="Software decoder load";
            System.load("/data/nemesis/apps/homeroute/files/libhomeroutes_codec.so");
            stage="Renderer construction";
            video=new Video(context,androidAuto);
            return true;
        } catch (LinkageError | RuntimeException e) {
            startupFailure(stage,e);
            return false;
        }
    }

    private static synchronized void publishSurfaceService(boolean retryIfMissing) {
        if (loaded) return;
        try {
            Class<?> manager=Class.forName("android.os.ServiceManager");
            String name=androidAuto ? HomeSurface.AA_SERVICE : HomeSurface.SERVICE;
            manager.getMethod("addService",String.class,IBinder.class).invoke(null,name,service);
            // API19 addService logs RemoteException without propagating it.
            if (manager.getMethod("checkService",String.class).invoke(null,name) != service) {
                // DiPO calls boot only on service creation; retry transient missing publication once.
                if (retryIfMissing) new Handler(Looper.getMainLooper()).postDelayed(new Runnable() {
                    public void run() { publishSurfaceService(false); }
                },1000);
                throw new IllegalStateException("Home surface service was not published");
            }
            loaded=true;
            if (rendererInitialized) enableReceiver();
            Log.i("HomeRoutes","Home surface service published");
        } catch (ReflectiveOperationException | LinkageError | RuntimeException e) {
            startupFailure("Surface service registration",e);
        }
    }

    public static void ended() {
        boolean stopNative;
        synchronized (Bridge.class) {
            if (androidAuto) return;
            stopping++;
            sessionOpen=false;
            notifyVisible(false);
            if (video != null) video.stop(session);
            stopNative=loaded;
        }
        // The worker calls back into Bridge while shutdown joins it.
        try { if (stopNative) shutdown(); }
        finally { synchronized (Bridge.class) { stopping--; } }
    }

    private static synchronized long started() {
        if (stopping != 0) return 0;
        notifyVisible(false);
        sessionOpen=true;
        return ++session;
    }

    static synchronized boolean active(long token) { return sessionOpen && token == session; }
    static synchronized long currentSession() { return session; }
    static synchronized boolean presentable(Surface target, long token) {
        return target != null && target == surface && sessionOpen && token == session;
    }
    static synchronized void visible(Surface target, long token, boolean value) {
        if (target != surface || token != session || (value && !sessionOpen)) return;
        notifyVisible(value);
    }
    static synchronized void requestReplacement(Surface failed) {
        if (owner != null && failed == surface) notifyHome(HomeSurface.REPLACE, false);
    }
    private static void notifyVisible(boolean value) {
        if (owner != null && showing != value) notifyHome(HomeSurface.VISIBILITY, value);
    }
    private static void notifyHome(int code, boolean value) {
        Parcel data=Parcel.obtain();
        try {
            data.writeInterfaceToken(HomeSurface.TOKEN); data.writeInt(serial); data.writeInt(value ? 1 : 0);
            owner.transact(code,data,null,IBinder.FLAG_ONEWAY); showing=value;
        } catch (RemoteException e) {
            owner.unlinkToDeath(death,0);
            owner=null; surface=null; showing=false;
            if (video != null) video.target(null,0,0);
        }
        finally { data.recycle(); }
    }
    static void failure(String where, Throwable error) { Log.e("HomeRoutes",where+" failed",error); }
    static void startupFailure(String where, Throwable error) {
        failure(where,error);
        status("sys.ehr.java",where+" failed");
    }
    static void status(String key, String value) {
        // Boot logcat can be lost before wireless ADB returns; leave native failure detail intact.
        if (androidAuto) key="sys.ehr.aa."+key.substring("sys.ehr.".length());
        try {
            Class.forName("android.os.SystemProperties").getMethod("set",String.class,String.class)
                    .invoke(null,key,value);
        } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
            Log.e("HomeRoutes","Java status unavailable",e);
        }
    }
    static synchronized void rendererReady() {
        rendererInitialized=true;
        if (loaded) enableReceiver();
    }
    private static void enableReceiver() {
        status("sys.ehr.java","");
        if (!androidAuto) ready();
    }

    static synchronized void aaOptions(int flags) {
        video.aaOptions=flags;
    }

    public static synchronized void aaStarted() {
        if (androidAuto && loaded && rendererInitialized) video.beginAa(started());
    }

    public static synchronized void aaConfig(ByteBuffer data) {
        if (androidAuto && loaded && rendererInitialized) video.aaConfig(data);
    }

    public static synchronized boolean aaFrame(ByteBuffer data, int ticket) {
        return androidAuto && sessionOpen && video.aaFrame(data,session,ticket);
    }

    static synchronized void aaPrimaryFocus(int mode) {
        if (androidAuto && sessionOpen) video.aaSnapshot("primary="+mode);
    }

    public static synchronized void aaStopped() {
        if (!androidAuto || video == null || !rendererInitialized) return;
        if (sessionOpen) video.aaSnapshot("stop");
        video.clearAaConfig();
        stopped(session);
    }
    private static int frame(ByteBuffer header, ByteBuffer data, int nalLength, int width, int height, boolean first, long token) {
        Video current;
        synchronized (Bridge.class) {
            if (!active(token)) return -1;
            current=video;
        }
        return current == null ? -1 : current.frame(header,data,nalLength,width,height,first,token);
    }
    static synchronized void stopped(long token) {
        if (!active(token)) return;
        sessionOpen=false;
        notifyVisible(false);
        if (video != null) video.stop(token);
    }
    private static native boolean initialize();
    private static native void ready();
    private static native void shutdown();
}
