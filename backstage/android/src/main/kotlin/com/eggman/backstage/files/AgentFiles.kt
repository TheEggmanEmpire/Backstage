package com.eggman.backstage.files

import com.eggman.backstage.agent.AgentControllerImpl
import com.eggman.backstage.agent.api.TaskRequest
import java.io.File
import java.io.IOException
import java.io.InputStream

/** A copy that would have more than [limit] bytes. */
class FileTooLarge(val limit: Long) : IOException("The file is larger than ${limit / 1_048_576} MB")

/**
 * The files of one chat in the app's private storage: what the user shared with it, what its browser downloaded and what
 * its tools exported. Tools name them by plain file name, so nothing outside this folder can be reached.
 */
class AgentFiles private constructor(val folder: File) {
    constructor(root: File, thread: String?) : this(File(root, "agent-files/" +
        (thread?.filter { it.isLetterOrDigit() || it == '-' || it == '_' }?.take(80)?.ifEmpty { null } ?: "default")))

    fun list(): List<File> = folder.listFiles()?.filter { it.isFile && !it.name.startsWith(PART) }?.sortedBy { it.name.lowercase() }.orEmpty()

    /** The existing file called [name]; throws with a readable message. */
    fun get(name: String): File = path(name).takeIf { it.isFile } ?: throw IOException("No file called “$name” in this chat. files_list shows them.")

    /**
     * Stores [input] under [name] or, when that is taken, under a numbered variant of it. A partial copy is removed.
     * [check] runs before each part and before the file gets its name; what it throws ends the copy.
     */
    fun save(name: String, input: InputStream, maxBytes: Long = MAX_BYTES, check: () -> Unit = {}): File {
        if (!folder.isDirectory && !folder.mkdirs()) throw IOException("Cannot create the chat's file folder")
        val part = File.createTempFile(PART, null, folder)
        try {
            part.outputStream().use { out ->
                val buffer = ByteArray(64 * 1024)
                var total = 0L
                while (true) {
                    check()
                    val n = input.read(buffer)
                    if (n < 0) break
                    total += n
                    if (total > maxBytes) throw FileTooLarge(maxBytes)
                    out.write(buffer, 0, n)
                }
            }
            check()
            synchronized(lock) {
                val target = free(clean(name))
                if (!part.renameTo(target)) throw IOException("Cannot store $name")
                return target
            }
        } finally {
            part.delete()
        }
    }

    fun delete(name: String): Boolean = path(name).delete()

    /** Moves the file [name] to [other] chat's files; returns its name there, or null when it is gone. */
    fun move(name: String, other: AgentFiles): String? {
        val file = runCatching { get(name) }.getOrNull() ?: return null
        if (other.folder == folder) return name
        if (!other.folder.isDirectory && !other.folder.mkdirs()) return null
        synchronized(lock) {
            val target = other.free(clean(name))
            return if (file.renameTo(target)) target.name else null
        }
    }

    /** Removes all files, when the chat is deleted. */
    fun clear() { folder.deleteRecursively() }

    private fun path(name: String): File {
        if (name != clean(name)) throw IOException("“$name” is not a file name of this chat. Use a name from files_list, without folders.")
        return File(folder, name)
    }

    private fun free(name: String): File =
        generateSequence(1) { it + 1 }.map { File(folder, if (it == 1) name else fit(name, " ($it)")) }.first { !it.exists() }

    companion object {
        const val MAX_BYTES = 200L * 1_048_576
        /** Start of the name of an unfinished copy. No file name starts with a dot ([clean]). */
        private const val PART = ".part"
        /** Limits of a file name. The file system counts bytes (255). */
        private const val MAX_NAME = 120
        private const val MAX_NAME_BYTES = 240
        private const val MAX_EXTENSION = 16
        private val lock = Any()

        /** Files of the message that is not sent yet. No tool can reach them: they get into a chat when the user sends it. */
        fun unsent(root: File) = AgentFiles(File(root, "unsent-files"))

        fun of(root: File, request: TaskRequest?): AgentFiles = AgentFiles(root, request?.attachments?.get(AgentControllerImpl.THREAD_KEY))

        /** "1.4 MB": for lists and messages. */
        fun size(bytes: Long): String = when {
            bytes < 1_024 -> "$bytes bytes"
            bytes < 1_048_576 -> "${(bytes + 512) / 1_024} KB"
            else -> String.format(java.util.Locale.ROOT, "%.1f MB", bytes / 1_048_576.0)
        }

        /** A file name without folders, control characters or a leading dot, short enough for the file system. A clean name stays as it is. */
        fun clean(name: String): String = fit(name.substringAfterLast('/').substringAfterLast('\\')
            .filterNot { it.isISOControl() || it in "<>:\"|?*" }.trimStart { it == '.' || it.isWhitespace() }.trimEnd().ifEmpty { "file" })

        /** [name] with [suffix] before its extension; a long name loses the end of its stem. */
        private fun fit(name: String, suffix: String = ""): String {
            val extension = name.substringAfterLast('.', "").let { if (it.isEmpty() || it.length > MAX_EXTENSION) "" else ".$it" }
            val end = suffix + extension
            val stem = name.removeSuffix(extension)
            var chars = 0
            var bytes = end.toByteArray().size
            while (chars < stem.length) {
                val next = Character.charCount(stem.codePointAt(chars))
                bytes += stem.substring(chars, chars + next).toByteArray().size
                if (chars + next + end.length > MAX_NAME || bytes > MAX_NAME_BYTES) return stem.take(chars).trimEnd() + end
                chars += next
            }
            return stem + end
        }
    }
}
