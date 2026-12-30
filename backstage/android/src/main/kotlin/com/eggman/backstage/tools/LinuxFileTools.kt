package com.eggman.backstage.tools

import com.eggman.backstage.exec.ScreenImage
import com.eggman.backstage.exec.TargetKind
import com.eggman.backstage.linux.LinuxShell
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.security.MessageDigest

/** What each agent last saw of a file, so that an edit based on an older state is noticed. */
class LinuxFileMemory {
    private val seen = java.util.WeakHashMap<Any, LinkedHashMap<String, String>>()

    @Synchronized fun remember(ctx: ToolContext, path: String, content: ByteArray) {
        val files = seen.getOrPut(ctx.hooks ?: this) { LinkedHashMap() }
        files.remove(path)
        files[path] = digest(content)
        while (files.size > 200) files.remove(files.keys.first())
    }

    /** False only when the agent saw the file with other content. */
    @Synchronized fun current(ctx: ToolContext, path: String, content: ByteArray): Boolean =
        seen[ctx.hooks ?: this]?.get(path).let { it == null || it == digest(content) }

    private fun digest(content: ByteArray) = MessageDigest.getInstance("SHA-256").digest(content).joinToString("") { "%02x".format(it) }
}

/** The text of a file, or null when it is not UTF-8 text. */
internal fun linuxText(bytes: ByteArray): String? {
    if ((0 until minOf(bytes.size, 8_000)).any { bytes[it] == 0.toByte() }) return null
    return try { Charsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString() } catch (_: CharacterCodingException) { null }
}

private suspend fun LinuxShell.whole(path: String): ByteArray {
    val file = read(path)
    if (file.size > file.bytes.size) throw ToolFailure("The file is larger than ${LinuxShell.MAX_FILE / 1_048_576} MB (${file.size} bytes). Use linux_shell with sed, head, tail or grep.")
    return file.bytes
}

private const val PATH = "Path in Linux; a relative path starts in this chat's workspace folder"

class LinuxReadFileTool(private val linux: LinuxAccess, private val files: LinuxFileMemory) : Tool {
    override val name = "linux_read_file"
    override val description = "Read a text file in the phone's Linux, with line numbers. Long files come in parts: go on with offset. For pictures use linux_view_image."
    override val schema = Schema.obj(
        "path" to Schema.str(PATH),
        "offset" to Schema.int("First line to show (default 1)"),
        "limit" to Schema.int("How many lines (default and maximum $MAX_LINES)"),
        "line_numbers" to Schema.bool("Put the line number in front of each line (default true)"),
        required = listOf("path"),
    )
    override val targets = emptySet<TargetKind>()
    override val guarded = true
    override val offered get() = linux.offered

    override suspend fun run(ctx: ToolContext, args: Args): ToolResult = linuxResult {
        val offset = args.optInt("offset") ?: 1
        if (offset < 1) throw ToolArgumentException("offset starts at 1")
        val limit = (args.optInt("limit") ?: MAX_LINES).coerceIn(1, MAX_LINES)
        val numbers = args.bool("line_numbers", true)
        val session = linux.open(ctx)
        val (place, refusal) = session.readable(ctx, args.string("path"), "Read a file")
        refusal?.let { return@linuxResult it }
        val bytes = session.shell.whole(place.path)
        val text = linuxText(bytes) ?: return@linuxResult ToolResult.error("${place.path} is not UTF-8 text (${bytes.size} bytes)." +
            if (LinuxImages.type(bytes) != null) " It is a picture: use linux_view_image." else " Look at it with linux_shell, e.g. file or xxd.")
        files.remember(ctx, place.path, bytes)
        if (text.isEmpty()) return@linuxResult ToolResult("${place.path} is empty.")
        // Only the shown lines become strings: a file of mostly line breaks has millions of them.
        val end = if (text.endsWith('\n')) text.length - 1 else text.length
        val total = 1 + (0 until end).count { text[it] == '\n' }
        if (offset > total) return@linuxResult ToolResult.error("${place.path} has only $total lines.")
        var at = 0
        repeat(offset - 1) { at = text.indexOf('\n', at) + 1 }
        val out = StringBuilder()
        var next = offset
        while (next <= total && next - offset < limit) {
            val stop = text.indexOf('\n', at).let { if (it < 0 || it > end) end else it }
            val length = (if (stop > at && text[stop - 1] == '\r') stop - 1 else stop) - at
            val shown = text.substring(at, at + minOf(length, MAX_LINE)) +
                if (length > MAX_LINE) " [... ${length - MAX_LINE} more characters in this line]" else ""
            if (out.isNotEmpty() && out.length + shown.length > MAX_TEXT) break
            if (numbers) out.append("%6d\t".format(next))
            out.append(shown).append('\n')
            at = stop + 1
            next++
        }
        val rest = if (next > total) "" else "[Lines $offset to ${next - 1} of $total. Go on with offset=$next.]"
        ToolResult(out.append(rest).toString().trimEnd('\n'))
    }

