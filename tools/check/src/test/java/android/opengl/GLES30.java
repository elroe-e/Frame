package android.opengl;

import java.nio.*;
import org.lwjgl.opengles.*;
import org.lwjgl.system.MemoryUtil;

/** Desktop stand-in for Android's GL bindings, so the app's real Renderer runs on Mesa in tests. */
public class GLES30 {
    public static final int GL_RG = 0x8227, GL_RG32F = 0x8230;
    public static final int GL_MAP_READ_BIT = 1, GL_DYNAMIC_READ = 0x88E9, GL_SYNC_GPU_COMMANDS_COMPLETE = 0x9117, GL_SYNC_FLUSH_COMMANDS_BIT = 1, GL_TIMEOUT_EXPIRED = 0x911B;
    public static void glGenBuffers(int n, int[] v, int o) { org.lwjgl.opengles.GLES30.glGenBuffers(v); }
    public static void glDeleteBuffers(int n, int[] v, int o) { org.lwjgl.opengles.GLES30.glDeleteBuffers(v); }
    public static void glBindBuffer(int t, int b) { org.lwjgl.opengles.GLES30.glBindBuffer(t, b); }
    public static void glBindBufferBase(int t, int i, int b) { org.lwjgl.opengles.GLES30.glBindBufferBase(t, i, b); }
    public static void glBufferData(int t, int n, Buffer b, int use) { org.lwjgl.opengles.GLES30.nglBufferData(t, n, address(b), use); }
    public static Buffer glMapBufferRange(int t, int from, int n, int how) { return org.lwjgl.opengles.GLES30.glMapBufferRange(t, from, n, how); }
    public static boolean glUnmapBuffer(int t) { return org.lwjgl.opengles.GLES30.glUnmapBuffer(t); }
    public static long glFenceSync(int c, int f) { return org.lwjgl.opengles.GLES30.glFenceSync(c, f); }
    public static int glClientWaitSync(long s, int f, long ns) { return org.lwjgl.opengles.GLES30.glClientWaitSync(s, f, ns); }
    public static void glDeleteSync(long s) { org.lwjgl.opengles.GLES30.glDeleteSync(s); }
    public static void glFlush() { org.lwjgl.opengles.GLES30.glFlush(); }
    public static int glCreateProgram() { return org.lwjgl.opengles.GLES30.glCreateProgram(); }
    public static int glCreateShader(int t) { return org.lwjgl.opengles.GLES30.glCreateShader(t); }
    public static void glShaderSource(int s, String src) { org.lwjgl.opengles.GLES30.glShaderSource(s, src); }
    public static void glCompileShader(int s) { org.lwjgl.opengles.GLES30.glCompileShader(s); }
    public static void glGetShaderiv(int s, int p, int[] o, int i) { o[i] = org.lwjgl.opengles.GLES30.glGetShaderi(s, p); }
    public static String glGetShaderInfoLog(int s) { return org.lwjgl.opengles.GLES30.glGetShaderInfoLog(s); }
    public static void glAttachShader(int p, int s) { org.lwjgl.opengles.GLES30.glAttachShader(p, s); }
    public static void glDeleteShader(int s) { org.lwjgl.opengles.GLES30.glDeleteShader(s); }
    public static void glLinkProgram(int p) { org.lwjgl.opengles.GLES30.glLinkProgram(p); }
    public static void glGetProgramiv(int s, int p, int[] o, int i) { o[i] = org.lwjgl.opengles.GLES30.glGetProgrami(s, p); }
    public static String glGetProgramInfoLog(int s) { return org.lwjgl.opengles.GLES30.glGetProgramInfoLog(s); }
    public static int glGetUniformLocation(int p, String n) { return org.lwjgl.opengles.GLES30.glGetUniformLocation(p, n); }
    public static void glUniform1f(int l, float a) { org.lwjgl.opengles.GLES30.glUniform1f(l, a); }
    public static void glUniform2f(int l, float a, float b) { org.lwjgl.opengles.GLES30.glUniform2f(l, a, b); }
    public static void glUniform3f(int l, float a, float b, float c) { org.lwjgl.opengles.GLES30.glUniform3f(l, a, b, c); }
    public static void glUniform1i(int l, int a) { org.lwjgl.opengles.GLES30.glUniform1i(l, a); }
    public static void glUniform2i(int l, int a, int b) { org.lwjgl.opengles.GLES30.glUniform2i(l, a, b); }
    public static void glUniformMatrix3fv(int l, int n, boolean t, float[] v, int o) { org.lwjgl.opengles.GLES30.glUniformMatrix3fv(l, t, v); }
    public static void glUseProgram(int p) { org.lwjgl.opengles.GLES30.glUseProgram(p); }
    public static void glTexStorage2D(int t, int l, int f, int w, int h) { org.lwjgl.opengles.GLES30.glTexStorage2D(t, l, f, w, h); }
    public static void glGenFramebuffers(int n, int[] v, int o) { org.lwjgl.opengles.GLES30.glGenFramebuffers(v); }
    public static void glBindFramebuffer(int t, int f) { org.lwjgl.opengles.GLES30.glBindFramebuffer(t, f); }
    public static void glFramebufferTexture2D(int a, int b, int c, int d, int e) { org.lwjgl.opengles.GLES30.glFramebufferTexture2D(a, b, c, d, e); }
    public static int glCheckFramebufferStatus(int t) { return org.lwjgl.opengles.GLES30.glCheckFramebufferStatus(t); }
    public static void glViewport(int a, int b, int c, int d) { org.lwjgl.opengles.GLES30.glViewport(a, b, c, d); }
    public static void glDeleteFramebuffers(int n, int[] v, int o) { org.lwjgl.opengles.GLES30.glDeleteFramebuffers(v); }
    public static void glDeleteTextures(int n, int[] v, int o) { org.lwjgl.opengles.GLES30.glDeleteTextures(v); }
    public static void glGenTextures(int n, int[] v, int o) { org.lwjgl.opengles.GLES30.glGenTextures(v); }
    public static void glBindTexture(int t, int i) { org.lwjgl.opengles.GLES30.glBindTexture(t, i); }
    public static void glTexParameteri(int t, int p, int v) { org.lwjgl.opengles.GLES30.glTexParameteri(t, p, v); }
    public static String glGetString(int n) { return org.lwjgl.opengles.GLES30.glGetString(n); }
    public static void glGenVertexArrays(int n, int[] v, int o) { org.lwjgl.opengles.GLES30.glGenVertexArrays(v); }
    public static void glBindVertexArray(int v) { org.lwjgl.opengles.GLES30.glBindVertexArray(v); }
    public static void glBlendFunc(int a, int b) { org.lwjgl.opengles.GLES30.glBlendFunc(a, b); }
    public static void glBlendColor(float r, float g, float b, float a) { org.lwjgl.opengles.GLES30.glBlendColor(r, g, b, a); }
    public static final int GL_READ_FRAMEBUFFER = 0x8CA8;
    public static void glBlendFuncSeparate(int a, int b, int c, int d) { org.lwjgl.opengles.GLES30.glBlendFuncSeparate(a, b, c, d); }
    public static void glBlitFramebuffer(int a, int b, int c, int d, int e, int f, int g, int h, int m, int i) { org.lwjgl.opengles.GLES30.glBlitFramebuffer(a, b, c, d, e, f, g, h, m, i); }
    public static void glGenerateMipmap(int t) { org.lwjgl.opengles.GLES30.glGenerateMipmap(t); }
    public static void glEnable(int c) { org.lwjgl.opengles.GLES30.glEnable(c); }
    public static void glScissor(int x, int y, int w, int h) { org.lwjgl.opengles.GLES30.glScissor(x, y, w, h); }
    public static void glClear(int m) { org.lwjgl.opengles.GLES30.glClear(m); }
    public static void glClearColor(float r, float g, float b, float a) { org.lwjgl.opengles.GLES30.glClearColor(r, g, b, a); }
    public static void glDisable(int c) { org.lwjgl.opengles.GLES30.glDisable(c); }
    public static void glDrawArrays(int m, int f, int c) { org.lwjgl.opengles.GLES30.glDrawArrays(m, f, c); }
    public static void glActiveTexture(int t) { org.lwjgl.opengles.GLES30.glActiveTexture(t); }
    public static void glPixelStorei(int p, int v) { org.lwjgl.opengles.GLES30.glPixelStorei(p, v); }
    public static void glReadPixels(int x, int y, int w, int h, int f, int t, Buffer b) { org.lwjgl.opengles.GLES30.glReadPixels(x, y, w, h, f, t, MemoryUtil.memByteBuffer(MemoryUtil.memAddress((ByteBuffer) b), b.remaining())); }
    public static void glTexSubImage2D(int a, int b, int c, int d, int w, int h, int f, int t, Buffer p) {
        org.lwjgl.opengles.GLES30.nglTexSubImage2D(a, b, c, d, w, h, f, t, address(p));
    }
    public static void glTexImage3D(int a, int b, int c, int w, int h, int d, int e, int f, int t, Buffer p) {
        org.lwjgl.opengles.GLES30.nglTexImage3D(a, b, c, w, h, d, e, f, t, address(p));
    }
    public static void glUniform4f(int l, float a, float b, float c, float d) { org.lwjgl.opengles.GLES30.glUniform4f(l, a, b, c, d); }
    public static void glGetIntegerv(int p, int[] v, int o) { org.lwjgl.opengles.GLES30.glGetIntegerv(p, v); }
    public static void glUniform3fv(int l, int n, float[] v, int o) { org.lwjgl.opengles.GLES30.glUniform3fv(l, v); }
    public static void glUniform4i(int l, int a, int b, int c, int d) { org.lwjgl.opengles.GLES30.glUniform4i(l, a, b, c, d); }
    public static void glUniform4fv(int l, int n, float[] v, int o) { org.lwjgl.opengles.GLES30.glUniform4fv(l, v); }
    private static long address(Buffer b) {
        return b instanceof FloatBuffer ? MemoryUtil.memAddress((FloatBuffer) b) : MemoryUtil.memAddress((ByteBuffer) b);
    }
}
