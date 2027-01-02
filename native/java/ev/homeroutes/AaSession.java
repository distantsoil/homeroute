// Copyright 2026 distantsoil
// SPDX-License-Identifier: AGPL-3.0-only
package ev.homeroutes;

import android.content.Context;
import android.util.Log;
import java.io.DataInputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HashSet;

/** Optional factory GPM Home display for reviewed receiver layouts. */
public final class AaSession {
    private static final String TAG = "HomeRouteAA";
    private static final String PROTOCOL = "com.google.android.projection.protocol.";
    private static final String RECEIVER = "/system/lib/libautoreceiver_infobank.so";
    private static final String[] RECEIVERS = {
        // Stock May 2026 US EV6.
        "eff8c509b0534950b5e7eeac9e4505e3ab92eb5e4cace27371c254281baa2840",
        // The same file under Turn-by-Turn 1.4.6 and EV Routing 1.3.4: video, input and router code unchanged.
        "cdc8af8cd89a8caefc568122932cde930518226d51002d1d69664bae7584617a",
    };
    private static final String LIB = "/data/nemesis/apps/homeroute/files/libhomeroute_aa.so";
    private static final String ARM = "sys.ehr.aa_test";
    static final File SETTINGS = new File("/data/nemesis/settings/homeroute");
    private static final int MAP = 1, CARD = 2, CLUSTER = 3, VIEW = 3, HD = 4, CLEAN = 8;
    private static final int USB = 1, WIRELESS = 2, VIDEO = 14, INPUT = 15;
    private static Boolean supported;
    private static Object owner, video, input;

    private AaSession() {}

    // Only fixed stages cross the diagnostic boundary. Never pass a device, intent or serial.
    private static void note(String key, String value) {
        Log.i(TAG,key+"="+value);
        try {
            Class.forName("android.os.SystemProperties").getMethod("set",String.class,String.class)
                    .invoke(null,"sys.ehr.aa."+key,value);
        } catch (ReflectiveOperationException | RuntimeException | LinkageError error) {
            Log.i(TAG,"Diagnostic property unavailable");
        }
    }

    public static void cable(boolean enabled) {
        note("usb",enabled ? "cable-on" : "cable-off");
        note("stage","not-started");
    }

    public static void admission(int mode, boolean allowed) {
        if (mode == USB) note("usb",allowed ? "start-allowed" : "start-blocked");
        else if (mode == WIRELESS) Log.i(TAG,allowed ? "wireless-start-allowed" : "wireless-start-blocked");
    }

    public static void device(boolean allowed) {
        note("usb",allowed ? "device-allowed" : "device-blocked");
    }

    // Wireless can initialize twice before admission. Only start() registers endpoints.
    public static synchronized void warm(Context context, int mode) {
        if (owner != null) return;
        try {
            if (profile(SETTINGS,mode) == 0) return;
            if (supported == null) {
                supported = exactReceiver();
                if (supported) System.load(LIB);
            }
            if (!supported) {
                note("stage","unreviewed-receiver");
                return;
            }
            note("stage","warming");
            Bridge.bootAa(context);
        } catch (IOException | NoSuchAlgorithmException | ReflectiveOperationException | LinkageError | RuntimeException error) {
            supported = false;
            note("stage","warm-failed");
            Log.w(TAG,"Optional receiver unavailable",error);
        }
    }

