package app.frame.media

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import java.io.IOException
import java.io.InputStream
import java.security.MessageDigest

/** A file in a folder the person picked. [path] is relative to that folder. */
class Entry(val path: String, val size: Long, val type: String, val uri: String, val open: () -> InputStream) {
    val name get() = path.substringAfterLast('/')
}

/** Where a card is copied to. */
interface Shelf {
    /** Writes a new file and returns only once the storage has it. */
    fun write(path: String, from: InputStream, each: (ByteArray, Int) -> Unit)
    fun read(path: String): InputStream
}

/** Every file under a folder from Android's folder picker. */
fun walk(c: Context, tree: Uri): List<Entry> {
    val out = ArrayList<Entry>()
    fun into(id: String, at: String) {
        val found = ArrayList<List<String>>()
        c.contentResolver.query(DocumentsContract.buildChildDocumentsUriUsingTree(tree, id),
            arrayOf(Document.COLUMN_DOCUMENT_ID, Document.COLUMN_DISPLAY_NAME, Document.COLUMN_MIME_TYPE, Document.COLUMN_SIZE), null, null, null)?.use { q ->
            while (q.moveToNext()) found += listOf(q.getString(0), q.getString(1) ?: "", q.getString(2) ?: "", (if (q.isNull(3)) -1 else q.getLong(3)).toString())
        } ?: throw IOException("The folder could not be read.")
        for ((doc, name, type, size) in found.sortedBy { it[1] }) {
            if (type == Document.MIME_TYPE_DIR) into(doc, "$at$name/") else {
                val uri = DocumentsContract.buildDocumentUriUsingTree(tree, doc)
                out += Entry(at + name, size.toLong(), type, uri.toString()) { c.contentResolver.openInputStream(uri) ?: throw IOException("$at$name could not be opened.") }
            }
        }
    }
    into(DocumentsContract.getTreeDocumentId(tree), "")
    return out
}

private val VIDEO = setOf("mp4", "mov", "mxf", "m4v", "mkv", "mts", "m2ts", "avi")
private val SOUND = setOf("wav", "mp3", "m4a", "aac", "flac", "ogg", "opus")

/** The clips and recordings among a folder's files, without the small copies that Sony cameras keep beside the real ones. */
fun footage(files: List<Entry>): List<Pair<Entry, Boolean>> = files.mapNotNull { f ->
    val kind = f.name.substringAfterLast('.', "").lowercase()
    when {
        f.name.startsWith(".") || f.path.uppercase().let { it.startsWith("SUB/") || "/SUB/" in it } -> null
        kind in VIDEO || f.type.startsWith("video/") -> f to false
        kind in SOUND || f.type.startsWith("audio/") -> f to true
        else -> null
    }
}

class CopyResult(val files: Int, val bytes: Long, val wrong: List<String>) {
    val safe get() = files > 0 && wrong.isEmpty()
}

/**
 * Copies every file, then reads every copy back and compares it with what left the card. Reading back waits until all
 * files are written, so it is more likely to come from the storage itself than from memory.
 */
fun copyCard(files: List<Entry>, to: Shelf, progress: (Float) -> Unit): CopyResult {
    val total = files.sumOf { maxOf(0L, it.size) }.coerceAtLeast(1) * 2
    var done = 0L
    fun step(n: Int) { done += n; progress((done.toFloat() / total).coerceAtMost(1f)) }
    fun hex(d: MessageDigest) = d.digest().joinToString("") { "%02x".format(it) }
    var bytes = 0L
    val sums = LinkedHashMap<String, String>()
    val wrong = ArrayList<String>()
    for (f in files) {
        val d = MessageDigest.getInstance("SHA-256")
        var n = 0L
        f.open().use { s -> to.write(f.path, s) { b, k -> d.update(b, 0, k); n += k; step(k) } }
        if (f.size in 0 until Long.MAX_VALUE && n != f.size) wrong += "${f.path}: the card gave $n of ${f.size} bytes"
        bytes += n
        sums[f.path] = hex(d)
    }
    for ((path, sum) in sums) {
        val d = MessageDigest.getInstance("SHA-256")
        try {
            to.read(path).use { s -> val b = ByteArray(1 shl 20); while (true) { val k = s.read(b); if (k < 0) break; d.update(b, 0, k); step(k) } }
            if (hex(d) != sum) wrong += "$path: the copy differs"
        } catch (e: IOException) { wrong += "$path: the copy could not be read" }
    }
    val list = sums.entries.joinToString("") { "${it.value}  ${it.key}\n" }
    to.write("frame-checksums.sha256", list.byteInputStream()) { _, _ -> }
    return CopyResult(files.size, bytes, wrong)
}

/** A new folder called [name] inside a folder from Android's picker. */
class TreeShelf(private val c: Context, private val tree: Uri, name: String) : Shelf {
    private val folders = HashMap<String, Uri>()
    private val files = HashMap<String, Uri>()

    init { folders[""] = make(DocumentsContract.buildDocumentUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree)), Document.MIME_TYPE_DIR, name) }

    private fun make(at: Uri, type: String, name: String) = DocumentsContract.createDocument(c.contentResolver, at, type, name) ?: throw IOException("$name could not be created. The storage may be full or read-only.")
    private fun folder(path: String): Uri = folders.getOrPut(path) { make(folder(path.substringBeforeLast('/', "")), Document.MIME_TYPE_DIR, path.substringAfterLast('/')) }

    override fun write(path: String, from: InputStream, each: (ByteArray, Int) -> Unit) {
        val uri = make(folder(path.substringBeforeLast('/', "")), "application/octet-stream", path.substringAfterLast('/')).also { files[path] = it }
        c.contentResolver.openFileDescriptor(uri, "w")?.use { fd ->
            val out = java.io.FileOutputStream(fd.fileDescriptor)
            val b = ByteArray(1 shl 20)
            while (true) { val k = from.read(b); if (k < 0) break; out.write(b, 0, k); each(b, k) }
            runCatching { fd.fileDescriptor.sync() } // not every kind of storage has this
        } ?: throw IOException("$path could not be written.")
    }
    override fun read(path: String) = c.contentResolver.openInputStream(files.getValue(path)) ?: throw IOException("$path could not be opened.")
}
