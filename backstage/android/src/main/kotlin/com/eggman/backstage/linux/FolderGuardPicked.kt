package com.eggman.backstage.linux

import com.eggman.backstage.data.FolderRule
import com.eggman.backstage.data.Settings
import java.io.IOException
import java.util.concurrent.atomic.AtomicInteger

/**
 * The folder rules for the folders the user picked for Linux, where the app serves every change of every Linux program.
 * Answers are Linux error numbers; 0 lets the request go on.
 *
 * Read only: every change fails as on a read-only file system. No deleting: content that a request would destroy
 * (deleting a file, replacing one by a rename, emptying one while opening it) is copied to the Trash first. When that is
 * impossible, or the Trash is off, the request fails and the content stays. An empty folder holds nothing to keep: with
 * the Trash on it is simply removed. A program that changes a file in place is not held up: the content before the change
 * is kept when that is possible ([change]).
 */
class PickedFolderGuard(private val state: () -> State?, private val trash: FolderTrash) {
    data class State(val rules: Map<String, FolderRule>, val trash: Boolean)

    /** Whether [path] may be created, written or renamed. */
    fun write(path: String): Int = if (rule(state(), path) == FolderRule.READ_ONLY) EROFS else 0

    /**
     * Before the content at [path] goes away. [overwritten]: the file stays and only its content is emptied; those
     * copies are limited to [MAX_COPY] bytes each. [content] is opened only when it is kept.
     */
    fun discard(path: String, origin: String, directory: Boolean, overwritten: Boolean, content: () -> FolderTrash.Content): Int {
        val now = state()
        return when (rule(now, path)) {
            FolderRule.FULL -> 0
            FolderRule.READ_ONLY -> EROFS
            FolderRule.KEEP -> when {
                directory -> if (now?.trash == true) 0 else EPERM
                else -> content().use { file ->
                    val size = file.size
                    when {
                        overwritten && size == 0L -> 0
                        now?.trash != true -> EPERM
                        overwritten && size > MAX_COPY -> EFBIG
                        else -> try {
                            trash.store(path, origin, overwritten, file)
                            0
                        } catch (_: FolderTrash.Full) {
                            ENOSPC
                        } catch (_: IOException) {
                            EIO
                        }
                    }
                }
            }
        }
    }

    /**
     * Before the file at [path] is opened for changes in place, where nobody can tell what the program will overwrite. An
     * earlier content of up to [MAX_IN_PLACE] bytes is kept. Databases and downloads live from such changes, so they go on
     * without a copy when the file is larger or the Trash is off or full.
     */
    fun change(path: String, origin: String, content: () -> FolderTrash.Content): Int {
        val now = state()
        when (rule(now, path)) {
            FolderRule.FULL -> Unit
            FolderRule.READ_ONLY -> return EROFS
            FolderRule.KEEP -> if (now?.trash == true) try {
                content().use { if (it.size in 1..MAX_IN_PLACE) trash.store(path, origin, overwritten = true, it) }
            } catch (_: IOException) {
                // The change is allowed either way.
            }
        }
        return 0
    }

    /** Without readable settings nobody knows which folders are protected, so all of them are. */
    private fun rule(state: State?, path: String): FolderRule =
        if (state == null) FolderRule.READ_ONLY else FolderPaths.match(path, state.rules)?.rule ?: FolderRule.FULL

    companion object {
        const val EPERM = 1
        const val EIO = 5
        const val EFBIG = 27
        const val ENOSPC = 28
        const val EROFS = 30
        const val MAX_COPY = 256L * 1_048_576
        /** Smaller than [MAX_COPY], because such files can be opened again and again and every opening waits for the copy. */
        const val MAX_IN_PLACE = 32L * 1_048_576
    }
}

/**
 * The folder rules for code that asks often and from any thread: read again only after a change. When reading fails, the
 * rules read last stay in force; null when they could never be read.
 */
class FolderRulesCache(private val settings: () -> Settings) {
    private class Read(val version: Int, val state: PickedFolderGuard.State)

    private val version = AtomicInteger()
    private var observed = false
    @Volatile private var last: Read? = null

    fun state(): PickedFolderGuard.State? {
        val now = version.get()
        last?.takeIf { it.version == now }?.let { return it.state }
        return runCatching {
            val source = settings()
            observe(source)
            PickedFolderGuard.State(source.folderRules, source.folderTrash).also { last = Read(now, it) }
        }.getOrElse { last?.state }
    }

    @Synchronized private fun observe(source: Settings) {
        if (observed) return
        source.observe { version.incrementAndGet() }
        observed = true
    }
}
