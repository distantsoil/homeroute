// Copyright 2026 distantsoil
// SPDX-License-Identifier: AGPL-3.0-only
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

/** Runs independently in DiPO and GPM. Only the system UID can use the factory service. */
public final class Bridge {
    // Identifies copied binaries. tools/build.py requires it.
    static final String ORIGIN =
            "HomeRoute by distantsoil, AGPL-3.0-only, https://github.com/distantsoil/homeroute";
    private static Video video;
    private static Context liveContext;
    private static final int FACTORY_IDLE = 0x485201;
    private static IBinder owner;
    private static int serial;
    private static boolean showing;
    private static Surface surface;
    private static long session;
    private static boolean sessionOpen;
    private static int stopping;
    private static boolean loaded, rendererInitialized;
    private static volatile boolean androidAuto;
    private static LiveReceiver liveReceiver;
    private static LiveGrant liveGrant;
    private static LivePicture livePicture;
    private static long liveReadiness, failedLiveSession;
    private static long factoryRetirement;
    private static boolean factoryRetirementPending;
    private static final IBinder.DeathRecipient death = new IBinder.DeathRecipient() {
        public void binderDied() { synchronized (Bridge.class) {
            if (owner != null && !owner.isBinderAlive()) {
                owner=null; surface=null; showing=false;
                retireFactoryTarget();
            }
        }}
    };

