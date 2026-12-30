package com.eggman.backstage.tools

import com.eggman.backstage.BuildConfig.PLAY_DISTRIBUTION
import com.eggman.backstage.exec.TargetKind
import com.eggman.backstage.init.Backstage
import com.eggman.backstage.privileged.Privileged
import com.eggman.backstage.privileged.ShellResult
import org.json.JSONArray
import org.json.JSONObject

/** Android system state and changes as structured data, through the shell user. */
object SystemTools {
    fun all(): List<Tool> = listOf(SystemInfoTool(), SystemChangeTool())

    internal fun available(): Boolean = !PLAY_DISTRIBUTION && runCatching { Privileged.available() }.getOrDefault(false)
    internal suspend fun shell(command: String): ShellResult = Privileged.exec("sh", "-c", command, timeoutMs = 60_000)

    private val PACKAGE = Regex("[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z0-9_]+)+")
    internal fun packageName(args: Args): String = args.string("package").trim().also {
        if (!PACKAGE.matches(it) || it.length > 200) throw ToolArgumentException("'package' must be a package name such as com.example.app (list_apps shows them)")
    }
    internal fun user(args: Args): Int = (args.optInt("user") ?: 0).also { if (it !in 0..999) throw ToolArgumentException("'user' must be an Android user id (0 = the main user)") }
}

/** Reads one topic and returns it as JSON. Every command is fixed; arguments are checked names or numbers. */
class SystemInfoTool(
    private val exec: suspend (String) -> ShellResult = SystemTools::shell,
    private val available: () -> Boolean = SystemTools::available,
) : Tool {
    override val name = "system_info"
    override val description = "Read Android system state as JSON, without changing anything and without a question. Topics: packages (all apps with version, uid; filter, kind), " +
        "package (one app: version, installer, permissions granted and denied, enabled or stopped), app_ops (one app's special access and when it was last used), users, " +
        "network (addresses, routes, Wi-Fi, private DNS), battery, storage, processes (by memory; filter), settings (namespace system, secure or global; filter)."
    override val schema = Schema.obj(
        "topic" to Schema.enum("What to read", *TOPICS),
        "package" to Schema.str("Package name, for package and app_ops"),
        "filter" to Schema.str("Only names containing this text, for packages, processes and settings"),
        "kind" to Schema.enum("For packages: all (default), user (installed by the user), system, disabled", "all", "user", "system", "disabled"),
        "namespace" to Schema.enum("For settings", "system", "secure", "global"),
        "user" to Schema.int("Android user id (default 0, the main user)"),
        required = listOf("topic"),
    )
    override val targets = emptySet<TargetKind>()
    override val guarded = true
    override val offered get() = available()

    override suspend fun run(ctx: ToolContext, args: Args): ToolResult {
        val user = SystemTools.user(args)
        val filter = args.optString("filter")?.trim()?.ifEmpty { null }
        val data = JSONObject()
        when (val topic = args.string("topic")) {
            "packages" -> {
                val kind = when (args.optString("kind") ?: "all") { "all" -> ""; "user" -> " -3"; "system" -> " -s"; "disabled" -> " -d"
                    else -> throw ToolArgumentException("'kind' must be all, user, system or disabled") }
                put(data, "packages", SystemReports.packages(read("pm list packages -f -U --show-versioncode$kind --user $user"))
                    .filter { filter == null || it.getString("package").contains(filter, true) }.sortedBy { it.getString("package") })
            }
            "package" -> {
                val name = SystemTools.packageName(args)
                return result(SystemReports.packageDetails(read("dumpsys package $name"), name, user)
                    ?: return ToolResult.error("$name is not installed. list_apps or topic packages shows the installed apps."))
            }
            "app_ops" -> SystemTools.packageName(args).let { put(data.put("package", it), "app_ops", SystemReports.appOps(read("cmd appops get --user $user $it"))) }
            "users" -> put(data, "users", SystemReports.users(read("pm list users")))
            "network" -> {
                put(data, "addresses", SystemReports.addresses(read("ip -o addr show")))
                data.put("routes", JSONArray(optional("ip route show table all | grep '^default'").lines().map { it.trim() }.filter { it.isNotEmpty() }.distinct().take(10)))
                data.put("wifi", optional("cmd wifi status").trim().take(1_500))
                data.put("private_dns", optional("settings get global private_dns_mode").trim())
            }
            "battery" -> data.put("battery", SystemReports.fields(read("dumpsys battery")))
            "storage" -> put(data, "storage", SystemReports.storage(optional("df -k /data /storage/emulated/0 /storage/* 2>/dev/null")))
            "processes" -> put(data, "processes", SystemReports.processes(read("ps -A -o PID,USER,RSS,NAME"), filter))
            "settings" -> {
                val space = args.optString("namespace") ?: "system"
                if (space !in setOf("system", "secure", "global")) throw ToolArgumentException("'namespace' must be system, secure or global")
                data.put("namespace", space).put("settings", SystemReports.settings(read("settings --user $user list $space"), filter))
            }
            else -> throw ToolArgumentException("Unknown topic '$topic'. Use one of: ${TOPICS.joinToString()}")
        }
        return result(data)
    }

    private fun result(data: JSONObject): ToolResult {
        val text = data.toString()
        return if (text.length <= MAX_TEXT) ToolResult(text, data = data)
        else ToolResult(text.take(MAX_TEXT) + "\n[cut after $MAX_TEXT of ${text.length} characters: narrow it down with filter or kind]")
    }

    private fun put(data: JSONObject, key: String, items: List<JSONObject>) {
        data.put("count", items.size).put(key, JSONArray(items.take(MAX_ITEMS)))
        if (items.size > MAX_ITEMS) data.put("note", "Only the first $MAX_ITEMS are listed: use filter")
    }

    private suspend fun read(command: String): String = exec(command).let {
        if (!it.ok) throw ToolFailure("Android refused this: ${it.err.ifBlank { it.out }.trim().take(300)}")
        it.out
    }

    private suspend fun optional(command: String): String = exec(command).out

    companion object {
        val TOPICS = arrayOf("packages", "package", "app_ops", "users", "network", "battery", "storage", "processes", "settings")
        private const val MAX_ITEMS = 300
        private const val MAX_TEXT = 30_000
    }
}

