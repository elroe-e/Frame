package app.frame.ai

import android.content.Context
import app.frame.Mark
import app.frame.Media
import app.frame.Project
import app.frame.Subject
import app.frame.media.FfmpegSource
import app.frame.media.Frames
import java.io.Closeable
import java.util.concurrent.ExecutionException
import java.util.concurrent.Future
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.ScheduledThreadPoolExecutor
import java.util.concurrent.TimeUnit

/** The mask model at work. Everything about it happens on one thread, and it leaves the phone's memory soon after it was used. */
object Subjects {
    /** A finder and what to let go of after it. */
    class Brain(val find: Finder, private val close: () -> Unit) : Closeable { override fun close() = close.invoke() }

    /** The model for this phone's AI chip, or null if there is none. */
    val model get() = Model.npu
    /** Replaced in tests, which have no AI chip. */
    var known: () -> Boolean = { model != null }
    var ready: (Context) -> Boolean = { c -> model?.ready(c) == true }
    var open: (Context) -> Brain = { c ->
        val m = model ?: throw java.io.IOException("This phone's AI chip has no mask model yet.")
        fun with(share: Boolean): Brain { val l = Lite(c, Chip.NPU); try { l.share = share; return Brain(tracker(c, m, l)) { l.close() } } catch (e: Throwable) { l.close(); throw e } }
        // Some chips cannot read each other's memory directly. That only shows once the model runs.
        val b = with(true)
        try { b.find.step(FloatArray(Tracker.SIZE * Tracker.SIZE * 3), listOf(Tap(.5f, .5f))); b } catch (e: Exception) { b.close(); with(false) }
    }

    var look: (Project, Media) -> Walk = { p, m ->
        val fd = p.picture(m)
        try {
            val s = FfmpegSource("", fd.fd)
            val f = try { Frames(s, m) } catch (e: Throwable) { s.close(); throw e }
            object : Walk by f { override fun close() { f.close(); fd.close() } }
        } catch (e: Throwable) { fd.close(); throw e }
    }

    private val thread = ScheduledThreadPoolExecutor(1) { Thread(it, "subjects") }
    private var brain: Brain? = null
    private var frames: Pair<Any, Walk>? = null
    private var rest: ScheduledFuture<*>? = null

    private fun shut() {
        frames?.let { runCatching { it.second.close() } }; frames = null
        brain?.let { runCatching { it.close() } }; brain = null
    }

    /** Lets the model go, for example before a test of its speed. */
    fun release() { thread.submit(::shut).get() }

    private fun <T> work(c: Context, p: Project, m: Media, f: (Finder, Walk) -> T): Future<T> = thread.submit<T> {
        rest?.cancel(false)
        try {
            val b = brain ?: open(c.applicationContext).also { brain = it }
            val key = listOf(m.uri, m.proxy, m.proxySide, m.log, m.levels)
            if (frames?.first != key) { frames?.second?.close(); frames = null; frames = key to look(p, m) }
            f(b.find, frames!!.second)
        } catch (e: Throwable) {
            // Whatever is in a bad state now is made anew next time.
            if (e !is java.util.concurrent.CancellationException) shut()
            throw e
        } finally { rest = thread.schedule(::shut, 20, TimeUnit.SECONDS) }
    }

    /** Finds the subject in the frame of a mark. [done] gets what went wrong, or null, on some thread. */
    fun mark(c: Context, p: Project, m: Media, s: Subject, x: Mark, done: (Throwable?) -> Unit) {
        val w = work(c, p, m) { find, f -> if (!f.goTo(x.us)) throw java.io.IOException("This frame could not be read."); p.mattes.mark(s, x, find, f) }
        thread.execute { done(try { w.get(); null } catch (e: ExecutionException) { android.util.Log.e("Frame", "mark", e.cause); e.cause }) }
    }

    /** Follows a subject wherever that is still to be done between two times of the file. Waits until it is finished. */
    fun follow(c: Context, p: Project, m: Media, subject: Int, from: Long, to: Long, progress: (Float) -> Unit) {
        val s = m.subjects.firstOrNull { it.id == subject } ?: return
        val todo = p.mattes.missing(s, from, to, m.info!!.fps)
        if (todo.isEmpty()) return
        try { work(c, p, m) { find, f -> p.mattes.follow(s, todo, from, to, find, f, progress) }.get() } catch (e: ExecutionException) { throw e.cause!! }
    }
}
