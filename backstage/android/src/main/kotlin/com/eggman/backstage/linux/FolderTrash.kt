package com.eggman.backstage.linux

import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.security.MessageDigest

/**
 * The Trash for the folders picked for Linux: complete copies in the app's private storage, one folder per entry with the
 * content and its description. An entry appears only when both are safely on the disk. Nothing is dropped to make room:
 * when the Trash is full, storing fails and the caller keeps the original. Entries leave after [KEEP_MS].
 */
class FolderTrash(
    private val root: File,
    private val maxBytes: Long = MAX_BYTES,
    private val free: () -> Long = { generateSequence(root) { it.parentFile }.firstOrNull { it.exists() }?.usableSpace ?: 0L },
    private val now: () -> Long = System::currentTimeMillis,
) {
    /** [path] is where Linux saw the file, [origin] what the app needs to put it back. [overwritten]: an earlier content of a file that still exists. */
    data class Entry(val id: String, val path: String, val origin: String, val size: Long, val timeMs: Long, val overwritten: Boolean)

    /** A file to copy. [size] is its size at the moment of asking. */
    interface Content : AutoCloseable {
        val size: Long
        fun stream(): InputStream
        override fun close() = Unit
    }

    class Full : IOException("The Trash is full")

    private val lock = Any()
    private var incoming = 0L

    /** Copies [content] and returns when the copy is complete, checked and on the disk. Throws [Full] or another IOException. */
    fun store(path: String, origin: String, overwritten: Boolean, content: Content): Entry {
        val size = content.size
        if (size < 0) throw IOException("The size of $path is unknown")
        synchronized(lock) {
            expire()
            if (!root.isDirectory && !root.mkdirs()) throw IOException("The Trash cannot be created")
            val used = list().sumOf { it.size }
            val limit = minOf(maxBytes, (free() + used) / 10)
            if (used + incoming + size > limit) throw Full()
            incoming += size
        }
        val id = LinuxShell.newId()
        val part = File(root, id + PART)
        try {
            if (!part.mkdir()) throw IOException("The Trash cannot be written")
            val digest = MessageDigest.getInstance("SHA-256")
            var copied = 0L
            FileOutputStream(File(part, CONTENT)).use { out ->
                content.stream().use { input ->
                    val buffer = ByteArray(128 * 1024)
                    while (true) {
                        val n = input.read(buffer)
                        if (n < 0) break
                        copied += n
                        if (copied > size) throw IOException("$path changed while it was copied")
                        digest.update(buffer, 0, n)
                        out.write(buffer, 0, n)
                    }
                }
                out.fd.sync()
            }
            if (copied != size || content.size != size || File(part, CONTENT).length() != size) throw IOException("$path changed while it was copied")
            val hash = digest.digest().joinToString("") { "%02x".format(it) }
            synchronized(lock) {
                if (overwritten) sameCopy(path, origin, hash)?.let { return renew(it, hash) }
                val entry = Entry(id, path, origin, size, now(), overwritten)
                FileOutputStream(File(part, INFO)).use { it.write(json(entry, hash).toString().toByteArray()); it.fd.sync() }
                if (!part.renameTo(File(root, id))) throw IOException("The Trash cannot be written")
                if (overwritten) list().filter { it.overwritten && it.path == path && it.origin == origin }.drop(MAX_VERSIONS).forEach { delete(it.id) }
                return entry
            }
        } finally {
            part.deleteRecursively()
            synchronized(lock) { incoming -= size }
        }
    }

    /** Newest first. */
    fun list(): List<Entry> = root.listFiles().orEmpty().filter { valid(it.name) }.mapNotNull(::read).sortedByDescending { it.timeMs }

    fun content(id: String): File? = File(root, id).takeIf { valid(id) }?.let { File(it, CONTENT) }?.takeIf { it.isFile }

    fun delete(id: String): Boolean {
        if (!valid(id)) return false
        val folder = File(root, id)
        // Without its description an entry no longer counts, even when removing the content is interrupted.
        File(folder, INFO).delete()
        return folder.exists() && folder.deleteRecursively()
    }

    fun empty() = list().forEach { delete(it.id) }

    /** Removes old entries, and what interrupted copies and removals left behind. */
    fun expire() = synchronized(lock) {
        val before = now() - KEEP_MS
        list().filter { it.timeMs < before }.forEach { delete(it.id) }
        if (incoming == 0L) root.listFiles().orEmpty()
            .filter { it.name.endsWith(PART) && it.lastModified() < now() - STALE_MS || valid(it.name) && !File(it, INFO).exists() }
            .forEach { it.deleteRecursively() }
    }

    /** The latest entry of this very document, when it holds the same content. */
    private fun sameCopy(path: String, origin: String, hash: String): Entry? = list().firstOrNull { it.path == path && it.origin == origin }
        ?.takeIf { entry -> runCatching { JSONObject(File(File(root, entry.id), INFO).readText()).getString("sha256") }.getOrNull() == hash }

    /** [entry] counts from now, as a second copy of the same content would. */
    private fun renew(entry: Entry, hash: String): Entry {
        val folder = File(root, entry.id)
        val next = File(folder, "$INFO.new")
        val renewed = entry.copy(timeMs = now())
        FileOutputStream(next).use { it.write(json(renewed, hash).toString().toByteArray()); it.fd.sync() }
        if (!next.renameTo(File(folder, INFO))) throw IOException("The Trash cannot be written")
        return renewed
    }

    private fun json(e: Entry, hash: String) = JSONObject().put("path", e.path).put("origin", e.origin).put("size", e.size)
        .put("time", e.timeMs).put("overwritten", e.overwritten).put("sha256", hash)

    private fun read(folder: File): Entry? = runCatching {
        val o = JSONObject(File(folder, INFO).readText())
        Entry(folder.name, o.getString("path"), o.getString("origin"), o.getLong("size"), o.getLong("time"), o.optBoolean("overwritten"))
    }.getOrNull()

    private fun valid(id: String) = id.length == 20 && id.all { it in '0'..'9' || it in 'a'..'f' }

    companion object {
        /** The Trash holds at most this, and never more than a tenth of the space it could use. */
        const val MAX_BYTES = 2L * 1024 * 1_048_576
        const val KEEP_MS = 30L * 24 * 60 * 60 * 1000
        /** A program that saves the same file over and over keeps this many of its earlier contents. Deleted files all stay. */
        const val MAX_VERSIONS = 10
        private const val STALE_MS = 24L * 60 * 60 * 1000
        private const val PART = ".part"
        private const val CONTENT = "content"
        private const val INFO = "info.json"

        @Volatile private var shared: FolderTrash? = null

        /** The app's one Trash. Kept out of backups: it can be large and its folders exist only on this phone. */
        fun of(context: android.content.Context): FolderTrash = shared ?: synchronized(this) {
            shared ?: FolderTrash(File(context.applicationContext.noBackupFilesDir, "folder-trash")).also { shared = it }
        }

        /** "name (2).txt" for "name.txt" and 2. */
        fun numbered(name: String, number: Int): String {
            if (number == 1) return name
            val dot = name.lastIndexOf('.').takeIf { it > 0 } ?: name.length
            return name.substring(0, dot) + " ($number)" + name.substring(dot)
        }
    }
}
