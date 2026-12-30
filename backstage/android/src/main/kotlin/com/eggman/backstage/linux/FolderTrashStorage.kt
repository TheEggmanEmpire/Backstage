package com.eggman.backstage.linux

import com.eggman.backstage.data.FolderRule
import java.io.IOException
import java.util.Base64

/**
 * The Trash folders that [FolderGuardCommands] fills on the storage Linux changes directly: "<id>/" holds the item under
 * its own name and "<id>.path" the path it came from. The id starts with the time in seconds. The folders lie on shared
 * storage, where any app may write, so what they say is checked before it is used.
 */
class StorageTrash(private val shell: LinuxShell, rules: Map<String, FolderRule>, private val now: () -> Long = System::currentTimeMillis) {
    /** [path] is where the item goes back to, [recorded] the same place as the description names it. */
    data class Entry(val trash: String, val id: String, val path: String, val size: Long, val timeMs: Long, val directory: Boolean, val recorded: String = path)
    /** [more]: older entries exist that are not in [entries]. */
    data class Page(val entries: List<Entry>, val more: Boolean)

    /** One answer of the script: its usable entries, and where the next answer goes on; null when there is none. */
    internal class Part(val entries: List<Entry>, val next: String?)

    private val folders = (listOf("${FolderPaths.STORAGE}/${FolderPaths.TRASH}") +
        FolderPaths.canonicalRules(rules).keys.filterNot(FolderPaths::picked).map(FolderPaths::trashFor)).distinct()

    /** The newest [limit] usable entries that [accept] takes. Entries older than [FolderTrash.KEEP_MS] are removed first. */
    suspend fun list(limit: Int = Int.MAX_VALUE, accept: (Entry) -> Boolean = { true }): Page {
        expire()
        val found = ArrayList<Entry>()
        var cursor: String? = ""
        while (cursor != null) {
            val part = read(cursor)
            found += part.entries.filter(accept)
            if (found.size > limit) break
            cursor = part.next
        }
        return Page(found.take(limit), found.size > limit)
    }

    /** The usable entries with this id: normally one; every volume has its own Trash, so there can be more. */
    suspend fun find(id: String): List<Entry> = if (id.matches(idFormat)) read("", id).entries else emptyList()

    private suspend fun expire() {
        run(volumes() + "\nnow=${now() / 1000}\n" + $$"""
            for t in "${T[@]}"; do for p in "$t"/*.path; do
              id=${p##*/}; id=${id%.path}
              [[ $id =~ $$ID ]] && (( now - 10#${id%-*} > $${FolderTrash.KEEP_MS / 1000} )) && rm -rf -- "$t/$id" "$p"
            done; done
            exit 0
        """.trimIndent())
    }

    /** Removes every entry, also those that [list] does not show because what they say is not usable. */
    suspend fun empty() {
        run(volumes() + "\n" + $$"""
            for t in "${T[@]}"; do for p in "$t"/*.path; do
              id=${p##*/}; id=${id%.path}
              [[ $id =~ $$ID ]] || continue
              rm -rf -- "$t/$id" "$p" || exit 1
            done; done
        """.trimIndent())
    }

    /** T = the Trash folders that exist. */
    private fun volumes() = $$"""
        export LC_ALL=C; shopt -s nullglob lastpipe; T=()
        for t in $${folders.joinToString(" ", transform = LinuxShell::quote)} /media/storage/*/$${FolderPaths.TRASH}; do
          [ -d "$t" ] && [ ! -L "$t" ] || continue
          for k in "${T[@]}"; do [ "$k" != "$t" ] || continue 2; done
          T+=("$t")
        done
    """.trimIndent()

    /**
     * The entries after [cursor], newest first, as many as fit into one answer; with [only] those with this id. The
     * answer is the base64 of NUL-terminated fields: "more" or "end", then folder, id, kind, size and path of each entry.
     */
    private suspend fun read(cursor: String, only: String = ""): Part = parse(run(volumes() + "\ncursor='$cursor'; only='$only'\n" + $$"""
        more=end; length=0; items=(); fields=(); files=(); sizes=()
        for i in "${!T[@]}"; do for p in "${T[i]}"/*.path; do
          id=${p##*/}; id=${id%.path}
          [[ $id =~ $$ID && ( -z $only || $id == "$only" ) && -f $p && ! -L $p ]] && printf '%s %s\n' "$id" "$i"
        done; done | sort -r | while read -r id i; do
          [[ -z $cursor || "$id $i" < $cursor ]] || continue
          if (( length > $$PART_BYTES )); then more=more; break; fi
          t=${T[i]}; path=
          IFS= read -r -d '' -n 4096 path < "$t/$id.path"
          name=${path##*/}; item=$t/$id/$name
          case $name in ''|.|..) continue ;; esac
          [ -d "$t/$id" ] && [ ! -L "$t/$id" ] || continue
          [ -e "$item" ] || [ -L "$item" ] || continue
          k=f; if [ -d "$item" ] && [ ! -L "$item" ]; then k=d; else files+=("$item"); fi
          items+=("$item"); fields+=("$t" "$id $i" "$k" "$path")
          length=$((length + ${#t} + ${#path} + 50))
        done
        (( ${#files[@]} == 0 )) || stat -c %s -- "${files[@]}" 2>/dev/null | mapfile -t sizes
        if (( ${#sizes[@]} != ${#files[@]} )); then
          sizes=(); for f in "${files[@]}"; do sizes+=("$(stat -c %s -- "$f" 2>/dev/null || echo 0)"); done
        fi
        { printf '%s\0' "$more"
          s=0
          for n in "${!items[@]}"; do
            k=${fields[n*4+2]}
            if [ $k = d ]; then size=$(du -sk -- "${items[n]}" 2>/dev/null | cut -f1); size=$((${size:-0} * 1024)); else size=${sizes[s]}; s=$((s+1)); fi
            printf '%s\0%s\0%s\0%s\0%s\0' "${fields[n*4]}" "${fields[n*4+1]}" "$k" "$size" "${fields[n*4+3]}"
          done
        } | base64 | tr -d '\n'
    """.trimIndent()))

