package com.eggman.backstage.files

import android.content.ContentResolver
import android.content.Context
import android.content.Intent
import android.content.res.AssetFileDescriptor
import android.net.Uri
import android.os.CancellationSignal
import android.provider.OpenableColumns
import android.webkit.MimeTypeMap
import com.eggman.backstage.entry.EntryRouter
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.io.IOException

/** Files another app shared: copied at once, because the permission to read them ends soon. */
object SharedFiles {
    data class Copied(val names: List<String>, val problems: List<String>)

    /**
     * The addresses of the files in a share [intent]. Any app can send one, so nothing in it may fail the caller. An old
     * share that is opened again from the recent apps brings no files: the permission to read them is gone.
     */
    @Suppress("DEPRECATION")
    fun streams(intent: Intent): List<String> {
        if (intent.action != Intent.ACTION_SEND && intent.action != Intent.ACTION_SEND_MULTIPLE) return emptyList()
        if (intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY != 0) return emptyList()
        val extra = try { intent.extras?.get(Intent.EXTRA_STREAM) } catch (_: RuntimeException) { null }
        val clip = try { intent.clipData } catch (_: RuntimeException) { null }
        val uris = when (extra) {
            is Uri -> listOf(extra)
            is List<*> -> extra.filterIsInstance<Uri>()
            else -> emptyList()
        } + if (clip == null) emptyList() else (0 until clip.itemCount).mapNotNull { clip.getItemAt(it).uri }
        return uris.map { it.toString() }.distinct()
    }

    /** How much one message may bring. [free]: the bytes left on the storage of a folder, of which [reserve] stay free. */
    class Limits(
        val file: Long = AgentFiles.MAX_BYTES,
        val total: Long = 500L * 1_048_576,
        val reserve: Long = 500L * 1_048_576,
        /** A source that hands over nothing for this long is given up. */
        val stallMs: Long = 60_000,
        val free: (File) -> Long = File::getUsableSpace,
    )

    /**
     * Copies the files [uris] into [files]. Cancelling ends it at once, even when another app's provider blocks, and
     * removes what this call copied.
     */
    suspend fun copy(context: Context, uris: List<String>, files: AgentFiles, limits: Limits = Limits()): Copied = withContext(Dispatchers.IO) {
        val names = ArrayList<String>()
        val problems = ArrayList<String>()
        try {
            for (text in uris.take(EntryRouter.MAX_FILES)) {
                currentCoroutineContext().ensureActive()
                val uri = Uri.parse(text)
                val copy = Copy(context.contentResolver, uri, files, limits)
                try {
                    if (!EntryRouter.shareable(text, context.packageName) || own(context, uri)) throw IOException("it is not a file of another app")
                    names += copy.await()
                } catch (e: CancellationException) {
                    throw e
                } catch (e: SecurityException) {
                    problems += "${copy.name}: the app that shared it does not allow reading it"
                } catch (e: IOException) {
                    problems += "${copy.name}: ${e.message}"
                } catch (e: RuntimeException) {
                    // Whatever another app's provider throws arrives here.
                    problems += "${copy.name}: the app that shared it failed"
                }
            }
        } catch (e: CancellationException) {
            names.forEach { runCatching { files.delete(it) } }
            throw e
        }
        Copied(names, problems)
    }

    /** One file on its way. Another app's provider can block a read for ever, so nothing waits for its thread. */
    private class Copy(private val resolver: ContentResolver, private val uri: Uri, private val files: AgentFiles, private val limits: Limits) {
        @Volatile var name = "file"
            private set
        private val signal = CancellationSignal()
        @Volatile private var source: AssetFileDescriptor? = null
        @Volatile private var stopped = false
        @Volatile private var lastPart = System.nanoTime()
        private var saved: File? = null