    public static synchronized void start(Object gal, int mode) {
        if (owner != null) return;
        try {
            int profile = profile(SETTINGS,mode);
            if (profile == 0) {
                if (mode == USB || mode == WIRELESS) note("stage","primary-only");
                return;
            }
            Log.i(TAG,mode == WIRELESS ? "transport=wireless" : "transport=usb");
            if (!Boolean.TRUE.equals(supported)) {
                if (supported == null) note("stage","receiver-unavailable");
                return;
            }
            Class<?> receiver = gal.getClass();
            ClassLoader loader = receiver.getClassLoader();
            // The other stock shutdown branch does not release the native router.
            if ((Integer)loader.loadClass("com.google.android.projection.sink.d.d")
                    .getMethod("bF").invoke(null) >= 15) {
                note("stage","unreviewed-shutdown");
                return;
            }
            Context context = (Context)receiver.getMethod("getContext").invoke(gal);
            if (!Bridge.bootAa(context)) {
                note("stage","renderer-not-ready");
                return;
            }
            long nativeGal = field(receiver,"mNativeGalReceiver").getLong(gal);
            if (nativeGal == 0) {
                note("stage","no-router");
                return;
            }
            String view=(profile & VIEW) == MAP ? "map" : (profile & VIEW) == CARD ? "card" : "cluster";
            note("stage",view);
            Class<?> sink = loader.loadClass(PROTOCOL + "VideoSink");
            Class<?> listener = loader.loadClass(PROTOCOL + "VideoSink$ProjectionListener");
            Class<?> source = loader.loadClass(PROTOCOL + "InputSource");
            Class<?> inputListener = loader.loadClass(PROTOCOL + "GalReceiver$AppMessageListener");
            Object videoCandidate = sink.getConstructor(receiver,listener).newInstance(gal,
                    Proxy.newProxyInstance(loader,new Class<?>[]{listener},(proxy, method, args) -> {
                        if (method.getDeclaringClass() == Object.class) {
                            if ("equals".equals(method.getName())) return proxy == args[0];
                            if ("hashCode".equals(method.getName())) return System.identityHashCode(proxy);
                            return TAG;
                        }
                        String name=method.getName();
                        if ("onPreparedVideo".equals(name)) note("stage","prepared");
                        else if ("onSourceVideoConfigChanged".equals(name)) {
                            note("stage","selected-"+args[0]+"x"+args[1]);
                            Log.i(TAG,"view="+view+" resolution="+((profile & HD) != 0 ? "native" : "480p")
                                    +" guidance="+((profile & CLEAN) != 0 ? "clean" : "standard"));
                        } else if ("onVideoFocusRequest".equals(name) || "onVideoFocusModeChange".equals(name))
                            Log.i(TAG,name+" mode="+args[0]);
                        return null;
                    }));
            Object inputCandidate = source.getConstructor(receiver,inputListener).newInstance(gal,(Object)null);
            boolean attached = false;
            try {
                // The stock Java init of InputSource registers it immediately. Register the pair together instead.
                if ((Integer)method(sink,"nativeInit",int.class,long.class,boolean.class)
                        .invoke(videoCandidate,VIDEO,nativeGal,true) != 0 ||
                    (Integer)method(source,"nativeInit",int.class,long.class)
                        .invoke(inputCandidate,INPUT,nativeGal) != 0) {
                    note("stage","init-refused");
                    return;
                }
                // Keep one advertised credit even with spare buffers for overlapping arrivals.
                method(sink,"nativeSetMaxUnackedFrames",int.class).invoke(videoCandidate,1);
                method(sink,"nativeSetCodecType",int.class).invoke(videoCandidate,3);
                configureVideo(videoCandidate,profile);
                Bridge.aaOptions(profile);
                attached = nativeAttach(gal,videoCandidate,inputCandidate,profile);
                if (attached) {
                    owner=gal; video=videoCandidate; input=inputCandidate;
                    note("stage","registered");
                } else note("stage","attach-refused");
            } finally {
                if (!attached) {
                    release(videoCandidate,"mNativeVideoSink");
                    release(inputCandidate,"mNativeInputSource");
                }
            }
        } catch (ReflectiveOperationException | LinkageError | RuntimeException error) {
            note("stage","start-failed");
            Log.w(TAG,"Auxiliary startup failed; primary only",error);
        }
    }

    static void configureVideo(Object videoSink, int profile) throws ReflectiveOperationException {
        // Clean needs the full picture to crop the right-hand card locally.
        boolean hd=(profile & HD) != 0;
        boolean crop=(profile & CLEAN) != 0;
        int width=hd ? (crop ? 1280 : 832) : 800;
        // GPM's sourceVideoConfigCallback indexes the Java list populated by addSupportedConfiguration.
        Class<?> sink = videoSink.getClass();
        sink.getMethod("nearestVideoConfiguration", int.class, int.class, int.class, int.class, int.class, int.class)
                .invoke(videoSink, width, hd ? 720 : 480, hd ? 240 : 160, 160, 30, 0);
        sink.getMethod("addSupportedConfiguration").invoke(videoSink);
    }

    public static synchronized void version(Object gal, int major, int minor) {
        if (owner == gal) Log.i(TAG,"version-response="+major+"."+minor);
    }

    public static synchronized void primaryFocus(Object gal, int mode) {
        if (owner == gal) Bridge.aaPrimaryFocus(mode);
    }

    public static synchronized void closing(Object gal) {
        if (owner != null && owner == gal) nativeClosing();
    }