    internal fun parse(output: String): Part {
        val fields = try { String(Base64.getDecoder().decode(output.trim())).split('\u0000') }
            catch (_: IllegalArgumentException) { throw IOException("Unexpected answer from Linux") }
        val rows = fields.drop(1).chunked(5).filter { it.size == 5 }
        val entries = rows.mapNotNull { (trash, key, kind, size, recorded) ->
            val id = key.substringBefore(' ')
            if (!id.matches(idFormat)) null
            else Entry(trash, id, FolderPaths.canonical(recorded), size.toLongOrNull() ?: 0, id.substringBefore('-').toLong() * 1000, kind == "d", recorded)
        }.filter(::plausible)
        return Part(entries, if (fields.first() == "more") rows.lastOrNull()?.get(1) else null)
    }

    /** An item only goes back to the volume it lies on, never through ".." or into the Trash. */
    private fun plausible(entry: Entry): Boolean {
        val volume = entry.trash.removeSuffix("/${FolderPaths.TRASH}")
        return entry.path.startsWith("$volume/") && FolderPaths.normalize(entry.recorded) == entry.recorded &&
            FolderPaths.canonical(entry.recorded) == entry.path && !FolderPaths.inTrash(entry.path)
    }

    /**
     * Puts exactly [entry] back and returns where it is: its old place, or a numbered name beside it when that is taken.
     * Anything else that lies in its Trash folder stays there.
     */
    suspend fun restore(entry: Entry): String {
        require(plausible(entry) && entry.id.matches(idFormat))
        val out = run("t=${LinuxShell.quote(entry.trash)}; id=${entry.id}; path=${LinuxShell.quote(entry.path)}; recorded=${LinuxShell.quote(entry.recorded)}\n" +
            "directory=${entry.directory}; size=${entry.size}\n" + $$"""
            changed() { echo 'It changed in the Trash since it was listed'; exit 1; }
            slot=$t/$id; item=$slot/${path##*/}; found=
            [ ! -L "$t" ] && [ -d "$slot" ] && [ ! -L "$slot" ] && [ -f "$slot.path" ] && [ ! -L "$slot.path" ] || { echo 'It is not in the Trash'; exit 1; }
            [ -e "$item" ] || [ -L "$item" ] || { echo 'It is not in the Trash'; exit 1; }
            IFS= read -r -d '' found < "$slot.path"; [ "$found" = "$recorded" ] || changed
            if [ -d "$item" ] && [ ! -L "$item" ]; then [ $directory = true ] || changed
            else [ $directory = false ] && [ "$(stat -c %s -- "$item")" = $size ] || changed; fi
            folder=${path%/*}; name=${path##*/}; mkdir -p -- "$folder" || exit 1
            stem=$name; end=
            case $name in ?*.*) stem=${name%.*}; end=.${name##*.} ;; esac
            n=1; to=$path
            while [ -e "$to" ] || [ -L "$to" ]; do n=$((n+1)); to="$folder/$stem ($n)$end"; done
            mv -n -- "$item" "$to" || exit 1
            { [ -e "$to" ] || [ -L "$to" ]; } && [ ! -e "$item" ] && [ ! -L "$item" ] || { echo 'It could not be moved back'; exit 1; }
            # A folder that still holds something keeps its description, so that it leaves with the old entries.
            rmdir -- "$slot" 2>/dev/null && rm -f -- "$slot.path"
            printf 'done:%s' "$(printf %s "$to" | base64 | tr -d '\n')"
        """.trimIndent())
        return String(Base64.getDecoder().decode(out.substringAfterLast("done:")))
    }

    /** Removes exactly the two paths of [entry], which are checked and complete before the shell sees them. */
    suspend fun delete(entry: Entry) {
        require(entry.id.matches(idFormat) && entry.trash.startsWith("/") && entry.trash.endsWith("/${FolderPaths.TRASH}"))
        val item = LinuxShell.quote("${entry.trash}/${entry.id}")
        val description = LinuxShell.quote("${entry.trash}/${entry.id}.path")
        run("rm -rf -- $item $description")
    }

    private suspend fun run(script: String): String {
        val result = shell.run(script, timeoutSeconds = 600, maxOutput = 60_000)
        if (!result.ok) throw IOException(result.output.ifBlank { "Linux did not answer" }.take(300))
        return result.output
    }

    companion object {
        /** An answer ends after the entry that passes this size; as base64, with the longest path, it stays below the 60,000 characters of one output. */
        private const val PART_BYTES = 36_000
        private const val ID = "^[0-9]{10}-[0-9a-f]{8}$"
        private val idFormat = Regex(ID)
    }
}