        suspend fun await(): String {
            val work = CoroutineScope(Dispatchers.IO).async { read().also { saved = it }.name }
            try {
                while (withTimeoutOrNull(500) { work.join() } == null) {
                    if (System.nanoTime() - lastPart > limits.stallMs * 1_000_000) throw IOException("the app that shared it does not hand it over")
                }
                return work.await()
            } catch (e: Throwable) {
                stopped = true
                // Off this thread: closing can wait for the other app, too.
                CoroutineScope(Dispatchers.IO).launch { runCatching { signal.cancel() }; runCatching { source?.close() } }
                work.invokeOnCompletion { saved?.delete() }
                throw e
            }
        }

        private fun read(): File {
            name = runCatching { name(resolver, uri, signal) }.getOrDefault("file")
            files.folder.mkdirs()
            val left = limits.total - files.list().sumOf { it.length() }
            val space = limits.free(files.folder) - limits.reserve
            val most = minOf(limits.file, left, space)
            val tooLarge = when (most) {
                limits.file -> "it is larger than ${AgentFiles.size(limits.file)}"
                left -> "the files of one message can have ${AgentFiles.size(limits.total)} together"
                else -> "there is not enough free space on the phone"
            }
            val opened = resolver.openAssetFileDescriptor(uri, "r", signal) ?: throw IOException("the app that shared it does not hand it over")
            source = opened
            return opened.use {
                if (most <= 0 || it.length > most) throw IOException(tooLarge)
                try {
                    it.createInputStream().use { input -> files.save(name, input, most, ::part) }
                } catch (_: FileTooLarge) {
                    throw IOException(tooLarge)
                }
            }
        }

        private fun part() {
            if (stopped) throw IOException("stopped")
            lastPart = System.nanoTime()
        }
    }

    private fun own(context: Context, uri: Uri): Boolean =
        uri.authority?.substringAfterLast('@')?.let { context.packageManager.resolveContentProvider(it, 0)?.packageName } == context.packageName

    private fun name(resolver: ContentResolver, uri: Uri, signal: CancellationSignal): String {
        val given = runCatching {
            resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null, signal)?.use { if (it.moveToFirst()) it.getString(0) else null }
        }.getOrNull()?.takeIf { it.isNotBlank() }
        val name = AgentFiles.clean(given ?: uri.lastPathSegment.orEmpty())
        if ('.' in name) return name
        val ending = runCatching { resolver.getType(uri) }.getOrNull()?.let { MimeTypeMap.getSingleton().getExtensionFromMimeType(it) }
        return if (ending == null) name else "$name.$ending"
    }
}

/** How the files of a message reach the agent: a list of all, and the pictures themselves. */
object MessageFiles {
    const val KEY = "files"
    const val MAX_IMAGES = 5
    /** All pictures of a message together: the agent's engine takes a message of at most 1 MB. */
    private const val MAX_IMAGE_CHARS = 700_000
    private val IMAGES = setOf("jpg", "jpeg", "png", "webp", "gif", "heic", "heif", "avif", "bmp")

    fun isImage(name: String) = name.substringAfterLast('.', "").lowercase() in IMAGES

    /** One line per file: name, type and size. */
    fun list(files: List<File>, type: (String) -> String = PhoneExchange::mimeType): String =
        files.joinToString("\n") { "${it.name} (${type(it.name)}, ${AgentFiles.size(it.length())})" }

    /** The attachments of a message with [files]. A picture that cannot be read is only listed. */
    fun attachments(files: List<File>, type: (String) -> String = PhoneExchange::mimeType, picture: (File, Int) -> String? = ::jpeg): Map<String, String> {
        if (files.isEmpty()) return emptyMap()
        val out = linkedMapOf(KEY to "In this chat's files; files_list, file_read and file_view open them:\n" + list(files, type))
        val images = files.filter { isImage(it.name) }.take(MAX_IMAGES)
        images.forEach { file ->
            val room = MAX_IMAGE_CHARS / images.size
            picture(file, room)?.takeIf { it.length <= room }?.let { out["picture ${file.name}"] = "data:image/jpeg;base64,$it" }
        }
        return out
    }

    private fun jpeg(file: File, maxChars: Int): String? = runCatching { Pictures.load(file, maxChars).base64 }.getOrNull()
}
