package android.opengl;

/** Desktop stand-in for the part of Android's GLES31 that the app uses. */
public class GLES31 extends GLES30 {
    public static final int GL_COMPUTE_SHADER = 0x91B9, GL_SHADER_STORAGE_BUFFER = 0x90D2, GL_SHADER_STORAGE_BARRIER_BIT = 0x2000, GL_BUFFER_UPDATE_BARRIER_BIT = 0x200;
    public static void glDispatchCompute(int x, int y, int z) { org.lwjgl.opengles.GLES31.glDispatchCompute(x, y, z); }
    public static void glMemoryBarrier(int b) { org.lwjgl.opengles.GLES31.glMemoryBarrier(b); }
}
