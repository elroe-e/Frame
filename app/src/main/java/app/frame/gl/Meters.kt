package app.frame.gl

import android.opengl.GLES30 as GL
import android.opengl.GLES31
import app.frame.color.Master
import java.io.Closeable
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Ways to measure a picture. The order is the shader's. */
enum class Meter(val label: String) { PARADE("Parade"), WAVE("Waveform"), HISTOGRAM("Histogram"), VECTOR("Vectorscope"), CIE("CIE colors");
    /** Shows colors as places on a plane, which must not be stretched. */
    val round get() = this == VECTOR || this == CIE
}

/**
 * Counts the pixels of a finished picture on the graphics chip, so that scopes can look at every one of them while it plays.
 * Each measurement goes to a slot of its own. The result is fetched a moment later, because waiting for it would hold up the picture.
 */
class Meters : Closeable {
    private val count = Program(GLES31.GL_COMPUTE_SHADER to Shaders.COUNT)
    private val develop = Program(GLES31.GL_COMPUTE_SHADER to Shaders.DEVELOP)
    private class Slot(val meter: Meter, val master: Master) { var buffers = IntArray(2) }
    private var slots = emptyList<Slot>()
    private var fence = 0L
    /** A result is on its way. */
    val waiting get() = fence != 0L

    /** Measures a picture of finished codes, top row first. A result that nobody fetched is dropped. */
    fun start(picture: Target, meters: List<Meter>, master: Master) {
        drop()
        if (slots.map { it.meter } != meters || slots.any { it.master != master }) {
            free()
            slots = meters.map { m -> Slot(m, master).also { s ->
                GL.glGenBuffers(2, s.buffers, 0)
                for ((i, n) in listOf(3, 1).withIndex()) { // the counts, and the picture made of them
                    GL.glBindBuffer(GLES31.GL_SHADER_STORAGE_BUFFER, s.buffers[i])
                    GL.glBufferData(GLES31.GL_SHADER_STORAGE_BUFFER, W * H * 4 * n, ByteBuffer.allocateDirect(W * H * 4 * n), GL.GL_DYNAMIC_READ)
                }
            } }
        }
        GL.glActiveTexture(GL.GL_TEXTURE0); GL.glBindTexture(GL.GL_TEXTURE_2D, picture.texture)
        for (s in slots) {
            for (i in 0..1) GL.glBindBufferBase(GLES31.GL_SHADER_STORAGE_BUFFER, i, s.buffers[i])
            GL.glUseProgram(count.id)
            count.set("uTex", 0); count.set("uMeter", s.meter.ordinal); count.set("uMaster", master.ordinal)
            GLES31.glDispatchCompute((picture.width + 7) / 8, (picture.height + 7) / 8, 1)
            GLES31.glMemoryBarrier(GLES31.GL_SHADER_STORAGE_BARRIER_BIT)
            GL.glUseProgram(develop.id)
            develop.set("uMeter", s.meter.ordinal); develop.set("uShare", W * H.toFloat() / (picture.width * picture.height))
            GLES31.glDispatchCompute(W / 8, H / 8, 1)
            GLES31.glMemoryBarrier(GLES31.GL_SHADER_STORAGE_BARRIER_BIT or GLES31.GL_BUFFER_UPDATE_BARRIER_BIT)
        }
        fence = GL.glFenceSync(GL.GL_SYNC_GPU_COMMANDS_COMPLETE, 0)
        GL.glFlush()
    }

    /**
     * Hands over what [start] found, slot by slot: [W] by [H] pixels as RGBA bytes from the top, or for a histogram the number of
     * pixels in each of [W] steps of red, then green, then blue. The memory is only there during the call. False when it is not
     * ready within [waitMs].
     */
    fun fetch(waitMs: Int, use: (Int, Meter, Master, ByteBuffer) -> Unit): Boolean {
        if (fence == 0L) return true
        val s = GL.glClientWaitSync(fence, GL.GL_SYNC_FLUSH_COMMANDS_BIT, waitMs * 1_000_000L)
        if (s == GL.GL_TIMEOUT_EXPIRED) return false
        drop()
        slots.forEachIndexed { i, x ->
            GL.glBindBuffer(GLES31.GL_SHADER_STORAGE_BUFFER, x.buffers[1])
            (GL.glMapBufferRange(GLES31.GL_SHADER_STORAGE_BUFFER, 0, W * H * 4, GL.GL_MAP_READ_BIT) as? ByteBuffer)?.let { b ->
                use(i, x.meter, x.master, b.order(ByteOrder.nativeOrder()))
                GL.glUnmapBuffer(GLES31.GL_SHADER_STORAGE_BUFFER)
            }
        }
        return true
    }

    private fun drop() { if (fence != 0L) GL.glDeleteSync(fence); fence = 0 }
    private fun free() { for (s in slots) GL.glDeleteBuffers(2, s.buffers, 0); slots = emptyList() }
    override fun close() { drop(); free() }

    companion object { const val W = 512; const val H = 256 }
}

/** Colors that stand for a brightness, to judge exposure at a glance. */
object Exposure {
    /** Everything up to [to]: a share of the signal in normal video, nits in HDR. Without a [color] the picture stays grey there. */
    class Band(val to: Float, val color: Int?, val label: String = "")

    private const val DEEP = 0x7A3FC0; private const val DARK = 0x2C62E0; private const val GREY = 0x35B050; private const val SKIN = 0xF08AB0; private const val PAPER = 0x40C8D8; private const val NEAR = 0xF0D030; private const val TOP = 0xE82020

    val NORMAL = listOf(Band(.02f, DEEP, "No detail"), Band(.1f, DARK, "Very dark"), Band(.36f, null), Band(.43f, GREY, "Mid grey"), Band(.52f, null), Band(.62f, SKIN, "Light skin"), Band(.9f, null), Band(.97f, NEAR, "Nearly white"), Band(9f, TOP, "Clipped"))
    fun hdr(peak: Int) = listOf(Band(.01f, DEEP, "No detail"), Band(2f, DARK, "Under 2 nits"), Band(20f, null), Band(33f, GREY, "Mid grey"), Band(45f, null), Band(80f, SKIN, "Light skin"), Band(180f, null), Band(230f, PAPER, "White paper"), Band(peak * .6f, null), Band(peak * .95f, NEAR, "Bright"), Band(1e5f, TOP, "At $peak nits"))
    const val MOST = 12
}
