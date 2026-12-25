package app.frame.media

import android.graphics.Bitmap
import android.opengl.GLES30
import app.frame.Media
import app.frame.ai.Area
import app.frame.ai.Tracker
import app.frame.ai.Walk
import app.frame.color.Recipe
import app.frame.gl.GlContext
import app.frame.gl.Program
import app.frame.gl.Renderer
import app.frame.gl.Shaders
import app.frame.gl.Target
import app.frame.motion.Colors
import app.frame.motion.Grey
import java.io.Closeable
import java.nio.ByteBuffer

/** A clip's frames with their normal look, for the mask model. Stays on the thread that made it. */
class Frames(internal val src: FfmpegSource, private val m: Media, private val gl: Closeable = GlContext(null, false),
    /** How many pixels the longer side has. */ longer: Int = 1280) : Walk {
    private val yuv = if (m.proxy) PROXY_YUV else cameraYuv(src.info)
    private val r = Renderer()
    private val look by lazy { Program(Shaders.CUT) }
    private val small = Target(Tracker.SIZE, Tracker.SIZE, GLES30.GL_RGBA8)
    private val bytes = ByteBuffer.allocateDirect(Tracker.SIZE * Tracker.SIZE * 4)
    private val raw = ByteArray(bytes.capacity())
    private val rgb = FloatArray(Tracker.SIZE * Tracker.SIZE * 3)
    private val size = m.shape.let { (w, h) -> val k = minOf(1f, longer.toFloat() / maxOf(w, h)); (w * k).toInt() to (h * k).toInt() }
    override val aspect = size.first / size.second.toFloat()
    /** The upright frame at hand, and room for others while going backward. */
    private var now = target()
    private val spare = ArrayList<Target>()

    private fun target() = Target(size.first, size.second, GLES30.GL_RGBA8)
    private fun take() { (gl as? GlContext)?.take() }

    fun next(): Boolean { draw(src.next() ?: return false, now); return true }

    private fun draw(f: Planes, t: Target) {
        take()
        r.load(f, yuv)
        t.bind()
        r.grade(Recipe(footage = m.footage), 0f, toSurface = false, rotation = m.info!!.rotation)
    }

    override fun goTo(us: Long): Boolean { src.seek(us); return next() }
    private val half = (500_000 / src.info.fps).toLong()

    override fun cut(a: Area): FloatArray {
        take()
        small.bind()
        GLES30.glUseProgram(look.id)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0); GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, now.texture)
        look.set("uTex", 0); GLES30.glUniform4f(look["uCrop"], a.x, a.y, a.w, a.h); look.set("uSize", Tracker.SIZE.toFloat())
        GLES30.glDrawArrays(GLES30.GL_TRIANGLES, 0, 3)
        GLES30.glPixelStorei(GLES30.GL_PACK_ALIGNMENT, 1)
        bytes.rewind()
        GLES30.glReadPixels(0, 0, small.width, small.height, GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, bytes)
        bytes.rewind(); bytes.get(raw)
        var i = 0; var o = 0
        while (i < raw.size) { rgb[o] = (raw[i].toInt() and 255).toFloat(); rgb[o + 1] = (raw[i + 1].toInt() and 255).toFloat(); rgb[o + 2] = (raw[i + 2].toInt() and 255).toFloat(); i += 4; o += 3 }
        return rgb
    }

    override fun walk(fromUs: Long, toUs: Long, each: (Long) -> Boolean): Boolean {
        if (toUs >= fromUs) {
            src.seek(fromUs)
            while (true) {
                val f = src.next() ?: return true
                if (f.timeUs > toUs + half) return false
                draw(f, now)
                if (!each(f.timeUs)) return false
            }
        }
        // Clips can only be read forward, so a few frames at a time are read and then handed out from the last to the first.
        val step = AHEAD * 2 * half
        var end = fromUs + half; val last = toUs - half
        while (end > last) {
            val begin = maxOf(end - step, last)
            src.seek(begin)
            val got = ArrayList<Pair<Long, Target>>()
            while (true) { val f = src.next() ?: break; if (f.timeUs >= end) break; if (f.timeUs < begin) continue; val t = spare.removeLastOrNull() ?: target(); draw(f, t); got += f.timeUs to t }
            var go = true
            for ((us, t) in got.asReversed()) if (go) { spare += now; now = t; go = each(us) } else spare += t
            if (!go) return false
            end = begin
        }
        return toUs <= half
    }

    private val all by lazy { ByteBuffer.allocateDirect(now.width * now.height * 4) }
    private fun read(): ByteBuffer {
        take()
        now.bind()
        GLES30.glPixelStorei(GLES30.GL_PACK_ALIGNMENT, 1)
        all.rewind()
        GLES30.glReadPixels(0, 0, now.width, now.height, GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, all)
        return all.apply { rewind() }
    }

    /** How bright the frame at hand is, from 0 to 255. */
    fun grey(): Grey {
        // Copied in one go, because reading a buffer byte by byte is slow on Android.
        val n = now.width * now.height; val b = read(); if (copied.size != n * 4) copied = ByteArray(n * 4)
        b.position(0); b.get(copied); b.position(0)
        return Grey(now.width, now.height, FloatArray(n) { .213f * (copied[it * 4].toInt() and 255) + .715f * (copied[it * 4 + 1].toInt() and 255) + .072f * (copied[it * 4 + 2].toInt() and 255) })
    }
    private var copied = ByteArray(0)

    /** The frame at hand, until the next one is asked for. */
    fun colors(): Colors {
        val n = now.width * now.height * 4; val b = read(); if (copied.size != n) copied = ByteArray(n)
        b.position(0); b.get(copied); b.position(0)
        return Colors(now.width, now.height, copied)
    }

    /** The frame at hand to look at. */
    fun picture(): Bitmap {
        val b = read()
        return Bitmap.createBitmap(now.width, now.height, Bitmap.Config.ARGB_8888).apply { copyPixelsFromBuffer(b) }
    }

    override fun close() { src.close(); take(); (spare + now + small).forEach { it.release() }; r.release(); gl.close() }

    private companion object { const val AHEAD = 16 }
}
