// Copyright 2026 distantsoil
// SPDX-License-Identifier: AGPL-3.0-only
package android.opengl;
import java.nio.Buffer;
import java.nio.FloatBuffer;
import java.util.HashMap;
import java.util.Map;
import java.util.Iterator;
/** Only call/lifetime behavior is modeled; shaders and pixels are never rendered. */
public final class GLES20 {
    public static final int GL_COMPILE_STATUS=0x8b81, GL_VERTEX_SHADER=0x8b31, GL_FRAGMENT_SHADER=0x8b30,
        GL_LINK_STATUS=0x8b82, GL_TEXTURE_MIN_FILTER=0x2801, GL_TEXTURE_MAG_FILTER=0x2800,
        GL_LINEAR=0x2601, GL_TEXTURE_WRAP_S=0x2802, GL_TEXTURE_WRAP_T=0x2803, GL_CLAMP_TO_EDGE=0x812f,
        GL_FLOAT=0x1406, GL_TEXTURE0=0x84c0, GL_TRIANGLE_STRIP=5;
    public static final int GL_NO_ERROR=0, GL_COLOR_BUFFER_BIT=0x4000;
    public static final int[] viewport=new int[4];
    public static float uvLeft, uvRight;
    public static int colorClears;
    public static int error, latchError, drawError;
    public static int glGetError() {
        int value=error; error=0;
        if (value == 0x0507) EGL14.lost.add(EGL14.currentContext());
        return value;
    }
    public static boolean failFragment, failLink;
    public static int deletedShaders, deletedPrograms, deletedTextures, reclaimedPrograms, reclaimedTextures;
    private static int nextObject;
    public static final Map<Integer,EGLContext> programs=new HashMap<Integer,EGLContext>();
    public static final Map<Integer,EGLContext> textures=new HashMap<Integer,EGLContext>();
    private static int reclaim(Map<Integer,EGLContext> objects, EGLContext context) {
        int count=0;
        Iterator<EGLContext> owners=objects.values().iterator();
        while (owners.hasNext()) if (owners.next() == context) { owners.remove(); count++; }
        return count;
    }
    public static void contextDestroyed(EGLContext context) {
        reclaimedPrograms+=reclaim(programs,context);
        reclaimedTextures+=reclaim(textures,context);
    }
    public static int glCreateShader(int kind) { return kind; }
    public static void glShaderSource(int shader, String text) {}
    public static void glCompileShader(int shader) {}
    public static void glGetShaderiv(int shader, int pname, int[] values, int offset) {
        values[offset]=(failFragment && shader == GL_FRAGMENT_SHADER) ? 0 : 1;
    }
    public static void glDeleteShader(int shader) { deletedShaders++; }
    public static int glCreateProgram() {
        int id=++nextObject; programs.put(id,EGL14.currentContext()); return id;
    }
    public static void glAttachShader(int program, int shader) {}
    public static void glLinkProgram(int program) {}
    public static void glDeleteProgram(int program) {
        if (programs.remove(program) != EGL14.currentContext()) throw new AssertionError("Deleted unrelated GL program");
        deletedPrograms++;
    }
    public static void glGetProgramiv(int program, int pname, int[] values, int offset) { values[offset]=failLink ? 0 : 1; }
    public static int glGetAttribLocation(int program, String name) { return 0; }
    public static int glGetUniformLocation(int program, String name) { return 0; }
    public static void glGenTextures(int count, int[] values, int offset) {
        int id=++nextObject; textures.put(id,EGL14.currentContext()); values[offset]=id;
    }
    public static void glBindTexture(int target, int texture) {}
    public static void glTexParameteri(int target, int name, int value) {}
    public static void glDeleteTextures(int count, int[] values, int offset) {
        for (int i=0;i<count;i++)
            if (textures.remove(values[offset+i]) != EGL14.currentContext())
                throw new AssertionError("Deleted unrelated GL texture");
        deletedTextures+=count;
    }
    public static void glClearColor(float r, float g, float b, float a) {
        if (r != 0 || g != 0 || b != 0 || a != 1) throw new AssertionError("Expected opaque black bars");
    }
    public static void glClear(int mask) {
        if (mask == GL_COLOR_BUFFER_BIT) colorClears++;
    }
    public static void glViewport(int x, int y, int w, int h) {
        viewport[0]=x; viewport[1]=y; viewport[2]=w; viewport[3]=h;
    }
    public static void glUseProgram(int program) {}
    public static void glVertexAttribPointer(int index, int size, int type, boolean normalized, int stride, Buffer data) {
        if (data.position() == 2) {
            FloatBuffer coordinates=(FloatBuffer)data;
            uvLeft=coordinates.get(2); uvRight=coordinates.get(6);
        }
    }
    public static void glEnableVertexAttribArray(int index) {}
    public static void glUniformMatrix4fv(int location, int count, boolean transpose, float[] value, int offset) {}
    public static void glActiveTexture(int texture) {}
    public static void glUniform1i(int location, int value) {}
    public static Runnable duringDraw;
    public static void glDrawArrays(int mode, int first, int count) {
        Runnable action=duringDraw; duringDraw=null;
        if (action != null) action.run();
        error=drawError;
    }
}
