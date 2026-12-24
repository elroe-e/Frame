package app.frame.media

import java.nio.ByteBuffer
import org.json.JSONObject

/** What a video stream contains, as reported by the file itself. */
data class VideoInfo(
    val width: Int, val height: Int, val fps: Double, val durationUs: Long,
    val codec: String, val depth: Int, val chroma: String,
    val fullRange: Boolean, val bt2020: Boolean, val rotation: Int, val hasAudio: Boolean,
) {
    val summary get() = "${width}×$height · ${"%.2f".format(fps).trimEnd('0').trimEnd('.')} fps · ${codec.uppercase()} $chroma $depth-bit"

    fun toJson(): JSONObject = JSONObject().put("w", width).put("h", height).put("fps", fps).put("dur", durationUs)
        .put("codec", codec).put("depth", depth).put("chroma", chroma).put("full", fullRange).put("bt2020", bt2020)
        .put("rot", rotation).put("audio", hasAudio)

    companion object {
        fun fromJson(j: JSONObject) = VideoInfo(j.getInt("w"), j.getInt("h"), j.getDouble("fps"), j.getLong("dur"),
            j.getString("codec"), j.getInt("depth"), j.getString("chroma"), j.getBoolean("full"), j.getBoolean("bt2020"),
            j.getInt("rot"), j.getBoolean("audio"))
    }
}

/** One decoded picture. The buffers belong to the decoder and are only valid until the next frame. */
class Planes(
    val width: Int, val height: Int, val depth: Int, val subX: Int, val subY: Int,
    val data: Array<ByteBuffer>, val strides: IntArray, val timeUs: Long,
)
