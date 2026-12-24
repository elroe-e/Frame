package app.frame.gl

import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.EGLExt
import android.opengl.EGLSurface
import android.opengl.GLES30
import android.view.Surface
import java.io.Closeable

/** An OpenGL context on the calling thread that draws to an encoder's [surface], or off-screen when it is null. */
class GlContext(surface: Surface?, tenBit: Boolean) : Closeable {
    private val display = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
    private val context: android.opengl.EGLContext
    private val target: EGLSurface

    init {
        val v = IntArray(2)
        check(EGL14.eglInitialize(display, v, 0, v, 1)) { "Could not start the graphics chip." }
        val c = if (tenBit) 10 else 8
        val attrs = intArrayOf(
            EGL14.EGL_RED_SIZE, c, EGL14.EGL_GREEN_SIZE, c, EGL14.EGL_BLUE_SIZE, c, EGL14.EGL_ALPHA_SIZE, if (tenBit) 2 else 8,
            EGL14.EGL_RENDERABLE_TYPE, EGLExt.EGL_OPENGL_ES3_BIT_KHR,
            EGL14.EGL_SURFACE_TYPE, if (surface != null) EGL14.EGL_WINDOW_BIT else EGL14.EGL_PBUFFER_BIT,
            if (surface != null) EGL_RECORDABLE_ANDROID else EGL14.EGL_NONE, 1, EGL14.EGL_NONE,
        )
        val configs = arrayOfNulls<EGLConfig>(1)
        check(EGL14.eglChooseConfig(display, attrs, 0, configs, 0, 1, v, 0) && v[0] > 0) { "The graphics chip has no ${c}-bit mode for video." }
        context = EGL14.eglCreateContext(display, configs[0], EGL14.EGL_NO_CONTEXT, intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 3, EGL14.EGL_NONE), 0)
        target = if (surface != null) EGL14.eglCreateWindowSurface(display, configs[0], surface, intArrayOf(EGL14.EGL_NONE), 0)
        else EGL14.eglCreatePbufferSurface(display, configs[0], intArrayOf(EGL14.EGL_WIDTH, 1, EGL14.EGL_HEIGHT, 1, EGL14.EGL_NONE), 0)
        check(EGL14.eglMakeCurrent(display, target, target, context)) { "Could not use the graphics chip." }
    }

    /** Takes the thread back after other code, such as the mask model's, may have used OpenGL on it. */
    fun take() { if (EGL14.eglGetCurrentContext() != context) check(EGL14.eglMakeCurrent(display, target, target, context)) { "Could not use the graphics chip." } }

    /** Aim drawing at the surface itself. */
    fun bind(w: Int, h: Int) {
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
        GLES30.glViewport(0, 0, w, h)
    }

    fun present(timeUs: Long) {
        EGLExt.eglPresentationTimeANDROID(display, target, timeUs * 1000)
        check(EGL14.eglSwapBuffers(display, target)) { "The video encoder stopped." }
    }

    override fun close() {
        EGL14.eglMakeCurrent(display, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)
        EGL14.eglDestroySurface(display, target)
        EGL14.eglDestroyContext(display, context)
        EGL14.eglReleaseThread()
    }

    private companion object { const val EGL_RECORDABLE_ANDROID = 0x3142 }
}
