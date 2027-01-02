// Copyright 2026 distantsoil
// SPDX-License-Identifier: AGPL-3.0-only
package ev.homeroutes;

import android.content.Context;
import android.graphics.SurfaceTexture;
import android.opengl.EGL14;
import android.opengl.EGLConfig;
import android.opengl.EGLContext;
import android.opengl.EGLDisplay;
import android.opengl.EGLSurface;
import android.opengl.GLES11Ext;
import android.opengl.GLES20;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.SystemClock;
import android.util.Log;
import android.view.Surface;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;

/** Independent software AVC decoder; never opens the OEM Direct.Player decoder. */
final class Video {
    private static final int AA_WIDTH = 800, AA_HEIGHT = 480, AA_MAX_CONFIG = 65536;
    // shortcut: phones send past the one advertised credit (three seen), raise if "overrun" still appears.
    private static final int AA_SLOTS = 8;
    private static final int AA_RECOVERY_INTERVAL_MS = 10000;
    private final HandlerThread thread = new HandlerThread("HomeRoutes-video");
    private final Handler gl;
    private final Context appContext;
    private final boolean androidAuto;
    private boolean aaNeedsIdr = true;
    int aaOptions;
    private AaPacket[] aaSlots;
    private int aaReceived, aaBusy, aaWaiting, aaAccepted, aaPeak, aaNearFull;
    private int aaOccupied;
    private AaRecovery aaRecovery;
    private boolean aaLatched;
    private long aaNextRecovery;
    private boolean cropCard;
    private volatile int aaDecoded, aaSwaps;
    private long aaLastArrival;
    private Capture capture;
    private long captureSession;
    private EGLDisplay display;
    private EGLContext context;
    private EGLConfig config;
    private EGLSurface pbuffer, window;
    private boolean factoryRetirementUnknown;
    private Surface target, decoderSurface;
    private EGLSurface liveWindow;
    private Surface liveTarget;
    private int liveWidth, liveHeight;
    private SurfaceTexture frames;
    private long decoder;
    private ByteBuffer annexB, configuration;
    private final FloatBuffer vertices = ByteBuffer.allocateDirect(16 * 4).order(ByteOrder.nativeOrder()).asFloatBuffer();
    private final float[] transform = new float[16];
    private int program, texture, width, height, targetWidth, targetHeight, p, uv, matrix, image;
    private boolean frameReady, calibratedFrame, initialized, contextLost, recoveryPending, retryWindow;
    private final Object gate = new Object();
    private ByteBuffer packet, header;
    private int nalBytes, packetWidth, packetHeight, result;
    private long decoderSession, packetSession, failedSession;
    private boolean reconfigure, pending, expired;
    private String renderStage, failureStage;
    private int timestampFlags, reportedTimestampFlags = -1;
    private long lastTimestamp;

    Video(Context appContext) { this(appContext,false); }

    Video(Context appContext, boolean aa) {
        this.appContext=appContext;
        androidAuto=aa;
        vertices.put(new float[]{-1,-1,0,0, 1,-1,1,0, -1,1,0,1, 1,1,1,1}).position(0);
        thread.start(); gl = new Handler(thread.getLooper());
        gl.post(new Runnable() { public void run() {
            String stage="Software decoder allocation";
            try {
                long probe=androidAuto ? decoderCreateAa(null,AA_WIDTH,AA_HEIGHT) : decoderCreate(null,832,720);
                if (probe == 0) throw new IllegalStateException("Independent software AVC decoder unavailable");
                stage="Software decoder release";
                decoderDestroy(probe);
                stage="GL initialization";
                initialize(); initialized = true;
                if (androidAuto) {
                    stage="AA frame buffers";
                    aaSlots=new AaPacket[AA_SLOTS];
                    for (int i=0; i<AA_SLOTS; i++) aaSlots[i]=new AaPacket();
                    configuration=ByteBuffer.allocate(AA_MAX_CONFIG);
                    configuration.limit(0);
                }
                renderStatus("waiting-frame");
                Bridge.rendererReady();
            } catch (RuntimeException | LinkageError | OutOfMemoryError e) {
                initialized=false;
                aaSlots=null;
                configuration=null;
                Bridge.startupFailure(stage,e);
                releaseGraphics();
            }
        }});
    }

