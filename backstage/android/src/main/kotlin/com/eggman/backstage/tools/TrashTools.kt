package com.eggman.backstage.tools

import com.eggman.backstage.exec.TargetKind
import com.eggman.backstage.init.Backstage
import com.eggman.backstage.linux.FolderTrashCan
import com.eggman.backstage.linux.LinuxHosts
import kotlinx.coroutines.CancellationException
import org.json.JSONArray
import org.json.JSONObject
import java.time.Instant

/** Files that the folder rules kept when Linux deleted or replaced them. Only the user empties the Trash. */
object TrashTools {
    fun all(): List<Tool> = listOf(TrashListTool(), TrashRestoreTool())

    internal val available: () -> Boolean = {
        LinuxHosts.current != null && runCatching { Backstage.environment.settings.linuxTools }.getOrDefault(false)
    }
    internal val can: () -> FolderTrashCan = { FolderTrashCan.of(Backstage.context, Backstage.environment.settings) }

    /** The path on one line, so that nothing in a file name can look like a further line of a question or an answer. */
    internal fun shown(path: String): String = buildString {
        path.forEach {
            if (it.isISOControl() || Character.getType(it).toByte() in hidden) append("\\u%04x".format(it.code)) else append(it)
        }
    }
    private val hidden = setOf(Character.FORMAT, Character.LINE_SEPARATOR, Character.PARAGRAPH_SEPARATOR)
}

class TrashListTool(
    private val can: () -> FolderTrashCan = TrashTools.can,
    private val available: () -> Boolean = TrashTools.available,
) : Tool {
    override val name = "trash_list"
    override val description = "List the files in the Trash: what Linux programs deleted, replaced or emptied in phone folders " +
        "that the user protects with “No deleting”. Changes that a program makes inside a file, without emptying it first, may be missing. Shows id, original path, size and time, newest first. Entries stay 30 days."
    override val schema = Schema.obj(
        "query" to Schema.str("Only entries whose path contains this text"),
        "limit" to Schema.int("How many entries (default 50, at most 200)"),
    )
    override val targets = emptySet<TargetKind>()
    override val offered get() = available()
    override val guarded = true

    override suspend fun run(ctx: ToolContext, args: Args): ToolResult {
        val query = args.optString("query").orEmpty()
        val limit = (args.optInt("limit") ?: 50).coerceIn(1, 200)
        val listing = can().list(query, limit)
        val rows = JSONArray()
        var length = 0
        for (item in listing.items) {
            val row = JSONObject().put("id", item.id).put("path", TrashTools.shown(item.path)).put("size", item.size)
                .put("deleted", Instant.ofEpochMilli(item.timeMs).toString())
            if (item.directory) row.put("folder", true)
            if (item.overwritten) row.put("earlier_content", true)
            length += row.toString().length
            if (length > MAX_TEXT) break
            rows.put(row)
        }
        val data = JSONObject().put("entries", rows)
        if (!listing.more) data.put("total", listing.items.size)
        if (listing.more || rows.length() < listing.items.size) data.put("note", "Only the newest ${rows.length()} entries are shown. There are older ones; query searches all of them.")
        listing.problem?.let { data.put("problem", it) }
        return ToolResult(data.toString(), data = data)
    }

    private companion object { const val MAX_TEXT = 25_000 }
}

class TrashRestoreTool(
    private val can: () -> FolderTrashCan = TrashTools.can,
    private val available: () -> Boolean = TrashTools.available,
) : Tool {
    override val name = "trash_restore"
    override val description = "Put one entry of the Trash (id from trash_list) back where it was. When its place is taken it gets a " +
        "numbered name; nothing is replaced. The user is asked first."
    override val schema = Schema.obj("id" to Schema.str("The entry's id from trash_list"), required = listOf("id"))
    override val targets = emptySet<TargetKind>()
    override val mutating = true
    override val offered get() = available()
    override val guarded = true

    override suspend fun run(ctx: ToolContext, args: Args): ToolResult {
        val id = args.string("id")
        val trash = can()
        val found = try { trash.find(id) }
            catch (c: CancellationException) { throw c }
            catch (e: Exception) { return ToolResult.error("The Trash cannot be read: ${e.message ?: e.javaClass.simpleName}") }
        if (found.size > 1) return ToolResult.error("Several storage volumes have an entry with this id. The user can restore the right file in Settings under “Trash”.")
        val item = found.firstOrNull() ?: return ToolResult.error("There is no entry “${id.take(60)}” in the Trash. Use an id from trash_list.")
        val path = TrashTools.shown(item.path)
        if (path.length > MAX_PATH) return ToolResult.error("The path is too long to show in a question. The user can restore the file in Settings under “Trash”.")
        val what = if (item.directory) "the folder" else if (item.overwritten) "the earlier content of" else "the file"
        ctx.approveOrRefuse("Restore $what $path from the Trash?") { false }?.let { return it }
        return try {
            ToolResult("Restored to ${TrashTools.shown(trash.restore(item))}")
        } catch (c: CancellationException) {
            throw c
        } catch (e: Exception) {
            ToolResult.error("Not restored: ${e.message ?: e.javaClass.simpleName}. The entry is still in the Trash.")
        }
    }

    private companion object { const val MAX_PATH = 1_000 }
}