    public static synchronized void stop(Object gal) {
        if (owner != gal) return;
        try {
            nativeDetach(gal);
            release(video,"mNativeVideoSink");
            release(input,"mNativeInputSource");
            owner=null; video=null; input=null;
            note("stage","detached");
        } catch (LinkageError | RuntimeException error) {
            Log.w(TAG,"Auxiliary cleanup unavailable; no new auxiliary session",error);
        }
    }

    private static void release(Object endpoint, String handle) {
        try {
            Class<?> type=endpoint.getClass();
            if (field(type,handle).getLong(endpoint) != 0) type.getMethod("shutdown").invoke(endpoint);
        } catch (ReflectiveOperationException | LinkageError | RuntimeException error) {
            Log.w(TAG,"Auxiliary endpoint cleanup failed",error);
        }
    }

    static int profile(File settings, int transport) throws ReflectiveOperationException {
        if (transport != USB && transport != WIRELESS) return 0;
        String override=(String)Class.forName("android.os.SystemProperties").getMethod("get",String.class)
                .invoke(null,ARM);
        if (!"".equals(override)) return 0;
        try {
            return readSettings(settings).profile;
        } catch (IOException | SecurityException error) {
            Log.i(TAG,"Settings unavailable");
            return 0;
        }
    }

    // Both receivers read the same bounded file. Android Auto Off must not revoke CarPlay.
    static final class SavedSettings {
        final int profile;
        final boolean shareWithCcnc;
        SavedSettings(int profile, boolean shareWithCcnc) {
            this.profile = profile;
            this.shareWithCcnc = shareWithCcnc;
        }
    }

    static SavedSettings readSettings(File file) throws IOException {
        if (!file.equals(file.getCanonicalFile())) return new SavedSettings(0,false);
        long size=file.length();
        if (size == 0 || size > 4096 || !file.isFile()) return new SavedSettings(0,false);
        byte[] bytes=new byte[(int)size];
        try (DataInputStream stream=new DataInputStream(new FileInputStream(file))) {
            stream.readFully(bytes);
            if (stream.read() != -1) return new SavedSettings(0,false);
        }
        int view=CLUSTER, resolution=HD, guidance=CLEAN;
        boolean share=false;
        HashSet<String> seen=new HashSet<>();
        for (String line : new String(bytes,"UTF-8").split("\\r?\\n")) {
            if (line.isEmpty() || line.startsWith("#")) continue;
            int separator=line.indexOf('=');
            if (separator <= 0 || !seen.add(line.substring(0,separator))) return new SavedSettings(0,false);
            switch (line) {
                case "map-content=map":
                case "map-content=card":
                case "map-content=both":
                case "cp-resolution=native":
                case "cp-resolution=540p":
                case "aa-view=cluster":
                case "aa-resolution=native":
                case "aa-guidance=clean":
                case "aa-protocol=standard":
                case "aa-protocol=extended": break; // Ignore old trial preferences; keep the factory protocol.
                case "ccnc-map=off": break;
                case "ccnc-map=on": share=true; break;
                case "aa-view=off": view=0; break;
                case "aa-view=map": view=MAP; break;
                case "aa-view=card": view=CARD; break;
                case "aa-resolution=480p": resolution=0; break;
                case "aa-guidance=standard": guidance=0; break;
                default: return new SavedSettings(0,false);
            }
        }
        if (seen.isEmpty()) return new SavedSettings(0,false);
        int profile = view == 0 ? 0 : view | resolution | (view == CLUSTER ? guidance : 0);
        return new SavedSettings(profile, share);
    }

    private static boolean exactReceiver() throws IOException, NoSuchAlgorithmException {
        MessageDigest digest=MessageDigest.getInstance("SHA-256");
        try (FileInputStream stream=new FileInputStream(RECEIVER)) {
            byte[] buffer=new byte[16384];
            int n;
            while ((n=stream.read(buffer)) != -1) digest.update(buffer,0,n);
        }
        StringBuilder actual=new StringBuilder(64);
        for (byte b : digest.digest()) actual.append(String.format("%02x",b));
        for (String reviewed : RECEIVERS) if (reviewed.contentEquals(actual)) return true;
        return false;
    }

    private static Method method(Class<?> type, String name, Class<?>... parameters) throws NoSuchMethodException {
        Method method=type.getDeclaredMethod(name,parameters);
        method.setAccessible(true);
        return method;
    }

    private static Field field(Class<?> type, String name) throws NoSuchFieldException {
        Field field=type.getDeclaredField(name);
        field.setAccessible(true);
        return field;
    }

    private static native boolean nativeAttach(Object gal, Object video, Object input, int profile);
    private static native void nativeClosing();
    private static native void nativeDetach(Object gal);
}