    private int shader(int kind, String text) {
        int shader = GLES20.glCreateShader(kind);
        GLES20.glShaderSource(shader, text); GLES20.glCompileShader(shader);
        int[] status = new int[1]; GLES20.glGetShaderiv(shader, GLES20.GL_COMPILE_STATUS, status, 0);
        if (status[0] == 0) { GLES20.glDeleteShader(shader); throw new IllegalStateException("Shader compile failed"); }
        return shader;
    }

    private void initialize() {
        contextLost=false;
        if (display == null) {
            EGLDisplay acquired=EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY);
            int[] version = new int[2];
            if (!EGL14.eglInitialize(acquired, version, 0, version, 1))
                throw new IllegalStateException("EGL initialize failed");
            // Keep one display initialization for this process-lifetime renderer, including context rebuilds.
            display=acquired;
        }
        EGLConfig[] choices = new EGLConfig[1]; int[] count = new int[1];
        int[] attributes = {EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT,
            EGL14.EGL_SURFACE_TYPE, EGL14.EGL_WINDOW_BIT | EGL14.EGL_PBUFFER_BIT,
            EGL14.EGL_RED_SIZE,8,EGL14.EGL_GREEN_SIZE,8,EGL14.EGL_BLUE_SIZE,8,EGL14.EGL_ALPHA_SIZE,8,EGL14.EGL_NONE};
        if (!EGL14.eglChooseConfig(display, attributes, 0, choices, 0, 1, count, 0) || count[0] == 0)
            throw new IllegalStateException("No EGL config");
        config = choices[0];
        context = EGL14.eglCreateContext(display, config, EGL14.EGL_NO_CONTEXT,
            new int[]{EGL14.EGL_CONTEXT_CLIENT_VERSION,2,EGL14.EGL_NONE},0);
        if (context == EGL14.EGL_NO_CONTEXT) throw eglFailure("EGL context creation");
        pbuffer = EGL14.eglCreatePbufferSurface(display, config,new int[]{EGL14.EGL_WIDTH,1,EGL14.EGL_HEIGHT,1,EGL14.EGL_NONE},0);
        if (pbuffer == EGL14.EGL_NO_SURFACE) throw eglFailure("EGL pbuffer creation");
        current(pbuffer);
        int vertex=0, fragment=0;
        try {
            vertex = shader(GLES20.GL_VERTEX_SHADER,
                "attribute vec2 p; attribute vec2 uv; uniform mat4 m; varying vec2 t; void main(){gl_Position=vec4(p,0.,1.); t=(m*vec4(uv,0.,1.)).xy;}");
            fragment = shader(GLES20.GL_FRAGMENT_SHADER,
                "#extension GL_OES_EGL_image_external : require\nprecision mediump float; uniform samplerExternalOES image; varying vec2 t; void main(){gl_FragColor=texture2D(image,t);}");
            program = GLES20.glCreateProgram(); GLES20.glAttachShader(program,vertex); GLES20.glAttachShader(program,fragment);
            GLES20.glLinkProgram(program);
        } finally {
            if (vertex != 0) GLES20.glDeleteShader(vertex);
            if (fragment != 0) GLES20.glDeleteShader(fragment);
        }
        int[] status = new int[1]; GLES20.glGetProgramiv(program,GLES20.GL_LINK_STATUS,status,0);
        if (status[0] == 0) throw new IllegalStateException("Shader link failed");
        if (androidAuto) GLES20.glClearColor(0,0,0,1);
        p=GLES20.glGetAttribLocation(program,"p"); uv=GLES20.glGetAttribLocation(program,"uv");
        matrix=GLES20.glGetUniformLocation(program,"m"); image=GLES20.glGetUniformLocation(program,"image");
    }

    private void releaseGraphics() {
        initialized=false;
        if (display != null && display != EGL14.EGL_NO_DISPLAY) {
            try {
                if (!contextLost && program != 0 && context != null && pbuffer != null
                        && EGL14.eglMakeCurrent(display,pbuffer,pbuffer,context))
                    GLES20.glDeleteProgram(program);
                boolean unbound=EGL14.eglMakeCurrent(display,
                    EGL14.EGL_NO_SURFACE,EGL14.EGL_NO_SURFACE,EGL14.EGL_NO_CONTEXT);
                if (!unbound && window != null) factoryRetirementUnknown=true;
                destroyFactoryWindow();
                if (pbuffer != null && pbuffer != EGL14.EGL_NO_SURFACE) EGL14.eglDestroySurface(display,pbuffer);
                if (context != null && context != EGL14.EGL_NO_CONTEXT) EGL14.eglDestroyContext(display,context);
                EGL14.eglReleaseThread();
            } catch (RuntimeException | LinkageError e) { Bridge.failure("GL release",e); }
        }
        if (window != null && window != EGL14.EGL_NO_SURFACE) factoryRetirementUnknown=true;
        context=null; config=null; pbuffer=null; window=null; program=0;
    }

    private void sessionFailure(long session, Throwable error) {
        failedSession=session;
        finishCapture();
        Bridge.startupFailure(failureStage,error);
        stopDecoder();
        if (contextLost || recoveryPending) {
            recoveryPending=true;
            releaseGraphics();
        }
        renderStatus("failed");
    }

    private void renderStatus(String stage) {
        if (stage.equals(renderStage) && timestampFlags == reportedTimestampFlags) return;
        renderStage=stage; reportedTimestampFlags=timestampFlags;
        String value=stage;
        if (timestampFlags != 0) {
            value+=";ts=";
            if ((timestampFlags & 1) != 0) value+="zero,";
            if ((timestampFlags & 2) != 0) value+="nonzero,";
            if ((timestampFlags & 4) != 0) value+="same,";
            if ((timestampFlags & 8) != 0) value+="changed,";
            value=value.substring(0,value.length()-1);
        }
        Bridge.status("sys.ehr.render",value);
    }

    private void checkGl(String where) {
        int error=GLES20.glGetError();
        if (error != GLES20.GL_NO_ERROR) {
            if (error == 0x0507) contextLost=true; // GL_CONTEXT_LOST_KHR is absent from API19's GLES20 constants.
            failureStage=where+" 0x"+Integer.toHexString(error);
            throw new IllegalStateException(failureStage);
        }
    }

    private IllegalStateException eglFailure(String where) {
        int error=EGL14.eglGetError();
        if (error == EGL14.EGL_CONTEXT_LOST) contextLost=true;
        failureStage=where+" 0x"+Integer.toHexString(error);
        return new IllegalStateException(failureStage);
    }

    private void current(EGLSurface surface) {
        if (!EGL14.eglMakeCurrent(display,surface,surface,context)) throw eglFailure("EGL pbuffer context");
    }

    private void windowFailure(String where) {
        int error=EGL14.eglGetError();
        if (error == EGL14.EGL_CONTEXT_LOST) contextLost=true;
        failureStage=where+" 0x"+Integer.toHexString(error);
        IllegalStateException failure=new IllegalStateException(failureStage);
        retryWindow=window == null && error == EGL14.EGL_BAD_ALLOC;
        if (!retryWindow && error != EGL14.EGL_BAD_SURFACE && error != EGL14.EGL_BAD_NATIVE_WINDOW) throw failure;
        // A vanished Home window must not discard the phone decoder's reference frames.
        Bridge.visible(target,decoderSession,false);
        current(pbuffer);
        destroyFactoryWindow();
        Bridge.startupFailure(failureStage,failure);
        renderStatus("waiting-target");
        if (retryWindow) Bridge.requestReplacement(target);
    }

    void target(final Surface surface, final int w, final int h) {
        target(surface,w,h,null);
    }

    void target(final Surface surface, final int w, final int h, final Runnable retired) {
        gl.post(new Runnable() { public void run() {
            failureStage="Home surface";
            Surface previous=target;
            target=surface; targetWidth=w; targetHeight=h;
            try {
                if (initialized) current(pbuffer);
                destroyFactoryWindow();
                if (!initialized || surface == null) return;
                createWindow();
                if (frameReady) draw();
            } catch (RuntimeException | LinkageError e) {
                recoveryPending=true;
                sessionFailure(Bridge.currentSession(),e);
            } finally {
                if (previous != null && previous != surface) previous.release();
                if (retired != null && factoryWindowRetired()) retired.run();
            }
        }});
    }

    private void destroyFactoryWindow() {
        if (window == null || window == EGL14.EGL_NO_SURFACE) return;
        boolean destroyed=false;
        try {
            destroyed=EGL14.eglDestroySurface(display,window);
        } finally {
            // A failed handle can be stale. Never retry it later against a replacement window.
            if (!destroyed) factoryRetirementUnknown=true;
        }
        window=null;
    }

    private boolean factoryWindowRetired() {
        return window == null && !factoryRetirementUnknown;
    }

    boolean checkRenderer(Runnable callback) { return gl.post(callback); }

    boolean attachLiveTarget(final Surface surface, final int w, final int h, final long session) {
        return gl.post(() -> {
            if (!Bridge.livePresentable(surface,session)) return;
            if (!initialized || !factoryWindowRetired() || liveTarget != null) {
                Bridge.liveTargetFailed(surface,session);
                return;
            }
            liveTarget=surface; liveWidth=w; liveHeight=h;
            try {
                liveWindow=EGL14.eglCreateWindowSurface(display,config,surface,new int[]{EGL14.EGL_NONE},0);
                if (liveWindow == EGL14.EGL_NO_SURFACE) {
                    liveWindow=null;
                    liveWindowFailure("Live window allocation",session);
                } else if (frameReady) {
                    draw();
                }
            } catch (RuntimeException | LinkageError e) {
                Bridge.liveTargetFailed(surface,session);
                if (contextLost) {
                    recoveryPending=true;
                    sessionFailure(session,e);
                } else {
                    Bridge.failure("Live window",e);
                }
            }
        });
    }

    void retireLiveTarget(final Surface surface, final Runnable retired) {
        gl.post(() -> {
            try {
                if (liveTarget == surface && liveWindow != null) {
                    if (!EGL14.eglMakeCurrent(display,EGL14.EGL_NO_SURFACE,EGL14.EGL_NO_SURFACE,EGL14.EGL_NO_CONTEXT))
                        throw eglFailure("Live window unbind");
                    if (!EGL14.eglDestroySurface(display,liveWindow)) throw eglFailure("Live window destruction");
                    liveWindow=null;
                }
                surface.release();
                if (liveTarget == surface) liveTarget=null;
            } catch (RuntimeException | LinkageError e) {
                // Keep the target quarantined and withhold acknowledgement without confirmed cleanup.
                Bridge.failure("Live target retirement",e);
                return;
            }
            retired.run();
        });
    }

    private void liveWindowFailure(String stage, long session) {
        IllegalStateException error=eglFailure(stage);
        Bridge.liveTargetFailed(liveTarget,session);
        if (contextLost) throw error;
        Bridge.startupFailure(failureStage,error);
        renderStatus("waiting-target");
    }

    private void createWindow() {
        retryWindow=false;
        if (target == null || liveTarget != null) return;
        window=EGL14.eglCreateWindowSurface(display,config,target,new int[]{EGL14.EGL_NONE},0);
        if (window == EGL14.EGL_NO_SURFACE) {
            window=null; windowFailure("Home surface");
        }
    }

    synchronized int frame(ByteBuffer h, ByteBuffer p, int n, int w, int he, boolean first, long session) {
        boolean interrupted = false;
        int outcome;
        boolean abandoned;
        synchronized (gate) {
            if (pending) return -1;
            header=h; packet=p; nalBytes=n; packetWidth=w; packetHeight=he;
            reconfigure=first; packetSession=session; pending=true; expired=false;
            if (!gl.post(input)) { pending=false; header=null; packet=null; return -1; }
            long deadline=System.nanoTime()+2_000_000_000L;
            while (pending) {
                long remaining=deadline-System.nanoTime();
                if (remaining <= 0) break;
                try { gate.wait(remaining/1_000_000L,(int)(remaining%1_000_000L)); }
                catch (InterruptedException e) { interrupted=true; break; }
            }
            abandoned=expired=pending;
            header=null; packet=null;
            outcome=abandoned ? -1 : result;
        }
        if (interrupted) Thread.currentThread().interrupt();
        if (abandoned) {
            Bridge.startupFailure("Video frame handoff",new IllegalStateException("Renderer did not finish the frame"));
            Bridge.stopped(session);
        }
        return outcome;
    }

    void aaConfig(ByteBuffer data) {
        if (data == null || !data.hasRemaining() || data.remaining() > AA_MAX_CONFIG) return;
        synchronized (gate) {
            // Config can arrive before MEDIA_START; it outlives the borrowed JNI view.
            configuration.clear();
            configuration.put(data.duplicate());
            configuration.flip();
            aaNeedsIdr=true;
        }
    }

    void clearAaConfig() {
        synchronized (gate) {
            configuration.position(0);
            configuration.limit(0);
            aaNeedsIdr=true;
        }
    }

    void beginAa(long session) {
        aaReceived=aaBusy=aaWaiting=aaAccepted=aaPeak=aaNearFull=aaDecoded=aaSwaps=0;
        aaLastArrival=0;
        aaNeedsIdr=true;
        Log.i("HomeRouteAA","AA media start "+session);
    }

    void aaSnapshot(String event) {
        long age=aaReceived==0 ? -1 : (System.nanoTime()-aaLastArrival)/1_000_000L;
        Log.i("HomeRouteAA",event+" in="+aaReceived+" busy="+aaBusy+" waitIdr="+aaWaiting+
            " queued="+aaAccepted+" decoded="+aaDecoded+" swaps="+aaSwaps+" lastRxMsAgo="+age+
            " peak="+aaPeak+" nearFull="+aaNearFull);
    }

    private void aaPressure() {
        aaPeak=Math.max(aaPeak,aaOccupied);
        if (aaOccupied>=AA_SLOTS-1) ++aaNearFull;
    }

    // Every dependent picture must be kept: phones can send 1800 frames before the next keyframe.
    private final class AaPacket implements Runnable {
        final ByteBuffer bytes=ByteBuffer.allocateDirect(Avc.MAX_FRAME);
        long session;
        int ticket, options;
        boolean reset;

        public void run() {
            packetSession=session;
            packetWidth=(options & 4)!=0 ? 1280 : AA_WIDTH;
            packetHeight=(options & 4)!=0 ? 720 : AA_HEIGHT;
            cropCard=(options & 8)!=0;
            reconfigure=reset;
            annexB=bytes;
            aaLatched=false;
            try {
                input.run();
            } finally {
                int completed=ticket;
                synchronized (gate) { ticket=0; --aaOccupied; }
                // The native callback enters Bridge with its lock held. Never invert that order.
                aaConsumed(completed,aaLatched);
            }
        }
    }

    private final class AaRecovery implements Runnable {
        final int ticket;
        final long session;
        int attempts;

        AaRecovery(int ticket, long session) { this.ticket=ticket; this.session=session; }

        public void run() {
            // Expected STOP/START replaces the Java session. Native still owns the loss ticket.
            if (attempts==0 && !Bridge.active(session)) return;
            long wait=aaNextRecovery-SystemClock.uptimeMillis();
            if (wait>0) {
                gl.postDelayed(this,wait);
                return;
            }
            if (!aaFocus(ticket,false)) {
                if (aaRecovery==this) aaRecovery=null;
                return;
            }
            if (aaRecovery!=null && aaRecovery!=this) gl.removeCallbacks(aaRecovery);
            aaRecovery=this;
            aaNextRecovery=SystemClock.uptimeMillis()+AA_RECOVERY_INTERVAL_MS;
            // STOP normally resumes immediately. A fresh latch cancels retries, never this fallback.
            gl.postDelayed(() -> aaFocus(ticket,true),1000);
            if (++attempts<3) gl.postDelayed(this,AA_RECOVERY_INTERVAL_MS);
            frameReady=false;
            Bridge.livePictureUnavailable(session);
            Bridge.visible(target,session,false);
        }
    }

    boolean aaFrame(ByteBuffer data, long session, int ticket) {
        if (data == null || !data.hasRemaining() || data.remaining() > Avc.MAX_FRAME) return false;
        long now=System.nanoTime();
        ++aaReceived;
        boolean trace=aaReceived<=16 || aaReceived%30==0 || now-aaLastArrival>500_000_000L;
        aaLastArrival=now;
        synchronized (gate) {
            AaPacket slot=null;
            for (AaPacket candidate : aaSlots) if (candidate.ticket==0) { slot=candidate; break; }
            if (slot==null) {
                aaPressure();
                if (!aaNeedsIdr || aaIdr(data)) gl.post(new AaRecovery(ticket,session));
                aaNeedsIdr=true;
                if (++aaBusy==1 || trace) aaSnapshot("overrun");
                return false;
            }
            if (aaNeedsIdr && (!aaIdr(data) || data.remaining() > Avc.MAX_FRAME - configuration.limit())) {
                aaPressure();
                if (++aaWaiting==1 || trace) aaSnapshot("waiting-IDR");
                return false;
            }
            slot.bytes.clear();
            if (aaNeedsIdr) slot.bytes.put(configuration.array(),0,configuration.limit());
            slot.bytes.put(data.duplicate());
            slot.session=session;
            slot.options=aaOptions;
            slot.reset=aaNeedsIdr && configuration.limit()!=0;
            slot.ticket=ticket;
            if (!gl.post(slot)) {
                slot.ticket=0;
                aaNeedsIdr=true;
                aaPressure();
                aaSnapshot("post-failed");
                return false;
            }
            ++aaOccupied;
            aaPressure();
            aaNeedsIdr=false;
            ++aaAccepted;
            if (trace) aaSnapshot("arrival");
            return true;
        }
    }

    private static boolean aaIdr(ByteBuffer packet) {
        int start=packet.position();
        // shortcut: inspect at most 64 KiB of prefix, revisit if the sender emits larger pre-slice metadata.
        int end=start+Math.min(packet.remaining()-1,AA_MAX_CONFIG);
        int zeros=0;
        for (int i=start; i<end; i++) {
            int value=packet.get(i) & 255;
            if (value == 1 && zeros >= 2) {
                int type=packet.get(i+1) & 31;
                if (type == 5) return true;
                if (type == 1) return false;
            }
            zeros=value == 0 ? zeros+1 : 0;
        }
        return false;
    }

    private final Runnable input = new Runnable() { public void run() {
        int outcome=-1;
        failureStage="AVC decoder session";
        try {
            if (!Bridge.active(packetSession) || failedSession == packetSession) return;
            if (!initialized && !recoveryPending) return;
            if (packetWidth < 1 || packetHeight < 1 ||
                    (packetWidth > 832 && !(androidAuto && packetWidth==1280 && packetHeight==720)) || packetHeight > 720
                    || (packetWidth & 1) != 0 || (packetHeight & 1) != 0)
                throw new IllegalStateException("Invalid decoder dimensions");
            boolean configure=decoder == 0 || decoderSession != packetSession || reconfigure
                || width != packetWidth || height != packetHeight;
            if (capture != null && captureSession != packetSession) finishCapture();
            if (!androidAuto && configure && capture == null) {
                capture=Capture.arm(appContext);
                if (capture != null) {
                    captureSession=packetSession;
                    gl.postDelayed(capture,Capture.DURATION_MS);
                }
            }
            // Only bounded CPU work may hold the lease on CarPlay's native buffers.
            if (!androidAuto) synchronized (gate) {
                if (expired) return;
                if (configure) {
                    byte[][] csd=Avc.configuration(header);
                    if (configuration == null) configuration=ByteBuffer.allocateDirect(65536);
                    configuration.clear(); configuration.put(csd[0]); configuration.put(csd[1]);
                }
                if (annexB == null) annexB=ByteBuffer.allocateDirect(Avc.MAX_FRAME).order(ByteOrder.BIG_ENDIAN);
                annexB.clear();
                Avc.annexB(packet,nalBytes,annexB);
                if (capture != null) capture.stage(header,packet,nalBytes,configure);
                header=null; packet=null;
            }
            if (!Bridge.active(packetSession)) return;
            if (capture != null) capture.finishIfBounded();
            if (configure) {
                stopDecoder();
                if (recoveryPending) {
                    failureStage="GL reconstruction";
                    initialize();
                    initialized=true;
                }
                // A replacement can also fail. Try again on a new stream, never per packet.
                if (recoveryPending || (retryWindow && decoderSession != packetSession)) {
                    recoveryPending=true;
                    createWindow();
                    recoveryPending=false;
                    failureStage="AVC decoder session";
                }
                renderStatus("waiting-frame");
                decoderSession=packetSession;
                width=packetWidth; height=packetHeight;
                current(pbuffer);
                int[] textures = new int[1]; GLES20.glGenTextures(1, textures, 0); texture = textures[0];
                GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, texture);
                GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR);
                GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR);
                GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE);
                GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE);
                frames = new SurfaceTexture(texture);
                decoderSurface = new Surface(frames);
                decoder=androidAuto ? decoderCreateAa(decoderSurface,width,height) : decoderCreate(decoderSurface,width,height);
                if (decoder == 0) throw new IllegalStateException("Independent software AVC decoder unavailable");
                if (!androidAuto) decode(configuration);
            }
            if (!Bridge.active(packetSession)) return;
            decode(annexB);
            outcome=Bridge.active(packetSession) ? 0 : -1;
        } catch (RuntimeException | LinkageError e) {
            sessionFailure(packetSession,e);
        } finally {
            if (!androidAuto) synchronized (gate) {
                result=outcome;
                pending=false;
                gate.notifyAll();
            }
        }
    }};

    private final Runnable endCalibration = new Runnable() { public void run() {
        decoderEndCalibration(decoder);
        calibratedFrame=false;
        frameReady=false;
        Bridge.visible(target,decoderSession,false);
        renderStatus("waiting-frame");
    }};

    private void decode(ByteBuffer bytes) {
        int decoded=decoderDecode(decoder,bytes,bytes.position());
        if (decoded < 0) throw new IllegalStateException("Software AVC decode failed");
        if (decoded > 0) {
            if (decoded == 2 && !calibratedFrame) {
                calibratedFrame=true;
                gl.postDelayed(endCalibration,4000);
            } else if (decoded == 1 && calibratedFrame) {
                calibratedFrame=false;
                gl.removeCallbacks(endCalibration);
            }
            if (!frameReady) {
                if (androidAuto && decoded == 1) Log.i("HomeRouteAA","Auxiliary picture decoded");
                renderStatus("frame-posted");
            }
            if (androidAuto) ++aaDecoded;
            presentFrame();
        }
    }

    private void presentFrame() {
        if (!Bridge.active(decoderSession)) return;
        try {
            // Consume each posted buffer before decoding again on this same GL thread.
            failureStage="GL texture latch";
            current(pbuffer); frames.updateTexImage(); frames.getTransformMatrix(transform);
            checkGl("GL texture latch");
            long timestamp=frames.getTimestamp();
            timestampFlags |= timestamp == 0 ? 1 : 2;
            if (frameReady) timestampFlags |= timestamp == lastTimestamp ? 4 : 8;
            lastTimestamp=timestamp;
            if (!frameReady) renderStatus("texture-latched");
            frameReady=true;
            if (androidAuto && !calibratedFrame && Bridge.active(decoderSession)) {
                aaLatched=true;
                if (aaRecovery!=null) {
                    gl.removeCallbacks(aaRecovery);
                    aaRecovery=null;
                }
            }
            if (calibratedFrame) Bridge.livePictureUnavailable(decoderSession);
            else Bridge.livePictureLatched(decoderSession,effectiveWidth(),height);
            draw();
        } catch (RuntimeException | LinkageError e) {
            recoveryPending=true;
            throw e;
        }
    }

    private void draw() {
        if (!frameReady || !Bridge.active(decoderSession)) return;
        boolean live=liveWindow != null;
        EGLSurface output=live ? liveWindow : window;
        if (output == null || (live
                ? calibratedFrame || !Bridge.livePresentable(liveTarget,decoderSession)
                : !Bridge.presentable(target,decoderSession))) {
            renderStatus("waiting-target");
            return;
        }
        if (!EGL14.eglMakeCurrent(display,output,output,context)) {
            if (live) liveWindowFailure("Live context",decoderSession);
            else windowFailure("Home context");
            return;
        }
        int panelWidth=live ? liveWidth : targetWidth, panelHeight=live ? liveHeight : targetHeight;
        int viewportWidth=panelWidth, viewportHeight=panelHeight;
        float left=0f, right=1f;
        if (live) {
            int visible=effectiveWidth();
            float scale=Math.min((float)panelWidth/visible,(float)panelHeight/height);
            viewportWidth=Math.max(1,Math.round(visible*scale));
            viewportHeight=Math.max(1,Math.round(height*scale));
            left=cropCard ? 0f : (width-visible)/2f/width;
            right=left+(float)visible/width;
            if (viewportWidth != panelWidth || viewportHeight != panelHeight) {
                GLES20.glClearColor(0,0,0,1);
                GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT);
            }
        } else if (androidAuto && (width==1280 || cropCard)) {
            // Standard HD: the 832 active columns are centered. Clean: exclude the right card column.
            int visible=effectiveWidth();
            float scale=Math.max((float)targetWidth/visible,(float)targetHeight/height);
            viewportWidth=Math.round(width*scale);
            viewportHeight=Math.round(height*scale);
        } else if (androidAuto) {
            if (targetWidth * height > targetHeight * width)
                viewportWidth=Math.max(1,targetHeight * width / height);
            else
                viewportHeight=Math.max(1,targetWidth * height / width);
            if (viewportWidth != targetWidth || viewportHeight != targetHeight)
                GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT);
        }
        GLES20.glViewport(!live && cropCard ? 0 : (panelWidth-viewportWidth)/2,
            (panelHeight-viewportHeight)/2,viewportWidth,viewportHeight);
        GLES20.glUseProgram(program);
        vertices.put(2,left).put(6,right).put(10,left).put(14,right);
        vertices.position(0); GLES20.glVertexAttribPointer(p,2,GLES20.GL_FLOAT,false,16,vertices); GLES20.glEnableVertexAttribArray(p);
        vertices.position(2); GLES20.glVertexAttribPointer(uv,2,GLES20.GL_FLOAT,false,16,vertices); GLES20.glEnableVertexAttribArray(uv);
        GLES20.glUniformMatrix4fv(matrix,1,false,transform,0);
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0); GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES,texture);
        GLES20.glUniform1i(image,0);
        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP,0,4);
        checkGl("GL draw");
        if (live && !Bridge.livePresentable(liveTarget,decoderSession)) return;
        if (!EGL14.eglSwapBuffers(display,output)) {
            if (live) liveWindowFailure("Live frame swap",decoderSession);
            else windowFailure("Home frame swap");
            return;
        }
        if (androidAuto && (++aaSwaps<=16 || aaSwaps%30==0))
            Log.i("HomeRouteAA","AA Home swap="+aaSwaps+" decoded="+aaDecoded);
        String stage=calibratedFrame ? "calibration" : "swap-ok";
        if (!stage.equals(renderStage)) {
            if (androidAuto && !calibratedFrame) Log.i("HomeRouteAA","Auxiliary picture swapped");
            Bridge.status("sys.ehr.java","");
        }
        renderStatus(stage);
        if (live) Bridge.livePresented(liveTarget,decoderSession);
        else Bridge.visible(target,decoderSession,true);
    }

    private int effectiveWidth() {
        if (androidAuto && width==1280) return 832;
        return androidAuto && cropCard ? 512 : width;
    }

    void stop(final long session) { gl.post(new Runnable() { public void run() {
        if (captureSession == session) finishCapture();
        if (decoderSession == session) { stopDecoder(); renderStatus("waiting-frame"); }
    }}); }

    private void finishCapture() {
        if (capture != null) {
            gl.removeCallbacks(capture);
            capture.run();
            capture=null;
        }
    }

    private void stopDecoder() {
        if (calibratedFrame) gl.removeCallbacks(endCalibration);
        calibratedFrame=false;
        frameReady=false; timestampFlags=0; lastTimestamp=0;
        Bridge.livePictureUnavailable(decoderSession);
        Bridge.visible(target,decoderSession,false);
        if (decoder != 0) {
            try { decoderDestroy(decoder); }
            catch (RuntimeException | LinkageError e) { Bridge.failure("Decoder release",e); }
            finally { decoder=0; }
        }
        if (decoderSurface != null) { decoderSurface.release(); decoderSurface=null; }
        if (frames != null) { frames.release(); frames=null; }
        if (texture != 0) {
            if (!contextLost) {
                if (EGL14.eglMakeCurrent(display,pbuffer,pbuffer,context))
                    GLES20.glDeleteTextures(1,new int[]{texture},0);
                else {
                    Bridge.startupFailure("GL texture release",eglFailure("EGL pbuffer context"));
                    recoveryPending=true;
                    releaseGraphics();
                }
            }
            texture=0;
        }
    }

    private static native boolean aaFocus(int ticket, boolean resume);
    private static native void aaConsumed(int ticket, boolean latched);
    private static native long decoderCreate(Surface surface, int width, int height);
    private static native long decoderCreateAa(Surface surface, int width, int height);
    private static native int decoderDecode(long handle, ByteBuffer data, int size);
    private static native void decoderEndCalibration(long handle);
    private static native void decoderDestroy(long handle);
}