    companion object {
        const val MAX_LINES = 2_000
        private const val MAX_LINE = 2_000
        private const val MAX_TEXT = 28_000
    }
}

class LinuxWriteFileTool(private val linux: LinuxAccess, private val files: LinuxFileMemory) : Tool {
    override val name = "linux_write_file"
    override val description = "Create or replace a text file in the phone's Linux; missing folders are created. Free inside this chat's workspace, elsewhere the user is asked. In a phone folder set to “No deleting” the earlier content goes to the Trash first. To change a part of a file use linux_edit_file."
    override val schema = Schema.obj(
        "path" to Schema.str(PATH),
        "content" to Schema.str("The whole new content"),
        required = listOf("path", "content"),
    )
    override val targets = emptySet<TargetKind>()
    override val mutating = true
    override val guarded = true
    override val offered get() = linux.offered

    override suspend fun run(ctx: ToolContext, args: Args): ToolResult = linuxResult {
        val path = args.string("path")
        if (!args.has("content")) throw ToolArgumentException("Missing required argument 'content'")
        val content = args.json.get("content").toString()
        val bytes = content.toByteArray()
        if (bytes.size > LinuxShell.MAX_FILE) throw ToolArgumentException("content is larger than ${LinuxShell.MAX_FILE / 1_048_576} MB")
        val session = linux.open(ctx)
        val place = session.workspace.place(session.shell, path)
        session.refuseWrite(ctx, place, "Write a file", "New content:\n${LinuxAccess.shown(content)}")?.let { return@linuxResult it }
        val note = session.write(place, bytes)
        files.remember(ctx, place.path, bytes)
        ToolResult("Wrote ${bytes.size} bytes to ${place.path}$note")
    }
}

class LinuxEditFileTool(private val linux: LinuxAccess, private val files: LinuxFileMemory) : Tool {
    override val name = "linux_edit_file"
    override val description = "Replace text in a file in the phone's Linux. old_text must match the file exactly, without line numbers, and occur once; replace_all changes every occurrence. " +
        "Read the file first; the edit is refused when the file changed since then. Free inside this chat's workspace, elsewhere the user is asked."
    override val schema = Schema.obj(
        "path" to Schema.str(PATH),
        "old_text" to Schema.str("The exact text to replace, with enough lines around it to be unique"),
        "new_text" to Schema.str("The text to put there; empty deletes old_text"),
        "replace_all" to Schema.bool("Replace every occurrence (default false)"),
        required = listOf("path", "old_text", "new_text"),
    )
    override val targets = emptySet<TargetKind>()
    override val mutating = true
    override val guarded = true
    override val offered get() = linux.offered

    override suspend fun run(ctx: ToolContext, args: Args): ToolResult = linuxResult {
        val path = args.string("path")
        val old = args.string("old_text")
        if (!args.has("new_text")) throw ToolArgumentException("Missing required argument 'new_text'")
        val new = args.json.get("new_text").toString()
        if (old == new) throw ToolArgumentException("old_text and new_text are the same")
        val all = args.bool("replace_all", false)
        val session = linux.open(ctx)
        val place = session.workspace.place(session.shell, path)
        // One question covers reading and changing the file, so it comes before the first look at it.
        session.refuseWrite(ctx, place, "Change a file", "Replace${if (all) " everywhere" else ""}:\n${LinuxAccess.shown(old)}\n\nWith:\n${LinuxAccess.shown(new)}")?.let { return@linuxResult it }
        val bytes = session.shell.whole(place.path)
        val text = linuxText(bytes) ?: return@linuxResult ToolResult.error("${place.path} is not UTF-8 text.")
        if (!files.current(ctx, place.path, bytes)) return@linuxResult ToolResult.error("Not done: ${place.path} changed since you read it. Read it again, then edit.")
        // A file with Windows line ends is shown without them, so the text to find comes without them too.
        val windows = old !in text && "\r\n" in text && '\r' !in old
        val find = if (windows) old.replace("\n", "\r\n") else old
        val put = if (windows && '\r' !in new) new.replace("\n", "\r\n") else new
        val count = text.windowedCount(find)
        if (count == 0) return@linuxResult ToolResult.error("Not done: old_text does not occur in ${place.path}. It must match exactly, including spaces.")
        if (count > 1 && !all) return@linuxResult ToolResult.error("Not done: old_text occurs $count times in ${place.path}. Add surrounding lines to make it unique, or set replace_all.")
        // The size is known before the new text is built: many short matches and a long new_text would need far more memory than the file.
        val size = bytes.size + count.toLong() * (put.toByteArray().size - find.toByteArray().size)
        if (size > LinuxShell.MAX_FILE) return@linuxResult ToolResult.error("Not done: the file would be larger than ${LinuxShell.MAX_FILE / 1_048_576} MB.")
        val changed = text.replace(find, put).toByteArray()
        val note = session.write(place, changed)
        files.remember(ctx, place.path, changed)
        ToolResult("Replaced $count occurrence${if (count == 1) "" else "s"} in ${place.path}$note")
    }

