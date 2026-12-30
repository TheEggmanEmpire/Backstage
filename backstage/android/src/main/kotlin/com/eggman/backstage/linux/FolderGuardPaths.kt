package com.eggman.backstage.linux

import com.eggman.backstage.data.FolderRule
import java.text.Normalizer
import java.util.Locale

/** Paths of the phone's folders as Linux sees them, and which folder rule covers a path. */
object FolderPaths {
    /** The folders the user picked for Linux; the app itself serves every change in them. */
    const val PICKED = "/media/android"
    /** The phone's shared storage in a Linux that sees all of it. */
    const val STORAGE = "/media/storage/emulated/0"
    private const val VOLUMES = "/media/storage"
    /** The Trash of a volume that Linux changes directly: on the same file system, so moving into it copies nothing. */
    const val TRASH = ".backstage-trash"

    data class Match(val root: String, val rule: FolderRule)

    /** Other names of the shared storage. Linux as the shell user also has all volumes below [PICKED]. */
    private val aliases = listOf(
        "/media/storage/self/primary", "/media/android/emulated/0", "/media/android/self/primary",
        "/storage/emulated/0", "/storage/self/primary", "/mnt/user/0/primary", "/mnt/sdcard", "/sdcard",
    )

    /** An absolute path without empty, "." and ".." parts. Links are not followed. */
    fun normalize(path: String): String {
        val parts = ArrayList<String>()
        for (part in path.split('/')) when (part) {
            "", "." -> Unit
            ".." -> parts.removeLastOrNull()
            else -> parts += part
        }
        return "/" + parts.joinToString("/")
    }

    /** [normalize], with every name of the shared storage replaced by [STORAGE]. */
    fun canonical(path: String): String {
        val plain = normalize(path)
        aliases.firstOrNull { covers(it, plain) }?.let { return STORAGE + plain.drop(it.length) }
        return if (covers("/storage", plain) && plain.length > "/storage".length) "/media$plain" else plain
    }

    /** Android's storage ignores case, Unicode composition and invisible characters in names, so comparisons do too. */
    private fun fold(path: String): String = Normalizer.normalize(path, Normalizer.Form.NFD)
        .filterNot { Character.getType(it) == Character.FORMAT.toInt() }.uppercase(Locale.ROOT).lowercase(Locale.ROOT)

    private fun covers(root: String, path: String): Boolean {
        val r = fold(root).trimEnd('/')
        val p = fold(path)
        return p == r || p.startsWith("$r/")
    }

    /** The rules by canonical path; the stricter one wins when two entries name the same folder. */
    fun canonicalRules(rules: Map<String, FolderRule>): Map<String, FolderRule> {
        val result = LinkedHashMap<String, FolderRule>()
        for ((path, rule) in rules) {
            val root = canonical(path)
            val known = result.keys.firstOrNull { fold(it) == fold(root) } ?: root
            result[known] = maxOf(result[known] ?: FolderRule.FULL, rule)
        }
        return result
    }

    /** The rule of the innermost folder with a rule that contains [path], or null. */
    fun match(path: String, rules: Map<String, FolderRule>): Match? {
        val target = canonical(path)
        return canonicalRules(rules).filterKeys { covers(it, target) }.maxByOrNull { fold(it.key).length }?.let { Match(it.key, it.value) }
    }

    /** A protected folder somewhere below [path], or null. Removing [path] would remove it too. */
    fun protectedBelow(path: String, rules: Map<String, FolderRule>): String? {
        val target = canonical(path)
        return canonicalRules(rules).entries.firstOrNull { it.value != FolderRule.FULL && covers(target, it.key) }?.key
    }

    fun picked(path: String): Boolean = canonical(path).let { covers(PICKED, it) }

    /** Whether [path] is the Trash of a volume or something in it. */
    fun inTrash(path: String): Boolean = normalize(path).split('/').any { fold(it) == TRASH }

    /** The Trash for what is deleted in [root]: at the top of its storage volume, else next to [root]. */
    fun trashFor(root: String): String {
        val path = canonical(root)
        if (covers(STORAGE, path)) return "$STORAGE/$TRASH"
        if (path.startsWith("$VOLUMES/")) return "$VOLUMES/${path.removePrefix("$VOLUMES/").substringBefore('/')}/$TRASH"
        return "${path.substringBeforeLast('/')}/$TRASH"
    }
}
