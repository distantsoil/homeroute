// Copyright 2026 distantsoil
// SPDX-License-Identifier: AGPL-3.0-only
package ev.homeroutes;

import android.os.Handler;
import android.os.HandlerThread;
import android.os.Looper;
import android.os.ServiceManager;
import android.os.Binder;
import android.os.SystemProperties;
import android.util.Log;
import java.io.File;
import java.lang.reflect.Field;
import java.nio.FloatBuffer;
import java.nio.file.Files;
import java.security.Permission;

/** Host control-flow tests only: no JNI, real HandlerThread, Dalvik, codec or EGL. */
public final class StartupTest {
    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
    private static Object get(Class<?> type, Object instance, String name) throws Exception {
        Field field = type.getDeclaredField(name);
        field.setAccessible(true);
        return field.get(instance);
    }
    private static void failure(boolean reject) {
        Throwable original = new NoClassDefFoundError("Synthetic startup linkage failure");
        SystemProperties.values.put("sys.ehr.status", "missing:CFDictionaryGetValue");
        SystemProperties.reject = reject;
        Bridge.startupFailure("Receiver initialization", original);
        check(Log.firstError == original, "Original diagnostic lost");
        check("missing:CFDictionaryGetValue".equals(SystemProperties.values.get("sys.ehr.status")),
            "Java failure replaced the specific native failure");
        if (reject) {
            check(!SystemProperties.values.containsKey("sys.ehr.java"), "Rejected property appeared successful");
            check(Log.errors == 2, "Property failure must remain visible in logcat");
        } else {
            check("Receiver initialization failed".equals(SystemProperties.values.get("sys.ehr.java")),
                "Java failure was not retained for later capture");
            check(Log.errors == 1, "Unexpected diagnostic failure");
            Bridge.failure("AVC decode", new IllegalStateException("Synthetic frame error"));
            check("Receiver initialization failed".equals(SystemProperties.values.get("sys.ehr.java")),
                "Frame errors replaced the retained startup failure");
        }
    }
    @SuppressWarnings("removal")
    private static void nativeLoadFailure() throws Exception {
        final UnsatisfiedLinkError original = new UnsatisfiedLinkError("Synthetic native load failure");
        SystemProperties.values.put("sys.ehr.java", "Old startup failure");
        SecurityManager previous = System.getSecurityManager();
        // Never attempt to open the production absolute path on the host.
        System.setSecurityManager(new SecurityManager() {
            @Override public void checkPermission(Permission permission) {}
            @Override public void checkLink(String library) {
                check("".equals(SystemProperties.values.get("sys.ehr.java")),
                    "New boot attempt did not clear the stale startup failure");
                throw original;
            }
        });
        try { Bridge.boot(null); }
        finally { System.setSecurityManager(previous); }
        check(Log.firstError == original, "Native load failure escaped or was replaced");
        check(!(Boolean) get(Bridge.class, null, "loaded"), "Failed startup was published as loaded");
        check(get(Bridge.class, null, "video") == null, "Renderer was constructed after failed native load");
        check("Native receiver load failed".equals(SystemProperties.values.get("sys.ehr.java")),
            "Early native load failure was not retained");
    }
    private static void constructor() throws Exception {
        Video video = new Video(null);
        FloatBuffer vertices = (FloatBuffer) get(Video.class, video, "vertices");
        check(vertices.position() == 0 && vertices.get(0) == -1 && vertices.get(15) == 1,
            "Constructor did not prepare the vertex buffer");
        Handler gl = (Handler) get(Video.class, video, "gl");
        check(get(Video.class, video, "input") != null,
            "Renderer input callback was not assigned during construction");
        check(!(Boolean) get(Video.class, video, "initialized"), "Renderer claimed hardware readiness early");
        // Taking, not running, the first job intentionally leaves codec/EGL untested.
        check(gl.take() != null, "Renderer hardware initialization was not queued");
        check(!(Boolean) get(Bridge.class, null, "loaded"), "Constructor enabled JNI by itself");
    }
    private static void boot(boolean early, boolean retry, boolean wrongBinder, boolean deferGraphics) throws Exception {
        final Runnable initializeGraphics=new Runnable() { public void run() {
            try {
                Video renderer=(Video)get(Bridge.class,null,"video");
                ((Handler)get(Video.class,renderer,"gl")).runAll();
            } catch (Exception error) { throw new AssertionError(error); }
            check(DecoderFixture.readyCalls == 0,"Graphics enabled native receiver before publication was verified");
        }};
        ServiceManager.reject=retry;
        if (wrongBinder) ServiceManager.service=new Binder();
        if (early) ServiceManager.duringAdd=initializeGraphics;
        Bridge.boot(null);
        Video renderer=(Video)get(Bridge.class,null,"video");
        check(renderer != null && HandlerThread.starts == 1,"Boot did not construct exactly one renderer");
        if (retry) {
            check(!(Boolean)get(Bridge.class,null,"loaded") && DecoderFixture.readyCalls == 0,
                "Silent addService failure enabled the receiver");
            check("Surface service registration failed".equals(SystemProperties.values.get("sys.ehr.java")),
                "Silent publication failure lost its diagnostic");
            if (!early && !deferGraphics) initializeGraphics.run();
            check("Surface service registration failed".equals(SystemProperties.values.get("sys.ehr.java")),
                "Asynchronous graphics initialization erased the publication error");
            check(Log.firstError != null,"Silent failure was not diagnosed");
            ServiceManager.reject=false;
            new Handler(Looper.getMainLooper()).runDelayed();
            check(get(Bridge.class,null,"video") == renderer && HandlerThread.starts == 1,
                "Publication retry duplicated the worker");
            if (deferGraphics) {
                check(DecoderFixture.creates == 0 && DecoderFixture.readyCalls == 0,
                    "Publication retry ran graphics or enabled receiver before graphics");
                ((Handler)get(Video.class,renderer,"gl")).runAll();
            }
            check(DecoderFixture.creates == 1,"Publication retry duplicated the decoder probe");
        } else if (!early) {
            check((Boolean)get(Bridge.class,null,"loaded") && DecoderFixture.readyCalls == 0,
                "Publication enabled receiver before graphics initialization");
            ((Handler)get(Video.class,renderer,"gl")).runAll();
        }
        check(ServiceManager.checkService(HomeSurface.SERVICE) == get(Bridge.class,null,"service"),
            "Successful boot did not publish its own Binder");
        check((Boolean)get(Bridge.class,null,"loaded") && DecoderFixture.readyCalls == 1,
            "Readiness was lost or duplicated across publication/graphics ordering");
        check("".equals(SystemProperties.values.get("sys.ehr.java")),
            "A healthy receiver retained an obsolete publication failure");
        check(DecoderFixture.loads == 2 && DecoderFixture.initializations == 1,
            "Publication retry reloaded or reinitialized native receiver");
        Bridge.boot(null);
        check(DecoderFixture.readyCalls == 1 && ServiceManager.publications == (retry ? 2 : 1),
            "Repeated boot duplicated publication/readiness");
    }

