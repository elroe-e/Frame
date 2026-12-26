package app.frame.media

import java.io.Closeable
import java.io.FileDescriptor
import java.io.FileOutputStream
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Writes sound as a WAV file with 16, 24 or, as floating point numbers, 32 bits. Its header is right after every [close]. */
class Wav(fd: FileDescriptor, private val channels: Int, private val bits: Int, private val rate: Int = FfmpegAudio.RATE) : Closeable {
    private val out = FileOutputStream(fd)
    private var buf = ByteBuffer.allocate(1 shl 16).order(ByteOrder.LITTLE_ENDIAN)
    var frames = 0L
        private set

    init { out.channel.position(0); header() }

    private fun header() {
        val size = frames * channels * bits / 8
        val h = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN)
        h.put("RIFF".toByteArray()).putInt((36 + size).toInt()).put("WAVEfmt ".toByteArray()).putInt(16).putShort(if (bits == 32) 3 else 1).putShort(channels.toShort())
            .putInt(rate).putInt(rate * channels * bits / 8).putShort((channels * bits / 8).toShort()).putShort(bits.toShort()).put("data".toByteArray()).putInt(size.toInt())
        h.flip(); while (h.hasRemaining()) out.channel.write(h)
    }

    /** Adds [n] moments of all channels from [b]. */
    fun write(b: FloatArray, n: Int) {
        val need = n * channels * bits / 8
        if ((frames + n) * channels * bits / 8 > 0xffffff00L) throw IOException("A WAV file cannot get larger than 4 GB.")
        if (buf.capacity() < need) buf = ByteBuffer.allocate(need).order(ByteOrder.LITTLE_ENDIAN)
        buf.clear()
        for (i in 0 until n * channels) when (bits) {
            16 -> buf.putShort(Math.round(b[i] * 32768f).coerceIn(-32768, 32767).toShort())
            24 -> { val v = Math.round(b[i] * 8388608.0).coerceIn(-8388608, 8388607).toInt(); buf.put(v.toByte()).putShort((v shr 8).toShort()) }
            else -> buf.putFloat(b[i])
        }
        buf.flip(); while (buf.hasRemaining()) out.channel.write(buf)
        frames += n
    }

    override fun close() { out.channel.position(0); header(); out.flush() }
}