    private static final Binder service = new Binder() {
        @Override protected boolean onTransact(int code, Parcel data, Parcel reply, int flags) throws RemoteException {
            if (Binder.getCallingUid() != 1000) return false;
            if (code == FACTORY_IDLE && reply != null) {
                data.enforceInterface(HomeSurface.TOKEN);
                reply.writeInt(factoryIdle() ? 1 : 0);
                return true;
            }
            if (code != 1 && code != 2) return false;
            data.enforceInterface(HomeSurface.TOKEN);
            synchronized (Bridge.class) {
                if (code == 2) {
                    if (owner != null && data.readStrongBinder() == owner) {
                        notifyVisible(false);
                        if (owner != null) owner.unlinkToDeath(death,0);
                        owner=null; surface=null; showing=false;
                        retireFactoryTarget();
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
                boolean takingFactorySlot=owner == null;
                owner=next; serial=nextSerial; showing=false; Bridge.surface=surface;
                if (takingFactorySlot) {
                    if (livePicture != null && !factoryRetirementPending) notifyLiveUnavailable(livePicture.session);
                    if (liveGrant != null) retireLiveGrant(liveGrant);
                    MapHostProvider.changed();
                }
                video.target(surface,width,height);
            }
            return true;
        }
    };

    private static void retireFactoryTarget() {
        if (video == null) return;
        final long retirement=++factoryRetirement;
        factoryRetirementPending=true;
        video.target(null,0,0,() -> {
            synchronized (Bridge.class) {
                if (retirement != factoryRetirement) return;
                factoryRetirementPending=false;
                notifyLiveReady();
            }
        });
    }

    static synchronized boolean factoryIdle() {
        return owner == null && !factoryRetirementPending;
    }

    static synchronized boolean candidate() {
        return loaded && rendererInitialized && factoryIdle() && livePicture != null &&
                active(livePicture.session) && failedLiveSession != livePicture.session;
    }

    static synchronized long candidateSession() {
        return candidate() ? session : 0;
    }

    static synchronized boolean checkRenderer(Runnable callback) {
        return video != null && video.checkRenderer(callback);
    }

    // Private, read-only status. No SDK traffic or launcher surfaces use this service.
    static boolean otherFactoryIdle(boolean aa) {
        Parcel request = Parcel.obtain(), response = Parcel.obtain();
        try {
            String name = aa ? HomeSurface.SERVICE : HomeSurface.AA_SERVICE;
            IBinder other = (IBinder) Class.forName("android.os.ServiceManager")
                    .getMethod("checkService", String.class).invoke(null, name);
            if (other == null) return true;
            request.writeInterfaceToken(HomeSurface.TOKEN);
            return other.transact(FACTORY_IDLE, request, response, 0) && response.readInt() == 1;
        } catch (ReflectiveOperationException | RemoteException | RuntimeException unavailable) {
            return false;
        } finally {
            request.recycle();
            response.recycle();
        }
    }

    interface LiveOutput {
        boolean attach(long session, long grant, Surface surface, int width, int height);
        void revoke(long session, long grant);
        void close();
    }

    interface LiveListener {
        void onPictureReady(long session, boolean androidAuto, int width, int height);
        void onPictureUnavailable(long session, boolean androidAuto);
        void onPresented(long session, long grant);
        void onRetired(long session, long grant);
    }

    /** In-process endpoint for a trusted coordinator. No app-facing entry point. */
    static synchronized LiveReceiver openLiveReceiver(Handler callbacks, LiveListener listener) {
        if (liveReceiver != null || callbacks == null || listener == null) return null;
        liveReceiver=new LiveReceiver(callbacks,listener);
        notifyLiveReady();
        return liveReceiver;
    }

    static final class LiveReceiver implements LiveOutput {
        private final Handler callbacks;
        private final LiveListener listener;
        private long lastGrant;

        private LiveReceiver(Handler callbacks, LiveListener listener) {
            this.callbacks=callbacks; this.listener=listener;
        }

        // On rejection the caller still owns the surface wrapper.
        @Override public boolean attach(long token, long grant, Surface target, int width, int height) {
            synchronized (Bridge.class) {
                if (liveReceiver != this || liveGrant != null || owner != null ||
                        factoryRetirementPending || video == null ||
                        !loaded || !rendererInitialized || !active(token) ||
                        livePicture == null || livePicture.session != token || grant <= lastGrant ||
                        target == null || !target.isValid() ||
                        width < 1 || height < 1 || width > 1920 || height > 1080) return false;
                LiveGrant next=new LiveGrant(this,token,grant,target);
                liveGrant=next;
                if (!video.attachLiveTarget(target,width,height,token)) {
                    liveGrant=null;
                    return false;
                }
                lastGrant=grant;
                return true;
            }
        }

        @Override public void revoke(long token, long grant) {
            synchronized (Bridge.class) {
                if (liveGrant != null && liveGrant.receiver == this &&
                        liveGrant.session == token && liveGrant.id == grant) retireLiveGrant(liveGrant);
            }
        }

        @Override public void close() {
            synchronized (Bridge.class) {
                if (liveReceiver != this) return;
                liveReceiver=null;
                if (liveGrant != null && liveGrant.receiver == this) retireLiveGrant(liveGrant);
            }
        }
    }

    private static final class LivePicture {
        final long session;
        final int width, height;
        LivePicture(long session, int width, int height) {
            this.session=session; this.width=width; this.height=height;
        }
    }

    private static final class LiveGrant {
        final LiveReceiver receiver;
        final long session, id;
        final Surface target;
        boolean retiring, presented;
        LiveGrant(LiveReceiver receiver, long session, long id, Surface target) {
            this.receiver=receiver; this.session=session; this.id=id; this.target=target;
        }
    }

    static synchronized void livePictureLatched(long token, int width, int height) {
        if (!active(token) || failedLiveSession == token) return;
        if (livePicture != null && livePicture.session == token &&
                livePicture.width == width && livePicture.height == height) return;
        if (liveGrant != null) retireLiveGrant(liveGrant);
        livePicture=new LivePicture(token,width,height);
        notifyLiveReady();
    }

    static synchronized void livePictureUnavailable(long token) {
        if (livePicture != null && livePicture.session == token) {
            livePicture=null;
            MapHostProvider.changed();
            if (owner == null && !factoryRetirementPending) notifyLiveUnavailable(token);
        }
        if (liveGrant != null && liveGrant.session == token) retireLiveGrant(liveGrant);
    }

    private static void notifyLiveReady() {
        MapHostProvider.changed();
        final LiveReceiver receiver=liveReceiver;
        final LivePicture picture=livePicture;
        if (receiver == null || picture == null || owner != null || factoryRetirementPending ||
                !active(picture.session)) return;
        final boolean aa=androidAuto;
        final long readiness=++liveReadiness;
        receiver.callbacks.post(() -> {
            synchronized (Bridge.class) {
                if (liveReceiver != receiver || liveReadiness != readiness || livePicture != picture ||
                        owner != null || factoryRetirementPending || !active(picture.session)) return;
            }
            receiver.listener.onPictureReady(picture.session,aa,picture.width,picture.height);
        });
    }

    private static void notifyLiveUnavailable(final long token) {
        ++liveReadiness;
        final LiveReceiver receiver=liveReceiver;
        if (receiver == null) return;
        final boolean aa=androidAuto;
        receiver.callbacks.post(() -> {
            synchronized (Bridge.class) {
                if (liveReceiver != receiver) return;
            }
            receiver.listener.onPictureUnavailable(token,aa);
        });
    }

    static synchronized boolean livePresentable(Surface target, long token) {
        return liveGrant != null && !liveGrant.retiring && liveGrant.target == target &&
                liveGrant.session == token && active(token) && owner == null && !factoryRetirementPending;
    }

    static synchronized void livePresented(Surface target, long token) {
        if (!livePresentable(target,token) || liveGrant.presented) return;
        final LiveGrant grant=liveGrant;
        grant.presented=true;
        grant.receiver.callbacks.post(() -> {
            synchronized (Bridge.class) {
                if (liveGrant != grant || !livePresentable(grant.target,grant.session)) return;
            }
            grant.receiver.listener.onPresented(grant.session,grant.id);
        });
    }

    static synchronized void liveTargetFailed(Surface target, long token) {
        if (!livePresentable(target,token)) return;
        failedLiveSession=token;
        livePictureUnavailable(token);
    }

    private static void retireLiveGrant(final LiveGrant grant) {
        if (grant.retiring) return;
        grant.retiring=true;
        video.retireLiveTarget(grant.target,() -> {
            synchronized (Bridge.class) {
                if (liveGrant != grant) return;
                liveGrant=null;
            }
            grant.receiver.callbacks.post(() -> grant.receiver.listener.onRetired(grant.session,grant.id));
        });
    }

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
            liveContext=context;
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
            if (liveContext != null) {
                LiveProvider.install(liveContext, androidAuto);
                MapHostProvider.install(liveContext, androidAuto);
                liveContext = null;
            }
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
            livePictureUnavailable(session);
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
        livePictureUnavailable(session);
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
            retireFactoryTarget();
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
        livePictureUnavailable(token);
        notifyVisible(false);
        if (video != null) video.stop(token);
    }
    private static native boolean initialize();
    private static native void ready();
    private static native void shutdown();
}
