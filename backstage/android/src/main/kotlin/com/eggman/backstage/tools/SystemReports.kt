package com.eggman.backstage.tools

import org.json.JSONArray
import org.json.JSONObject

/** Turns the output of Android's own commands into JSON. Lines in an unknown format are left out. */
internal object SystemReports {
    /** `pm list packages -f -U --show-versioncode` */
    fun packages(out: String): List<JSONObject> = out.lineSequence().mapNotNull { line ->
        val body = line.trim().takeIf { it.startsWith("package:") }?.removePrefix("package:") ?: return@mapNotNull null
        val fields = body.split(' ').filter { it.isNotEmpty() }
        // The file path may itself contain '=' (base64 folder names); the package name never does.
        val head = fields.first()
        JSONObject().put("package", head.substringAfterLast('=')).put("apk", head.substringBeforeLast('=', "").ifEmpty { null }).apply {
            fields.drop(1).forEach { f ->
                when (f.substringBefore(':')) {
                    "versionCode" -> put("version_code", f.substringAfter(':').toLongOrNull())
                    "uid" -> put("uid", f.substringAfter(':').substringBefore(',').toIntOrNull())
                }
            }
        }
    }.toList()

    /** `dumpsys package NAME`: the installed package's own block, for [user]. Null when it is not installed. */
    fun packageDetails(out: String, name: String, user: Int): JSONObject? {
        val lines = out.lines()
        val start = lines.indexOfFirst { it.trim().startsWith("Package [$name]") }.takeIf { it >= 0 } ?: return null
        val indent = lines[start].indent()
        val block = lines.drop(start + 1).takeWhile { it.isBlank() || it.indent() > indent }
        fun value(key: String) = block.firstNotNullOfOrNull { Regex("(?:^|\\s)${Regex.escape(key)}=(\\S+)").find(it)?.groupValues?.get(1) }
            ?.takeUnless { it == "null" }
        fun time(key: String) = block.firstNotNullOfOrNull { l -> l.trim().takeIf { it.startsWith("$key=") }?.substringAfter('=') }
        /** Lines below "[title]:" that are indented deeper. */
        fun section(title: String, from: List<String> = block): List<String> {
            val at = from.indexOfFirst { it.trim() == "$title:" }
            if (at < 0) return emptyList()
            val depth = from[at].indent()
            return from.drop(at + 1).takeWhile { it.isNotBlank() && it.indent() > depth }.map { it.trim() }
        }
        fun grants(from: List<String>) = section("runtime permissions", from).mapNotNull { Regex("^(\\S+): granted=(true|false)").find(it) }
            .map { it.groupValues[1] to (it.groupValues[2] == "true") }
        val userAt = block.indexOfFirst { it.trim().startsWith("User $user:") }
        val userBlock = if (userAt < 0) emptyList() else {
            val depth = block[userAt].indent()
            listOf(block[userAt]) + block.drop(userAt + 1).takeWhile { it.isBlank() || it.indent() > depth }
        }
        val state = userBlock.firstOrNull().orEmpty()
        fun flag(key: String) = Regex("(?:^|\\s)$key=(\\S+)").find(state)?.groupValues?.get(1)
        val runtime = grants(userBlock)
        val installTime = section("install permissions").mapNotNull { Regex("^(\\S+): granted=true").find(it)?.groupValues?.get(1) }
        return JSONObject().put("package", name)
            .put("version_name", value("versionName")).put("version_code", value("versionCode")?.toLongOrNull())
            .put("min_sdk", value("minSdk")?.toIntOrNull()).put("target_sdk", value("targetSdk")?.toIntOrNull())
            .put("installer", value("installerPackageName")).put("first_installed", time("firstInstallTime")).put("last_updated", time("lastUpdateTime"))
            .put("installed", flag("installed")?.toBoolean()).put("stopped", flag("stopped")?.toBoolean()).put("suspended", flag("suspended")?.toBoolean())
            .put("enabled", when (flag("enabled")) { "0", "1" -> true; "2", "3", "4" -> false; else -> null })
            .put("system_app", block.any { it.trim().startsWith("flags=[") && " SYSTEM " in it })
            .put("granted_permissions", JSONArray(runtime.filter { it.second }.map { it.first }))
            .put("denied_permissions", JSONArray(runtime.filterNot { it.second }.map { it.first }))
            .put("install_time_permissions", JSONArray(installTime))
    }

