package app.frame.ui

import android.Manifest
import android.app.AlertDialog
import android.content.ContentValues
import android.content.pm.PackageManager
import android.media.AudioDeviceInfo
import android.net.Uri
import android.os.Environment
import android.provider.MediaStore
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import app.frame.Kind
import app.frame.Lane
import app.frame.Media
import app.frame.Segment
import app.frame.Timeline
import app.frame.media.Recorder
import app.frame.media.VideoInfo
import app.frame.newId

/** Speaking over the timeline: a countdown, the recording while the timeline plays, and putting it in its place. */
class Voice(private val a: MainActivity) {
    private var mic: AudioDeviceInfo? = null
    private var playSound: Boolean? = null
    private var hear = false
    private class Take(val name: String, val uri: Uri, val fromUs: Long, val rec: Recorder) {
        /** When speaking began by the phone's clock, and how much further the file was than the timeline, each time that was looked up. */
        var cue = 0L; val ahead = ArrayList<Long>()
    }
    private var take: Take? = null
    val on get() = take != null

    private val count = a.words("", 80f).apply { gravity = Gravity.CENTER; setShadowLayer(12f, 0f, 0f, 0xFF000000.toInt()) }
    private val told = a.words("", 13f).apply { gravity = Gravity.CENTER; setPadding(a.dp(12), 0, a.dp(12), 0) }
    private val bar = object : View(a) {
        var level = 0f
        private val p = android.graphics.Paint()
        override fun onDraw(c: android.graphics.Canvas) { p.color = Ui.BG; c.drawRect(0f, 0f, width.toFloat(), height.toFloat(), p); p.color = if (level > .97f) 0xFFE5534B.toInt() else 0xFF4CAF6A.toInt(); c.drawRect(0f, 0f, width * StripEditor.place(20 * kotlin.math.log10(maxOf(1e-6f, level))).coerceAtMost(1f), height.toFloat(), p) }
    }
    /** Lies over the picture while it records. */
    val cover: View = LinearLayout(a).apply {
        orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER; visibility = View.GONE; setBackgroundColor(0x60000000); isClickable = true
        addView(count); addView(told); addView(bar, LinearLayout.LayoutParams(a.dp(220), a.dp(8)).apply { setMargins(0, a.dp(10), 0, a.dp(12)) })
        addView(a.button("■ Stop", true) { stop() }.apply { contentDescription = "Stop recording" }, LinearLayout.LayoutParams(a.dp(120), a.dp(44)))
    }

