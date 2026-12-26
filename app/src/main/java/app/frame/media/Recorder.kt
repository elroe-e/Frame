package app.frame.media

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.AudioTimestamp
import android.media.AudioTrack
import android.media.MediaRecorder
import android.os.ParcelFileDescriptor
import java.io.IOException
import kotlin.math.abs

/**
 * Records one microphone into a WAV file until it is told to [stop]. The phone's own clock says when each sample was heard, so
 * that the recording can go exactly where it belongs. With [hear] it also plays what it records, as soon as the phone can.
 */
class Recorder(c: Context, private val fd: ParcelFileDescriptor, device: AudioDeviceInfo?, private val hear: Boolean) {
    private val manager = c.getSystemService(AudioManager::class.java)
    /** The highest peak since it was last asked for. */
    @Volatile private var peak = 0f
    fun level(): Float = peak.also { peak = 0f }
    @Volatile private var over = false
    @Volatile var error: String? = null
        private set
    /** How much later one hears oneself, in milliseconds, or 0 while that is not known. */
    @Volatile var lateMs = 0f
        private set
    private val starts = ArrayList<Long>()
    private var frames = 0L
    val lengthUs get() = frames * 1_000_000 / RATE

    private val source = if (manager.getProperty(AudioManager.PROPERTY_SUPPORT_AUDIO_SOURCE_UNPROCESSED) == "true") MediaRecorder.AudioSource.UNPROCESSED else MediaRecorder.AudioSource.VOICE_RECOGNITION
    // The page asks for the permission before it makes one of these.
    @SuppressLint("MissingPermission")
    private val mic = AudioRecord.Builder().setAudioSource(source)
        .setAudioFormat(AudioFormat.Builder().setSampleRate(RATE).setEncoding(AudioFormat.ENCODING_PCM_FLOAT).setChannelMask(AudioFormat.CHANNEL_IN_MONO).build())
        .setBufferSizeInBytes(RATE * 4 / 5).build().also { if (it.state != AudioRecord.STATE_INITIALIZED) { it.release(); throw IOException("The microphone is not available. Another app may be using it.") }; if (device != null) it.preferredDevice = device }

    private val thread = Thread({
        android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_URGENT_AUDIO)
        val own = if (!hear) null else AudioTrack.Builder().setAudioFormat(AudioFormat.Builder().setSampleRate(RATE).setEncoding(AudioFormat.ENCODING_PCM_FLOAT).setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build())
            .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).build()).setPerformanceMode(AudioTrack.PERFORMANCE_MODE_LOW_LATENCY).setBufferSizeInBytes(RATE / 25 * 4).build()
        val stamp = AudioTimestamp(); val played = AudioTimestamp(); var written = 0L
        try {
            Wav(fd.fileDescriptor, 1, 24).use { w ->
                val b = FloatArray(BLOCK)
                mic.startRecording()
                if (mic.recordingState != AudioRecord.RECORDSTATE_RECORDING) throw IOException("The microphone did not start.")
                own?.play()
                var turn = 0
                while (!over) {
                    val n = mic.read(b, 0, BLOCK, AudioRecord.READ_BLOCKING)
                    if (n < 0) throw IOException("The microphone was taken away.")
                    var p = peak; for (i in 0 until n) p = maxOf(p, abs(b[i])); peak = p
                    // What does not fit is left out, or one would hear oneself later and later.
                    if (own != null) written += maxOf(0, own.write(b, 0, n, AudioTrack.WRITE_NON_BLOCKING))
                    w.write(b, n); frames = w.frames
                    if (turn++ % 25 == 5 && mic.getTimestamp(stamp, AudioTimestamp.TIMEBASE_MONOTONIC) == AudioRecord.SUCCESS) synchronized(starts) {
                        starts += stamp.nanoTime - stamp.framePosition * 1_000_000_000 / RATE
                        if (own != null && own.getTimestamp(played)) lateMs = ((played.nanoTime + (written - played.framePosition) * 1_000_000_000 / RATE - (starts.last() + frames * 1_000_000_000 / RATE)) / 1e6f).coerceAtLeast(0f)
                    }
                }
            }
        } catch (e: Exception) { error = e.message ?: "The recording failed." } finally { own?.release(); runCatching { mic.stop() }; mic.release(); fd.close() }
    }, "voice").also { it.start() }

    /** When the first sample was heard, on the clock of System.nanoTime. Null if the phone never said. */
    val began: Long? get() = synchronized(starts) { if (starts.isEmpty()) null else starts.sorted()[starts.size / 2] }

    fun stop() { over = true; thread.join(3000) }

    companion object {
        private const val RATE = FfmpegAudio.RATE
        private const val BLOCK = 240
        /** Whether what is played stays out of the microphone. */
        fun headphones(c: Context) = c.getSystemService(AudioManager::class.java).getDevices(AudioManager.GET_DEVICES_OUTPUTS).any { it.type in ON_EARS }
        private val ON_EARS = setOf(AudioDeviceInfo.TYPE_WIRED_HEADSET, AudioDeviceInfo.TYPE_WIRED_HEADPHONES, AudioDeviceInfo.TYPE_USB_HEADSET, AudioDeviceInfo.TYPE_BLUETOOTH_A2DP, AudioDeviceInfo.TYPE_BLE_HEADSET, AudioDeviceInfo.TYPE_HEARING_AID)
        fun microphones(c: Context) = c.getSystemService(AudioManager::class.java).getDevices(AudioManager.GET_DEVICES_INPUTS).filter { it.type in MICS }.distinctBy { it.type to it.productName }
        private val MICS = setOf(AudioDeviceInfo.TYPE_BUILTIN_MIC, AudioDeviceInfo.TYPE_WIRED_HEADSET, AudioDeviceInfo.TYPE_USB_DEVICE, AudioDeviceInfo.TYPE_USB_HEADSET, AudioDeviceInfo.TYPE_BLUETOOTH_SCO, AudioDeviceInfo.TYPE_BLE_HEADSET)
        fun name(d: AudioDeviceInfo) = when (d.type) { AudioDeviceInfo.TYPE_BUILTIN_MIC -> "The phone's microphone"; AudioDeviceInfo.TYPE_WIRED_HEADSET -> "Headset with a cable"; else -> "${d.productName}" + if (d.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO) " (Bluetooth, sounds like a phone call)" else "" }
    }
}
