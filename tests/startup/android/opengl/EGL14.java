// Copyright 2026 distantsoil
// SPDX-License-Identifier: AGPL-3.0-only
package android.opengl;
import java.util.HashSet;
import java.util.Set;
/** Persistent lost-context and shared-display double. No real graphics calls. */
public final class EGL14 {
    public static final EGLDisplay EGL_NO_DISPLAY = null;
    public static final EGLContext EGL_NO_CONTEXT = null;
    public static final EGLSurface EGL_NO_SURFACE = null;
    public static final int EGL_DEFAULT_DISPLAY=0, EGL_RENDERABLE_TYPE=0x3040, EGL_OPENGL_ES2_BIT=4,
        EGL_SURFACE_TYPE=0x3033, EGL_WINDOW_BIT=4, EGL_PBUFFER_BIT=1, EGL_RED_SIZE=0x3024,
        EGL_GREEN_SIZE=0x3023, EGL_BLUE_SIZE=0x3022, EGL_ALPHA_SIZE=0x3021, EGL_NONE=0x3038,
        EGL_CONTEXT_CLIENT_VERSION=0x3098, EGL_WIDTH=0x3057, EGL_HEIGHT=0x3056,
        EGL_SUCCESS=0x3000, EGL_BAD_ALLOC=0x3003, EGL_BAD_NATIVE_WINDOW=0x300b, EGL_BAD_SURFACE=0x300d,
        EGL_CONTEXT_LOST=0x300e;
    public static int initializations, destroyedSurfaces, destroyedContexts, terminations, swaps;
    // API19 AOSP EGL display references include an existing primary renderer.
    public static int displayReferences=1;
    public static int createError, bindError, swapError, pbufferError, contextError, pbufferCreateError;
    public static int destroyError;
    public static boolean rejectInitialize;
    public static Runnable duringSwap, duringUnbind;
    public static final Set<EGLContext> contexts=new HashSet<EGLContext>();
    public static final Set<EGLContext> lost=new HashSet<EGLContext>();
    public static final Set<EGLSurface> surfaces=new HashSet<EGLSurface>();
    public static final EGLContext primaryContext=new EGLContext();
    public static boolean primaryAlive=true;
    private static final EGLDisplay sharedDisplay=new EGLDisplay();
    private static int error=EGL_SUCCESS;
    private static EGLSurface pbuffer;
    private static EGLContext current, latest;
    public static EGLContext currentContext() {
        if (current == null || lost.contains(current) || !contexts.contains(current))
            throw new AssertionError("GL call without a live private current context");
        return current;
    }
    private static boolean fail(int value, EGLContext context) {
        error=value;
        if (value == EGL_CONTEXT_LOST && context != null) lost.add(context);
        return false;
    }
    public static int eglGetError() { int value=error; error=EGL_SUCCESS; return value; }
    public static EGLDisplay eglGetDisplay(int id) { return sharedDisplay; }
    public static boolean eglInitialize(EGLDisplay d, int[] major, int mo, int[] minor, int no) {
        initializations++;
        if (rejectInitialize) return false;
        displayReferences++; return true;
    }
    public static boolean eglChooseConfig(EGLDisplay d, int[] attrs, int a, EGLConfig[] choices,
            int c, int size, int[] count, int n) {
        choices[c]=new EGLConfig(); count[n]=1; return true;
    }
    public static EGLContext eglCreateContext(EGLDisplay d, EGLConfig c, EGLContext share, int[] attrs, int a) {
        if (share != EGL_NO_CONTEXT) throw new AssertionError("Private decoder shared another context");
        if (contextError != 0) { error=contextError; contextError=0; return EGL_NO_CONTEXT; }
        latest=new EGLContext(); contexts.add(latest); return latest;
    }
    public static EGLSurface eglCreatePbufferSurface(EGLDisplay d, EGLConfig c, int[] attrs, int a) {
        if (pbufferCreateError != 0) { error=pbufferCreateError; pbufferCreateError=0; return EGL_NO_SURFACE; }
        pbuffer=new EGLSurface(); surfaces.add(pbuffer); return pbuffer;
    }
    public static EGLSurface eglCreateWindowSurface(EGLDisplay d, EGLConfig c, Object window, int[] attrs, int a) {
        if (createError != 0) { int value=createError; createError=0; fail(value,latest); return EGL_NO_SURFACE; }
        if (lost.contains(latest)) { error=EGL_CONTEXT_LOST; return EGL_NO_SURFACE; }
        EGLSurface surface=new EGLSurface(); surfaces.add(surface); return surface;
    }
    public static boolean eglMakeCurrent(EGLDisplay d, EGLSurface draw, EGLSurface read, EGLContext c) {
        if (c == EGL_NO_CONTEXT) {
            Runnable action=duringUnbind; duringUnbind=null;
            if (action != null) action.run();
            current=null;
            return true;
        }
        if (!contexts.contains(c)) throw new AssertionError("Bound unknown or destroyed context");
        if (lost.contains(c)) return fail(EGL_CONTEXT_LOST,c);
        if (draw == pbuffer && pbufferError != 0) {
            int value=pbufferError; pbufferError=0; return fail(value,c);
        }
        if (draw != null && draw != pbuffer && bindError != 0) {
            int value=bindError; bindError=0; return fail(value,c);
        }
        if (!surfaces.contains(draw) || read != draw) throw new AssertionError("Bound invalid private surface");
        current=c; return true;
    }
    public static boolean eglDestroySurface(EGLDisplay d, EGLSurface s) {
        if (destroyError != 0) { int value=destroyError; destroyError=0; return fail(value,current); }
        if (!surfaces.remove(s)) throw new AssertionError("Destroyed unknown surface");
        destroyedSurfaces++; return true;
    }
    public static boolean eglDestroyContext(EGLDisplay d, EGLContext c) {
        if (!contexts.remove(c)) throw new AssertionError("Destroyed non-private or already destroyed context");
        GLES20.contextDestroyed(c); destroyedContexts++; return true;
    }
    public static boolean eglTerminate(EGLDisplay d) {
        if (--displayReferences == 0) primaryAlive=false;
        terminations++; return true;
    }
    public static boolean eglReleaseThread() { current=null; return true; }
    public static boolean eglSwapBuffers(EGLDisplay d, EGLSurface s) {
        if (lost.contains(current)) return fail(EGL_CONTEXT_LOST,current);
        Runnable action=duringSwap; duringSwap=null;
        if (action != null) action.run();
        if (swapError != 0) { int value=swapError; swapError=0; return fail(value,current); }
        if (!surfaces.contains(s)) throw new AssertionError("Swapped destroyed surface");
        swaps++; return true;
    }
}