    private fun String.windowedCount(part: String): Int {
        var n = 0
        var at = indexOf(part)
        while (at >= 0) { n++; at = indexOf(part, at + part.length) }
        return n
    }
}

class LinuxListFilesTool(private val linux: LinuxAccess) : Tool {
    override val name = "linux_list_files"
    override val description = "List a folder in the phone's Linux: type, size, time and name. depth shows folders inside it too."
    override val schema = Schema.obj(
        "path" to Schema.str("$PATH (default: the workspace itself)"),
        "depth" to Schema.int("Levels to show (default 1, at most 5)"),
    )
    override val targets = emptySet<TargetKind>()
    override val guarded = true
    override val offered get() = linux.offered

    override suspend fun run(ctx: ToolContext, args: Args): ToolResult = linuxResult {
        val depth = (args.optInt("depth") ?: 1).coerceIn(1, 5)
        val session = linux.open(ctx)
        val (place, refusal) = session.readable(ctx, args.optString("path") ?: ".", "List a folder")
        refusal?.let { return@linuxResult it }
        // Names end with NUL, because a name may contain a line break; such breaks are shown as "?".
        val result = session.shell.run("d=${LinuxShell.quote(place.path)}\n[ -e \"\$d\" ] || { echo 'No such folder'; exit 44; }\n[ -d \"\$d\" ] || { echo 'Not a folder'; exit 44; }\n" +
            "find \"\$d\" -mindepth 1 -maxdepth $depth -printf '%y %10s %TY-%Tm-%Td %TH:%TM %P\\t%l\\0' 2>/dev/null | tr '\\n\\0' '?\\n' | LC_ALL=C sort -k 5 | head -n ${MAX_ENTRIES + 1}\nexit 0",
            timeoutSeconds = 120, maxOutput = 60_000)
        if (!result.ok) return@linuxResult ToolResult.error("${place.path}: ${result.output.take(300)}")
        val entries = result.output.lines().filter { it.isNotBlank() }
        val out = StringBuilder(place.path).append('\n')
        if (entries.isEmpty()) out.append("(empty)")
        var shown = 0
        for (entry in entries.take(MAX_ENTRIES)) {
            val name = entry.substringBeforeLast('\t')
            val link = entry.substringAfterLast('\t', "")
            val line = LinuxAccess.visible(name + (if (entry.startsWith("d")) "/" else "") + if (link.isEmpty()) "" else " -> $link")
            if (out.length + line.length > MAX_TEXT) break
            out.append(line).append('\n')
            shown++
        }
        if (shown < entries.size) out.append("[Only the first $shown entries are shown. List a folder inside it, or use linux_shell with find.]")
        ToolResult(out.toString().trimEnd('\n'))
    }

    private companion object {
        const val MAX_ENTRIES = 500
        const val MAX_TEXT = 28_000
    }
}

class LinuxViewImageTool(private val linux: LinuxAccess, private val encode: (ByteArray) -> ScreenImage? = LinuxImages::encode) : Tool {
    override val name = "linux_view_image"
    override val description = "Look at a picture in the phone's Linux (PNG, JPEG, WebP or GIF), e.g. a chart a script made. Large pictures are made smaller."
    override val schema = Schema.obj("path" to Schema.str(PATH), required = listOf("path"))
    override val targets = emptySet<TargetKind>()
    override val guarded = true
    override val offered get() = linux.offered

    override suspend fun run(ctx: ToolContext, args: Args): ToolResult = linuxResult {
        if (!ctx.visionEnabled) return@linuxResult ToolResult.error("The chosen model cannot see pictures.")
        val session = linux.open(ctx)
        val (place, refusal) = session.readable(ctx, args.string("path"), "Look at a picture")
        refusal?.let { return@linuxResult it }
        val bytes = session.shell.whole(place.path)
        val type = LinuxImages.type(bytes) ?: return@linuxResult ToolResult.error("${place.path} is not a PNG, JPEG, WebP or GIF picture.")
        val image = encode(bytes) ?: return@linuxResult ToolResult.error("${place.path} is a damaged or unsupported $type picture.")
        ToolResult("${place.path} ($type, ${image.displayWidth} x ${image.displayHeight})", image = image)
    }
}