    private static void publicationRetryWithFailedGraphics() throws Exception {
        ServiceManager.reject=true;
        Bridge.boot(null);
        Video renderer=(Video)get(Bridge.class,null,"video");
        check(renderer != null && !(Boolean)get(Bridge.class,null,"loaded"),"Publication failure did not fail boot");
        android.opengl.GLES20.failFragment=true;
        ((Handler)get(Video.class,renderer,"gl")).runAll();
        check("GL initialization failed".equals(SystemProperties.values.get("sys.ehr.java")),
            "Queued graphics failure did not retain its diagnostic");
        android.opengl.GLES20.failFragment=false;
        ServiceManager.reject=false;
        new Handler(Looper.getMainLooper()).runDelayed();
        check((Boolean)get(Bridge.class,null,"loaded") && !(Boolean)get(Bridge.class,null,"rendererInitialized")
                && DecoderFixture.readyCalls == 0,"Publication retry enabled a failed renderer");
        check("GL initialization failed".equals(SystemProperties.values.get("sys.ehr.java")),
            "Publication-only retry erased the renderer failure");
        check(get(Bridge.class,null,"video") == renderer && HandlerThread.starts == 1
                && DecoderFixture.creates == 1 && DecoderFixture.initializations == 1,
            "Publication-only retry duplicated renderer or native initialization");
    }