    /** `cmd appops get NAME`: "CAMERA: allow; time=+1h2m ago", with "Uid mode: CAMERA: foreground" for the whole uid. */
    fun appOps(out: String): List<JSONObject> = out.lineSequence().mapNotNull { line ->
        val uid = line.trim().startsWith("Uid mode: ")
        val m = Regex("^([A-Z][A-Z0-9_]+): (allow|ignore|deny|default|foreground)\\b(?:; time=(\\S+) ago)?").find(line.trim().removePrefix("Uid mode: ")) ?: return@mapNotNull null
        JSONObject().put("op", m.groupValues[1]).put("mode", m.groupValues[2]).apply {
            if (uid) put("whole_uid", true)
            if (m.groupValues[3].isNotEmpty()) put("last_used", m.groupValues[3].removePrefix("+") + " ago")
        }
    }.toList()

    /** `pm list users`: "UserInfo{0:Owner:c13} running" */
    fun users(out: String): List<JSONObject> = Regex("UserInfo\\{(\\d+):(.*):([0-9a-fA-F]+)\\}(.*)").findAll(out).map {
        JSONObject().put("id", it.groupValues[1].toInt()).put("name", it.groupValues[2]).put("running", "running" in it.groupValues[4])
    }.toList()

    /** `ip -o addr show` */
    fun addresses(out: String): List<JSONObject> = out.lineSequence().mapNotNull { line ->
        val m = Regex("^\\d+:\\s+(\\S+)\\s+(inet6?)\\s+(\\S+)").find(line.trim()) ?: return@mapNotNull null
        if (m.groupValues[1] == "lo") null
        else JSONObject().put("interface", m.groupValues[1]).put("family", if (m.groupValues[2] == "inet") "ipv4" else "ipv6").put("address", m.groupValues[3])
    }.toList()

    /** "  key: value" lines such as `dumpsys battery`; numbers and booleans keep their type. */
    fun fields(out: String): JSONObject = JSONObject().apply {
        out.lineSequence().forEach { line ->
            val key = line.substringBefore(':', "").trim()
            val value = line.substringAfter(':', "").trim()
            if (key.isNotEmpty() && value.isNotEmpty()) put(key.lowercase().replace(Regex("[^a-z0-9]+"), "_").trim('_'), typed(value))
        }
    }

    /** `settings list NAMESPACE`: "name=value" */
    fun settings(out: String, filter: String?): JSONObject = JSONObject().apply {
        out.lineSequence().filter { '=' in it }.forEach { line ->
            val key = line.substringBefore('=')
            if (filter == null || key.contains(filter, true)) put(key, line.substringAfter('='))
        }
    }

    /** `df -k`: only the lines with six columns. */
    fun storage(out: String): List<JSONObject> = out.lineSequence().map { it.trim().split(Regex("\\s+")) }
        .filter { it.size >= 6 && it[1].toLongOrNull() != null }.map {
            JSONObject().put("mount", it.drop(5).joinToString(" ")).put("total_mb", it[1].toLong() / 1024)
                .put("used_mb", (it[2].toLongOrNull() ?: 0) / 1024).put("free_mb", (it[3].toLongOrNull() ?: 0) / 1024)
        }.distinctBy { it.getString("mount") }.toList()

    /** `ps -A -o PID,USER,RSS,NAME`, largest first. */
    fun processes(out: String, filter: String?): List<JSONObject> = out.lineSequence().map { it.trim().split(Regex("\\s+"), limit = 4) }
        .filter { it.size == 4 && it[0].toIntOrNull() != null && (filter == null || it[3].contains(filter, true)) }
        .sortedByDescending { it[2].toLongOrNull() ?: 0 }
        .map { JSONObject().put("pid", it[0].toInt()).put("user", it[1]).put("memory_mb", (it[2].toLongOrNull() ?: 0) / 1024).put("name", it[3]) }.toList()

    private fun String.indent() = indexOfFirst { !it.isWhitespace() }.coerceAtLeast(0)
    private fun typed(value: String): Any = when (value) { "true" -> true; "false" -> false; else -> value.toLongOrNull() ?: value }
}
