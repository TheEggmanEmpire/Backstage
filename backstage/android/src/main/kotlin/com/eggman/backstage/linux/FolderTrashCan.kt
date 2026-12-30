package com.eggman.backstage.linux

import android.content.Context
import com.eggman.backstage.data.FolderRule
import com.eggman.backstage.data.Settings
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException

/** Everything the folder rules kept, wherever it lies: in the app ([FolderTrash]) and on the storage itself ([StorageTrash]). */
class FolderTrashCan(
    private val app: () -> FolderTrash,
    private val putBack: (FolderTrash.Entry, File) -> String,
    /** The storage's Trash, or null when Linux does not reach storage by path. Throws when Linux is unavailable. */
    private val storage: suspend () -> StorageTrash?,
) {
    /** [overwritten]: an earlier content of a file that was emptied or replaced in place. [volume]: the storage's Trash folder it lies in, empty in the app. */
    data class Item(val id: String, val path: String, val size: Long, val timeMs: Long, val directory: Boolean, val overwritten: Boolean, val volume: String = "")
    /** [problem]: why the storage's part is missing. [more]: there are older entries than [items]. */
    data class Listing(val items: List<Item>, val problem: String? = null, val more: Boolean = false)

    /** The newest [limit] items whose path contains [query]. */
    suspend fun list(query: String = "", limit: Int = Int.MAX_VALUE): Listing = withContext(Dispatchers.IO) {
        val trash = app()
        trash.expire()
        val own = trash.list().map(::item).filter { it.path.contains(query, ignoreCase = true) }
        try {
            val other = storage()?.list(limit) { it.path.contains(query, ignoreCase = true) }
            val all = (own + other?.entries.orEmpty().map(::item)).sortedByDescending { it.timeMs }
            Listing(all.take(limit), more = other?.more == true || all.size > limit)
        } catch (c: CancellationException) {
            throw c
        } catch (e: Exception) {
            Listing(own.take(limit), "Deleted files on shared storage cannot be listed: ${e.message ?: e.javaClass.simpleName}", own.size > limit)
        }
    }

    /** Every item with this id. More than one only when two volumes hold an entry with the same id. */
    suspend fun find(id: String): List<Item> = withContext(Dispatchers.IO) {
        if (id.startsWith(STORAGE)) storage()?.find(id.removePrefix(STORAGE)).orEmpty().map(::item)
        else app().list().map(::item).filter { it.id == id }
    }

    /** Puts exactly this item back and returns its path; it leaves the Trash only then. Fails when the Trash holds something else under its id. */
    suspend fun restore(item: Item): String = withContext(Dispatchers.IO) {
        if (item.id.startsWith(STORAGE)) return@withContext trashOnStorage().let { it.restore(entry(it, item)) }
        val trash = app()
        val entry = trash.list().firstOrNull { item(it) == item } ?: throw missing()
        val path = putBack(entry, trash.content(entry.id) ?: throw missing())
        trash.delete(entry.id)
        path
    }

    suspend fun delete(item: Item): Unit = withContext(Dispatchers.IO) {
        if (item.id.startsWith(STORAGE)) trashOnStorage().let { it.delete(entry(it, item)) } else app().delete(item.id.removePrefix(APP))
    }

    suspend fun empty(): Unit = withContext(Dispatchers.IO) {
        app().empty()
        storage()?.empty()
    }

    private fun item(e: FolderTrash.Entry) = Item(APP + e.id, e.path, e.size, e.timeMs, false, e.overwritten)
    private fun item(e: StorageTrash.Entry) = Item(STORAGE + e.id, e.path, e.size, e.timeMs, e.directory, false, e.trash)
    private suspend fun trashOnStorage() = storage() ?: throw IOException("Linux does not reach shared storage at the moment")
    private suspend fun entry(trash: StorageTrash, item: Item) =
        trash.find(item.id.removePrefix(STORAGE)).firstOrNull { item(it) == item } ?: throw missing()
    private fun missing() = IOException("This file is not in the Trash, or it changed since it was listed")

    companion object {
        private const val APP = "a-"
        private const val STORAGE = "s-"

        fun of(context: Context, settings: Settings): FolderTrashCan {
            val app = context.applicationContext
            return FolderTrashCan({ FolderTrash.of(app) }, { entry, file -> FolderTrashDocuments.restore(app, entry, file) }) {
                val host = LinuxHosts.current
                val rules = settings.folderRules
                val byPath = rules.any { (path, rule) -> rule != FolderRule.FULL && !FolderPaths.picked(path) }
                // Connecting starts Linux, which is of no use when it sees picked folders only.
                if (host == null || !byPath && host.storagePath(settings.linuxContainer) == null) null
                else StorageTrash(LinuxShell.open(host, settings.linuxContainer), rules)
            }
        }
    }
}