    private static void publicationStaysUnavailable() throws Exception {
        ServiceManager.reject=true;
        Bridge.boot(null);
        Video renderer=(Video)get(Bridge.class,null,"video");
        ((Handler)get(Video.class,renderer,"gl")).runAll();
        Handler main=new Handler(Looper.getMainLooper());
        main.runDelayed();
        main.runDelayed();
        check(ServiceManager.publications == 2 && DecoderFixture.readyCalls == 0,
            "Unavailable Binder service retried indefinitely or enabled the receiver");
        check("Surface service registration failed".equals(SystemProperties.values.get("sys.ehr.java")),
            "Exhausted publication retry did not retain its failure");
    }

    // GPM's callback indexes the Java list, not the native discovery response.
    public static final class VideoSink {
        private final java.util.List<int[]> modes = new java.util.ArrayList<>();
        private int[] selected;

        public void nearestVideoConfiguration(int width, int height, int dpi, int realDpi, int fps, int depth) {
            selected = new int[]{width, height, dpi, realDpi, fps, depth};
        }

        public void addSupportedConfiguration() {
            modes.add(selected);
        }
    }

    private static void aaVideoConfig() throws Exception {
        for (int profile : new int[]{3,11,7,15}) {
            VideoSink sink = new VideoSink();
            AaSession.configureVideo(sink,profile);
            int[] expected = profile == 3 || profile == 11 ? new int[]{800,480,160,160,30,0}
                : profile == 15 ? new int[]{1280,720,240,160,30,0} : new int[]{832,720,240,160,30,0};
            check(sink.modes.size() == 1 && java.util.Arrays.equals(sink.modes.get(0),expected),
                "Wrong source mode at index zero for auxiliary profile "+profile);
        }
    }

    private static void aaAdmission() throws Exception {
        String usb="sys.ehr.aa.usb", stage="sys.ehr.aa.stage";
        AaSession.cable(false);
        check("cable-off".equals(SystemProperties.get(usb)), "Cable refusal lost");
        AaSession.cable(true);
        AaSession.admission(1,false);
        check("start-blocked".equals(SystemProperties.get(usb)), "Busy receiver mistaken for phone refusal");
        AaSession.admission(1,true);
        AaSession.device(false);
        check("device-blocked".equals(SystemProperties.get(usb)), "Device refusal lost");
        AaSession.device(true);
        check("device-allowed".equals(SystemProperties.get(usb)), "Per-phone approval lost");
        SystemProperties.set("sys.ehr.aa_test","0");
        AaSession.warm(null,1);
        AaSession.start(new Object(),1);
        check("primary-only".equals(SystemProperties.get(stage)), "Disabled USB was not primary-only");
        SystemProperties.set(stage,"idle");
        AaSession.warm(null,2);
        AaSession.start(new Object(),2);
        check("primary-only".equals(SystemProperties.get(stage)), "Wireless ignored Off");
        SystemProperties.set("sys.ehr.aa_test","");
        SystemProperties.set(stage,"idle");
        AaSession.warm(null,0);
        AaSession.start(new Object(),0);
        check("idle".equals(SystemProperties.get(stage)) && get(AaSession.class,null,"supported")==null &&
              DecoderFixture.loads==0 && HandlerThread.starts==0 && ServiceManager.publications==0,
              "Idle path started auxiliary work");
        SystemProperties.reject=true;
        AaSession.device(false);
        check("device-allowed".equals(SystemProperties.get(usb)), "Rejected diagnostic changed admission");
    }

    private static void aaProfile(File file, int expected) throws Exception {
        for (int transport : new int[]{1,2,1}) {
            check(AaSession.profile(file,transport)==expected, "Wrong saved view on transport "+transport);
        }
        check(AaSession.profile(file,0)==0 && AaSession.profile(file,3)==0,
            "Offered a second screen on an unknown transport");
    }