/** One change per call, built from checked arguments, asked for in plain words. The ADB "Auto" switch covers all but the lasting loss of data. */
class SystemChangeTool(
    private val exec: suspend (String) -> ShellResult = SystemTools::shell,
    private val available: () -> Boolean = SystemTools::available,
    private val autoApprove: () -> Boolean = { Backstage.environment.settings.adbAutoApprove },
    private val ownPackages: () -> Set<String> = { Backstage.environment.ownPackages() },
) : Tool {
    override val name = "system_change"
    override val description = "Make one Android system change the user asked for: grant_permission, revoke_permission (package, permission), set_app_op (package, op, mode), " +
        "enable_app, disable_app, force_stop_app, clear_app_data (package), wifi, mobile_data, bluetooth, airplane_mode (state on or off), put_setting, delete_setting (namespace, key, value). " +
        "Asks the user unless ADB Auto is on; clearing an app's data always asks. Prefer this to adb_command for these changes. Read the state with system_info first."
    override val schema = Schema.obj(
        "action" to Schema.enum("The change", *ACTIONS),
        "package" to Schema.str("Package name, for app actions"),
        "permission" to Schema.str("Permission, e.g. android.permission.CAMERA"),
        "op" to Schema.str("App op, e.g. RUN_ANY_IN_BACKGROUND"),
        "mode" to Schema.enum("App op mode", "allow", "ignore", "deny", "default", "foreground"),
        "state" to Schema.enum("For wifi, mobile_data, bluetooth, airplane_mode", "on", "off"),
        "namespace" to Schema.enum("For settings", "system", "secure", "global"),
        "key" to Schema.str("Setting name"),
        "value" to Schema.str("Setting value (at most 500 characters)"),
        "user" to Schema.int("Android user id (default 0, the main user)"),
        required = listOf("action"),
    )
    override val targets = emptySet<TargetKind>()
    override val mutating = true
    override val guarded = true
    override val offered get() = available()

    internal data class Change(val question: String, val command: String, val losesData: Boolean = false)

    internal fun change(args: Args): Change {
        val user = SystemTools.user(args)
        fun app(): String = SystemTools.packageName(args).also {
            if (it in ownPackages()) throw ToolArgumentException("Backstage does not change its own app this way. The user can do it in Android's settings.")
        }
        fun name(key: String, pattern: Regex): String = args.string(key).trim().also {
            if (!pattern.matches(it) || it.length > 200) throw ToolArgumentException("'$key' is not a valid name")
        }
        fun state(): Boolean = when (args.string("state")) { "on" -> true; "off" -> false; else -> throw ToolArgumentException("'state' must be on or off") }
        fun word(on: Boolean) = if (on) "on" else "off"
        fun svc(on: Boolean) = if (on) "enable" else "disable"
        // The question names every user but the main one, whom the user expects.
        val whom = if (user == 0) "" else " for the Android user $user (not the main user)"
        val dotted = Regex("[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z0-9_]+)+")
        return when (val action = args.string("action")) {
            "grant_permission" -> { val a = app(); val p = name("permission", dotted); Change("Grant $p to $a$whom?", "pm grant --user $user $a $p") }
            "revoke_permission" -> { val a = app(); val p = name("permission", dotted); Change("Take $p away from $a$whom?", "pm revoke --user $user $a $p") }
            "set_app_op" -> {
                val a = app(); val op = name("op", Regex("[A-Za-z][A-Za-z0-9_:.]*"))
                val mode = args.string("mode").also { if (it !in MODES) throw ToolArgumentException("'mode' must be one of ${MODES.joinToString()}") }
                Change("Set the app op $op of $a to “$mode”$whom?", "cmd appops set --user $user $a $op $mode")
            }
            "enable_app" -> app().let { Change("Enable the app $it$whom?", "pm enable --user $user $it") }
            "disable_app" -> app().let { Change("Disable the app $it$whom? It cannot run or be opened until it is enabled again.", "pm disable-user --user $user $it") }
            "force_stop_app" -> app().let { Change("Force stop $it$whom? Unsaved work in it is lost.", "am force-stop --user $user $it") }
            "clear_app_data" -> app().let { Change("Delete ALL data of $it (accounts, files, settings)$whom? This cannot be undone.", "pm clear --user $user $it", losesData = true) }
            "wifi" -> state().let { Change("Turn Wi-Fi ${word(it)}?", "svc wifi ${svc(it)}") }
            "mobile_data" -> state().let { Change("Turn mobile data ${word(it)}?", "svc data ${svc(it)}") }
            "bluetooth" -> state().let { Change("Turn Bluetooth ${word(it)}?", "svc bluetooth ${svc(it)}") }
            "airplane_mode" -> state().let { Change("Turn airplane mode ${word(it)}?", "cmd connectivity airplane-mode ${svc(it)}") }
            "put_setting", "delete_setting" -> {
                val space = args.string("namespace").also { if (it !in setOf("system", "secure", "global")) throw ToolArgumentException("'namespace' must be system, secure or global") }
                val key = name("key", Regex("[A-Za-z0-9_][A-Za-z0-9_.:-]*"))
                if (action == "delete_setting") Change("Delete the $space setting $key$whom?", "settings --user $user delete $space $key")
                else {
                    val value = args.string("value")
                    if (value.length > 500 || value.any { it.isISOControl() }) throw ToolArgumentException("'value' must be at most 500 characters on one line")
                    Change("Set the $space setting $key to “$value”$whom?", "settings --user $user put $space $key '" + value.replace("'", "'\\''") + "'")
                }
            }
            else -> throw ToolArgumentException("Unknown action '$action'. Use one of: ${ACTIONS.joinToString()}")
        }.also { AdbCommand.refuseAccessibilitySettingsWrite(it.command) }
    }

    override suspend fun run(ctx: ToolContext, args: Args): ToolResult {
        val change = change(args)
        if (!available()) return ToolResult.error("System changes need Shizuku, Stellar or wireless debugging. Ask the user to start it.")
        ctx.approveOrRefuse(change.question) { !change.losesData && autoApprove() }?.let { return it }
        val result = exec(change.command)
        val said = (result.err.ifBlank { result.out }).trim().take(1_000)
        // Several of Android's commands report a failure in their text and still exit with 0.
        val failed = !result.ok || Regex("^(Error|Failure|Failed|Exception|Unknown|Security exception)\\b", RegexOption.MULTILINE).containsMatchIn(said)
        return if (failed) ToolResult.error("Android refused: ${said.ifEmpty { "exit code ${result.code}" }}")
        else ToolResult("Done." + if (said.isEmpty()) "" else " Android says: $said")
    }

    companion object {
        val ACTIONS = arrayOf("grant_permission", "revoke_permission", "set_app_op", "enable_app", "disable_app", "force_stop_app", "clear_app_data",
            "wifi", "mobile_data", "bluetooth", "airplane_mode", "put_setting", "delete_setting")
        private val MODES = listOf("allow", "ignore", "deny", "default", "foreground")
    }
}