    fun start() {
        if (on) return
        if (a.checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) return a.requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), ASK)
        val mics = Recorder.microphones(a); if (mic?.id !in mics.map { it.id }) mic = null
        val ears = Recorder.headphones(a); var sound = playSound ?: ears; if (!ears) hear = false
        val box = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL; setPadding(a.dp(16), a.dp(8), a.dp(16), 0) }
        fun fill() { box.removeAllViews()
            a.options(listOf(Triple("Microphone: ${mic?.let(Recorder::name) ?: "the usual one"}", false) {
                AlertDialog.Builder(a).setTitle("Record with").setItems((listOf("The usual one") + mics.map(Recorder::name)).toTypedArray()) { _, i -> mic = mics.getOrNull(i - 1); fill() }.show()
            }), box, 1)
            a.options(listOf(Triple("Play the timeline's sound", sound) { sound = !sound; playSound = sound; fill() }), box, 1)
            if (ears) a.options(listOf(Triple("Hear myself", hear) { hear = !hear; fill() }), box, 1)
            box.addView(a.words(if (ears) "" else if (sound) "Without headphones the microphone records the timeline's sound too." else "With headphones you can hear the timeline while you speak.", 12f, Ui.DIM).apply { setPadding(a.dp(4), a.dp(6), a.dp(4), 0) }) }
        fill()
        AlertDialog.Builder(a).setTitle("Record a voice-over").setView(box).setPositiveButton("Start in 3 seconds") { _, _ -> begin(sound) }.setNegativeButton("Cancel", null).show()
    }

    /** The answer to the question for the microphone. */
    fun allowed(yes: Boolean) = if (yes) start() else a.say("Without the microphone Frame cannot record. You can allow it in Android's settings, under Apps, Frame, Permissions.")

    private fun begin(sound: Boolean) {
        a.settle()
        val name = "Voice-over " + java.text.SimpleDateFormat("yyyy-MM-dd HH.mm.ss", java.util.Locale.ROOT).format(java.util.Date()) + ".wav"
        val r = a.contentResolver; var uri: Uri? = null
        try {
            uri = r.insert(MediaStore.Audio.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY), ContentValues().apply {
                put(MediaStore.Audio.Media.DISPLAY_NAME, name); put(MediaStore.Audio.Media.MIME_TYPE, "audio/x-wav")
                put(MediaStore.Audio.Media.RELATIVE_PATH, Environment.DIRECTORY_RECORDINGS + "/Frame"); put(MediaStore.Audio.Media.IS_PENDING, 1) }) ?: throw java.io.IOException("Android refused to create the file.")
            take = Take(name, uri, a.line.rate.floor(a.posUs), Recorder(a, r.openFileDescriptor(uri, "rw")!!, mic, hear))
        } catch (e: Exception) { uri?.let { r.delete(it, null, null) }; return a.say("The recording could not start. ${e.message ?: ""}") }
        a.quiet(!sound)
        cover.visibility = View.VISIBLE; told.text = "Get ready"
        var left = 3
        val t = take!!
        fun next() { if (take !== t) return; if (left > 0) { count.text = "${left--}"; cover.postDelayed(::next, 1000) } else { count.text = ""; t.cue = System.nanoTime(); a.roll(); watch(t) } }
        next(); meter(t)
    }

    private fun meter(t: Take) { if (take !== t) return; bar.level = maxOf(t.rec.level(), bar.level * .85f); bar.invalidate(); t.rec.error?.let { stop(); return }; cover.postDelayed({ meter(t) }, 40) }

    private fun watch(t: Take) {
        if (take !== t) return
        val now = System.nanoTime(); val began = t.rec.began; val at = if (a.playing) a.heardAt(now) else null
        if (began != null && at != null) t.ahead += (now - began) / 1000 - at
        told.text = "Recording  %.1f s".format((now - t.cue) / 1e9) + if (t.rec.lateMs > 0) "\nYou hear yourself %.0f ms late".format(t.rec.lateMs) else ""
        cover.postDelayed({ watch(t) }, 200)
    }

    fun stop() {
        val t = take ?: return; take = null
        cover.visibility = View.GONE
        a.settle(); t.rec.stop(); a.quiet(false)
        val r = a.contentResolver
        val began = t.rec.began; val length = t.rec.lengthUs
        // Where the file is when the timeline is at the start of the recording, without the countdown.
        val from = (if (t.ahead.isNotEmpty()) t.ahead.sorted()[t.ahead.size / 2] + t.fromUs else if (began != null) (t.cue - began) / 1000 else 3_000_000L).coerceAtLeast(0)
        if (t.cue == 0L || length - from < 200_000) { r.delete(t.uri, null, null); t.rec.error?.let { a.say(it) }; return }
        r.update(t.uri, ContentValues().apply { put(MediaStore.Audio.Media.IS_PENDING, 0) }, null, null)
        val m = Media(newId(), t.uri.toString(), t.name, info = VideoInfo(0, 0, 25.0, length, "pcm_s24le", 0, "", false, false, 0, true), ready = true, soundOnly = true, notes = emptyMap())
        val s = Segment(newId(), m.id, from, length)
        a.document { d -> d.copy(media = d.media + m).let { it.withTimeline(it.timeline.spoken(s.copy(startUs = t.fromUs))) } }
        a.recorded(s.id)
        t.rec.error?.let { a.say("$it What was recorded until then is on the timeline.") }
    }

    companion object {
        const val ASK = 7
        /** Lays a recording on the lowest audio track that is free there, or on a new one. */
        fun Timeline.spoken(x: Segment): Timeline {
            val s = rate.snap(x.outUs - x.inUs - rate.us(1) / 2).let { x.copy(outUs = x.inUs + maxOf(it, rate.us(1))) }
            val free = audio.lastOrNull()?.takeIf { l -> !l.locked && l.items.none { it.startUs < s.endUs && it.endUs > s.startUs } }
            return if (free != null) copy(lanes = lanes.map { l -> if (l.id == free.id) l.copy(items = (l.items + s).sortedBy { it.startUs }) else l }) else copy(lanes = lanes + Lane(newId(), Kind.AUDIO, listOf(s)))
        }
    }
}