    private static void aaProfiles() throws Exception {
        File file=File.createTempFile("homeroute-settings-", ".txt");
        try {
            String cluster="map-content=card\r\naa-view=cluster\r\naa-resolution=native\r\naa-guidance=clean\r\n";
            Files.write(file.toPath(),"map-content=both\n".getBytes("UTF-8"));
            aaProfile(file,15);
            check(!AaSession.readSettings(file).shareWithCcnc, "Missing opt-in");
            for (String resolution : new String[]{"native","540p"}) {
                Files.write(file.toPath(),("cp-resolution="+resolution+"\n"+cluster).getBytes("UTF-8"));
                aaProfile(file,15);
            }
            for (String value : new String[]{"on","off"}) {
                Files.write(file.toPath(),(cluster+"ccnc-map="+value+"\n").getBytes("UTF-8"));
                aaProfile(file,15);
                check(AaSession.readSettings(file).shareWithCcnc == "on".equals(value), "MapHost consent");
            }
            Files.write(file.toPath(),"aa-view=off\nccnc-map=on\n".getBytes("UTF-8"));
            aaProfile(file,0);
            check(AaSession.readSettings(file).shareWithCcnc, "Android Auto Off also disabled CarPlay");
            for (String previous : new String[]{"standard","extended"}) {
                Files.write(file.toPath(),(cluster+"aa-protocol="+previous).getBytes("UTF-8"));
                aaProfile(file,15);
            }
            SystemProperties.set("sys.ehr.aa_test","0");
            aaProfile(file,0);
            SystemProperties.set("sys.ehr.aa_test","");
            Files.write(file.toPath(),"aa-view=off".getBytes("UTF-8"));
            aaProfile(file,0);
            Files.write(file.toPath(),"aa-view=map\naa-guidance=clean".getBytes("UTF-8"));
            aaProfile(file,5);
            Files.write(file.toPath(),"aa-view=card\naa-resolution=480p\naa-guidance=clean".getBytes("UTF-8"));
            aaProfile(file,2);
            Files.write(file.toPath(),"aa-view=cluster\naa-resolution=480p\naa-guidance=standard".getBytes("UTF-8"));
            aaProfile(file,3);
            for (String malformed : new String[]{"ccnc-map=yes", "ccnc-map=on\nccnc-map=on", "aa-view=Cluster", "aa-resolution=720p", "aa-guidance=clean x",
                    "aa-view=map\naa-view=cluster", "aa-guidance=clean\0","",cluster+new String(new char[4096])}) {
                Files.write(file.toPath(),malformed.getBytes("UTF-8"));
                aaProfile(file,0);
                check(!AaSession.readSettings(file).shareWithCcnc, "Malformed preferences authorized a host");
            }
            Files.delete(file.toPath());
            aaProfile(file,0);
        } finally {
            Files.deleteIfExists(file.toPath());
        }
    }

    public static void main(String[] args) throws Exception {
        switch (args[0]) {
            case "failure": failure(false); break;
            case "denied": failure(true); break;
            case "load": nativeLoadFailure(); break;
            case "constructor": constructor(); break;
            case "boot-before": boot(true,false,false,false); break;
            case "boot-after": boot(false,false,false,false); break;
            case "boot-retry-before": boot(true,true,false,false); break;
            case "boot-retry-after": boot(false,true,false,false); break;
            case "boot-retry-deferred": boot(false,true,false,true); break;
            case "boot-wrong-binder": boot(true,true,true,false); break;
            case "boot-failed-graphics": publicationRetryWithFailedGraphics(); break;
            case "boot-unavailable": publicationStaysUnavailable(); break;
            case "aa-profiles": aaProfiles(); break;
            case "aa-video-config": aaVideoConfig(); break;
            case "aa-admission": aaAdmission(); break;
            default: throw new AssertionError("Unknown startup case: " + args[0]);
        }
    }
}
