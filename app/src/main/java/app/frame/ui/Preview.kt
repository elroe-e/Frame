package app.frame.ui

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.PixelFormat
import android.graphics.SurfaceTexture
import android.opengl.GLES30
import android.opengl.GLSurfaceView
import android.view.Surface
import app.frame.color.Cube
import app.frame.color.Grade
import app.frame.color.YuvToCode
import app.frame.gl.Renderer as Engine
import app.frame.gl.Target
import app.frame.gl.newTexture
import java.nio.ByteBuffer
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.opengles.GL10

/** The live picture. Decoded frames arrive on [Surface]; every grade change redraws the current one. */
@SuppressLint("ViewConstructor")
class Preview(
    c: Context, private val onSurface: (Surface) -> Unit, private val onError: (String) -> Unit,
    private val onScope: (ByteArray, Int, Int) -> Unit,
) : GLSurfaceView(c), GLSurfaceView.Renderer {
    private class Source(val width: Int, val height: Int, val yuv: YuvToCode, val videoRange: Boolean, val rotation: Int)

    private var r: Engine? = null
    private var tex = 0
    private var st: SurfaceTexture? = null
    private var small: Target? = null
    private val matrix = FloatArray(16)
    private val pixels = ByteBuffer.allocateDirect(SW * SH * 4)
    private var viewW = 1
    private var viewH = 1
    private var hasFrame = false
    @Volatile private var newFrame = false
    @Volatile private var source: Source? = null
    @Volatile private var grade = Grade()
    @Volatile private var cube: Cube? = null

    init {
        setEGLContextClientVersion(3)
        setEGLConfigChooser(10, 10, 10, 2, 0, 0)
        holder.setFormat(PixelFormat.RGBA_1010102)
        preserveEGLContextOnPause = true
        setRenderer(this)
        renderMode = RENDERMODE_WHEN_DIRTY
    }

    /** What the next frames contain. Clears the picture until one arrives. */
    fun setSource(width: Int, height: Int, yuv: YuvToCode, videoRange: Boolean, rotation: Int) {
        // Larger previews than 1080p only cost battery on a phone screen.
        val k = minOf(1f, 1080f / height)
        source = Source((width * k).toInt(), (height * k).toInt(), yuv, videoRange, rotation)
        clear()
    }

    fun clear() = queueEvent { hasFrame = false; requestRender() }

    fun setGrade(g: Grade, lut: Cube?) {
        grade = g; cube = lut
        requestRender()
    }

    override fun onSurfaceCreated(gl: GL10?, config: EGLConfig?) {
        try {
            r = Engine()
            small = Target(SW, SH, GLES30.GL_RGBA8)
        } catch (e: IllegalStateException) {
            r = null
            onError("This phone's graphics chip could not start the color engine: ${e.message}")
            return
        }
        hasFrame = false
        tex = newTexture(TEXTURE_EXTERNAL, GLES30.GL_LINEAR)
        st?.release()
        st = SurfaceTexture(tex).also { it.setOnFrameAvailableListener { newFrame = true; requestRender() } }
        onSurface(Surface(st))
    }

    override fun onSurfaceChanged(gl: GL10?, w: Int, h: Int) { viewW = w; viewH = h }

    override fun onDrawFrame(gl: GL10?) {
        val r = r ?: return
        val s = source
        if (newFrame) {
            newFrame = false
            val t = st!!
            GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
            t.updateTexImage()
            t.getTransformMatrix(matrix)
            if (s != null) { r.loadExternal(tex, matrix, s.width, s.height, s.yuv, s.videoRange); hasFrame = true }
        }
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
        GLES30.glViewport(0, 0, viewW, viewH)
        GLES30.glClearColor(0f, 0f, 0f, 1f)
        GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT)
        if (!hasFrame || s == null) return
        val turned = s.rotation % 180 != 0
        val iw = if (turned) s.height else s.width
        val ih = if (turned) s.width else s.height
        val k = minOf(viewW.toFloat() / iw, viewH.toFloat() / ih)
        val w = (iw * k).toInt()
        val h = (ih * k).toInt()
        GLES30.glViewport((viewW - w) / 2, (viewH - h) / 2, w, h)
        r.grade(grade, cube, 1f / 1023, toSurface = true, rotation = s.rotation)
        small!!.bind()
        r.grade(grade, cube, 0f, toSurface = false, rotation = s.rotation)
        pixels.position(0)
        GLES30.glPixelStorei(GLES30.GL_PACK_ALIGNMENT, 1)
        GLES30.glReadPixels(0, 0, SW, SH, GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, pixels)
        onScope(ByteArray(SW * SH * 4).also { pixels.get(it) }, SW, SH)
    }

    private companion object { const val SW = 256; const val SH = 144; const val TEXTURE_EXTERNAL = 0x8D65 }
}
