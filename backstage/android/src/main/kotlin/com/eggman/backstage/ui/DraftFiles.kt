package com.eggman.backstage.ui

import android.content.Context
import com.eggman.backstage.files.AgentFiles
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.File

/**
 * The files of the unsent message, one set per process like its [ComposerDraft]. They lie outside every chat, so no task
 * can read them; [publish] puts them into the chat when the user sends the message.
 */
class DraftFiles(internal val drafts: ComposerDraftStore, private val root: File) {
    private val unsent = AgentFiles.unsent(root)
    private val turn = Mutex()
    private val waiting = Any()
    private var jobs = 0
    private val _busy = MutableStateFlow(false)
    /** Shared files are being copied, or a message with files is being sent. */
    val busy: StateFlow<Boolean> = _busy.asStateFlow()

    private var missing: List<String>

    init {
        // At the start of the process no copy runs: what the draft does not name was never sent.
        val names = drafts.state.value.files
        unsent.folder.listFiles()?.filter { it.name !in names }?.forEach { it.deleteRecursively() }
        val there = unsent.list().map { it.name }.toSet()
        missing = names.filter { it !in there }
        if (missing.isNotEmpty()) drafts.update { it.copy(files = it.files - missing.toSet()) }
    }

    /** Files of the stored draft that are gone; the caller tells the user, so they are named once. */
    fun takeMissing(): List<String> = synchronized(waiting) { missing.also { missing = emptyList() } }

    /** Runs [block], which changes the files, after the ones before it. */
    suspend fun <T> work(block: suspend (AgentFiles) -> T): T {
        count(1)
        try { return turn.withLock { block(unsent) } } finally { count(-1) }
    }

    private fun count(by: Int) = synchronized(waiting) { jobs += by; _busy.value = jobs > 0 }

    fun remove(name: String) {
        if (name !in drafts.state.value.files) return
        drafts.update { it.copy(files = it.files - name) }
        runCatching { unsent.delete(name) }
    }

    /** Files that are in the chat; [undo] takes them back into the unsent message. */
    class Published(val files: List<File>, val undo: () -> Unit)

    /** Moves the files [names] into [chat], all of them or none. The failure names the file. */
    fun publish(names: List<String>, chat: String): Result<Published> {
        val target = AgentFiles(root, chat)
        val moved = ArrayList<File>()
        val undo = { moved.forEach { runCatching { target.move(it.name, unsent) } } }
        for (name in names) {
            val there = runCatching { unsent.move(name, target)?.let(target::get) }.getOrNull()
            if (there == null) {
                undo()
                return Result.failure(java.io.IOException("“$name” could not be added to the chat, so nothing was sent. Remove the file or try again."))
            }
            moved += there
        }
        return Result.success(Published(moved, undo))
    }

    companion object {
        @Volatile private var instance: DraftFiles? = null

        fun get(context: Context): DraftFiles = synchronized(this) {
            val drafts = ComposerDrafts.get(context)
            instance?.takeIf { it.drafts === drafts } ?: DraftFiles(drafts, context.applicationContext.filesDir).also { instance = it }
        }
    }
}
