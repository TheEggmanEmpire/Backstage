package com.eggman.backstage.linux

import com.eggman.backstage.skills.InstalledSkill
import com.eggman.backstage.skills.SkillStore
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.OutputStream
import java.security.MessageDigest
import java.util.zip.GZIPOutputStream

/** Copies the enabled skills into Linux, so that the agent can run their scripts there. */
internal class LinuxSkills(private val store: SkillStore) {
    /** Replaces [folder] when the enabled skills are not the ones of [version], the version it holds. */
    suspend fun copyTo(shell: LinuxShell, folder: String, version: String) {
        val skills = store.enabled()
        val files = skills.associateWith { s -> s.files.mapNotNull { f -> runCatching { store.resolveFile(s.name, f.path) }.getOrNull()?.let { Entry(it.first, it.second, f.script) } } }
        val wanted = fingerprint(files)
        if (wanted == version) return
        val id = LinuxShell.newId()
        val fresh = "$folder.$id"
        val target = LinuxShell.quote(folder)
        val staged = LinuxShell.quote(fresh)
        try {
            val left = ArrayList<String>()
            check(shell.run("mkdir -p $staged", timeoutSeconds = 60).ok) { "The skills cannot be copied to Linux" }
            for ((skill, entries) in files) {
                val archive = archive(skill.name, entries)
                if (archive == null) { left += skill.name; continue }
                shell.write("${LinuxShell.RUN}/$id.tgz", archive)
                val unpacked = shell.run("tar -xzf ${LinuxShell.RUN}/$id.tgz -C $staged --no-same-owner", timeoutSeconds = 300)
                if (!unpacked.ok) left += skill.name
            }
            val note = "Copies of the skills that are switched on in Backstage. Changes here are lost: they are replaced when a skill changes.\n" +
                if (left.isEmpty()) "" else "Not copied (too large): ${left.joinToString()}\n"
            val swapped = shell.run("printf %s ${LinuxShell.quote(note)} > $staged/README.md && printf %s $wanted > $staged/.version && chmod -R a-w $staged && chmod u+w $staged && " +
                "{ chmod -R u+w $target; rm -rf -- $target; } && mv -- $staged $target && chmod u-w $target", timeoutSeconds = 300)
            check(swapped.ok) { "The skills cannot be copied to Linux: ${swapped.output.take(200)}" }
        } finally {
            shell.run("rm -f ${LinuxShell.RUN}/$id.tgz; [ ! -e $staged ] || { chmod -R u+w $staged; rm -rf -- $staged; }", timeoutSeconds = 120)
        }
    }

    internal class Entry(val path: String, val file: File, val script: Boolean)

    private fun fingerprint(skills: Map<InstalledSkill, List<Entry>>): String {
        val digest = MessageDigest.getInstance("SHA-256")
        skills.forEach { (skill, entries) ->
            digest.update("${skill.name}\u0000".toByteArray())
            entries.forEach { digest.update("${it.path}\u0000${it.file.length()}\u0000${it.file.lastModified()}\u0000".toByteArray()) }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    companion object {
        /** A .tar.gz with the skill as one folder, or null when it is larger than one file may be. */
        internal fun archive(name: String, entries: List<Entry>): ByteArray? {
            if (entries.sumOf { it.file.length() } > MAX_UNPACKED) return null
            val bytes = ByteArrayOutputStream()
            GZIPOutputStream(bytes).use { out ->
                entries.forEach { e -> tarFile(out, "$name/${e.path}", e.file.readBytes(), if (e.script) "0000755" else "0000644") }
                out.write(ByteArray(1024))
            }
            return bytes.toByteArray().takeIf { it.size <= LinuxShell.MAX_FILE }
        }

        private const val MAX_UNPACKED = 60L * 1_048_576

        private fun tarFile(out: OutputStream, path: String, content: ByteArray, mode: String) {
            val name = path.toByteArray()
            // A name longer than the header's field goes into an entry of its own before the file (type L).
            if (name.size > 100) tarEntry(out, "././@LongLink".toByteArray(), name + 0, "0000644", 'L')
            tarEntry(out, name.copyOf(minOf(name.size, 100)), content, mode, '0')
        }

        private fun tarEntry(out: OutputStream, name: ByteArray, content: ByteArray, mode: String, type: Char) {
            val header = ByteArray(512)
            fun put(at: Int, value: ByteArray) = value.copyInto(header, at)
            put(0, name)
            put(100, mode.toByteArray())
            put(108, "0000000".toByteArray())
            put(116, "0000000".toByteArray())
            put(124, "%011o".format(content.size).toByteArray())
            put(136, "00000000000".toByteArray())
            put(148, "        ".toByteArray())
            header[156] = type.code.toByte()
            put(257, "ustar  ".toByteArray())
            put(148, "%06o\u0000 ".format(header.sumOf { it.toInt() and 0xff }).toByteArray())
            out.write(header)
            out.write(content)
            out.write(ByteArray((512 - content.size % 512) % 512))
        }
    }
}
