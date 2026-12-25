package app.frame.ai

import android.content.Context
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

/** A model that Frame downloads when it is first needed. MODELS.md says where each one comes from. */
class Model(val name: String, val bytes: Long, val sha256: String, val url: String) {
    fun dir(c: Context) = File(c.filesDir, "models/$name")
    fun ready(c: Context) = File(dir(c), DONE).exists()

    companion object {
        private const val DONE = "done"
        // A fixed revision, so that the files can never change behind the checksums.
        private const val FROM = "https://huggingface.co/litert-community/MediaPipe-MaskTracker-EdgeTAM/resolve/c9daf43c6af40a0670c414c0173218f5c67d0ab5/"

        /** EdgeTAM for the graphics chip and the processor of any phone. */
        val ANY = Model("edgetam-512", 36_718_439, "7db57811cc546e85f6437bf84f99b32ed9d01da563e202fd9148124246aa8c5e", FROM + "edgetam_S512_m2_fp16.task")
        /** EdgeTAM made for one phone chip's AI part. Frame carries Qualcomm's library for these chips only. */
        private val NPU = mapOf("SM8650" to Model("edgetam-512-sm8650", 40_164_391, "18f2618f8c6a5db412adb079b339f13160c771506503c59e427f16e3f72a9e7e", FROM + "edgetam_S512_m2_npu_sm8650.task"))
        val npu get() = NPU[soc]
        /** Every model on this phone, whatever it is for. */
        fun delete(c: Context) { File(c.filesDir, "models").deleteRecursively() }
        fun size(c: Context) = File(c.filesDir, "models").walk().filter { it.isFile }.sumOf { it.length() }
    }

    /** Downloads, checks and unpacks the model. [progress] gets the bytes so far and returns false to stop. */
    fun fetch(c: Context, progress: (Long) -> Boolean) {
        if (ready(c)) return
        val dir = dir(c)
        dir.deleteRecursively()
        dir.mkdirs()
        val part = File(dir, "part")
        try {
            val h = URL(url).openConnection() as HttpURLConnection
            try {
                h.connectTimeout = 20_000; h.readTimeout = 20_000
                h.setRequestProperty("User-Agent", "Mozilla/5.0")
                if (h.responseCode != 200) throw IOException("The model could not be downloaded (${h.responseCode}).")
                val sum = MessageDigest.getInstance("SHA-256")
                var n = 0L
                part.outputStream().use { o -> h.inputStream.use { i ->
                    val b = ByteArray(1 shl 16)
                    while (true) { val k = i.read(b); if (k < 0) break; o.write(b, 0, k); sum.update(b, 0, k); n += k; if (n > bytes) break; if (!progress(n)) throw InterruptedException() }
                } }
                if (sum.digest().joinToString("") { "%02x".format(it) } != sha256) throw IOException("The downloaded model is damaged. Please try again.")
            } finally { h.disconnect() }
            unpack(part, dir)
            part.delete()
            File(dir, DONE).writeText(sha256)
        } catch (e: Throwable) {
            dir.deleteRecursively()
            throw e
        }
    }
}

/** The tracker with a model's networks on one chip. */
fun tracker(c: Context, m: Model, l: Lite, nets: MutableList<LiteNet> = ArrayList()): Tracker {
    fun net(name: String, on: Chip? = null) = File(m.dir(c), "$name.tflite").let { if (on == null) l.load(it) else l.load(it, on) }.also { nets += it }
    return Tracker(net("image_encoder"), net("mask_decoder"), net("memory_encoder"), net("prompt_encoder_sparse", Chip.CPU), net("prompt_encoder_dense", Chip.CPU), Constants(m.dir(c)))
}
