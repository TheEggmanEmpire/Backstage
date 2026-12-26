package com.eggman.backstage.tools

import com.eggman.backstage.exec.AppCatalog
import com.eggman.backstage.exec.AppEntry
import com.eggman.backstage.exec.TargetKind
import com.eggman.backstage.host.DesktopHosts
import com.eggman.backstage.host.HiddenLaunch
import com.eggman.backstage.host.HiddenScreen
import com.eggman.backstage.host.HiddenScreenHost
import com.eggman.backstage.host.hidden
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

/** Opens, lists and closes hidden screens. Those opened here belong to the user: they stay after the task. */
class HiddenScreensTool(private val host: () -> HiddenScreenHost? = { DesktopHosts.hidden() }) : Tool {
    override val name = NAME
    override val description = "Manage the user's hidden screens: phone-sized screens that each run one app without covering the phone. " +
        "open starts an app on a new one, which stays open after the task for the user to watch, touch or pop out (up to " +
        "${HiddenScreenHost.MAX_SCREENS} in total); call it once per app to open several. close removes one, or all. list shows them. Use it when " +
        "the user asks to open or close hidden screens. To work in an app yourself use launch_app instead."
    override val schema = Schema.obj(
        "action" to Schema.enum("What to do", "open", "list", "close"),
        "app" to Schema.str("open: app name or package"),
        "screen" to Schema.str("close: a screen's name from list (e.g. user-1), or all"),
        required = listOf("action"),
    )
    // The user's screens can be managed from a task on any screen.
    override val targets = emptySet<TargetKind>()
    override val agentOnly = true
    override val mutating = true

    override suspend fun run(ctx: ToolContext, args: Args): ToolResult {
        val host = host() ?: return ToolResult.error("Hidden screens are unavailable in this build.")
        return when (args.string("action").lowercase()) {
            "list" -> ToolResult(withContext(Dispatchers.IO) { listing(host) })
            "open" -> open(ctx, host, args.string("app"))
            "close" -> close(host, args.string("screen").trim())
            else -> throw ToolArgumentException("action must be open, list or close")
        }
    }

    private suspend fun open(ctx: ToolContext, host: HiddenScreenHost, query: String): ToolResult {
        val app = ctx.services.defaultFor(query)?.let { AppEntry(it.label, it.packageName) }
            ?: AppCatalog.match(ctx.services.installedApps(), query).firstOrNull()
            ?: return ToolResult.error("No installed app matches \"$query\". Use list_apps to see what is installed.")
        val opened = openForUser(host, app.packageName)
        return if (opened.problem == null) ToolResult("Opened ${app.label} on hidden screen ${opened.owner}. It stays open; the user can see it in the chat.")
        else ToolResult.error("${app.label} did not open: ${opened.problem}")
    }

    private suspend fun close(host: HiddenScreenHost, which: String): ToolResult = withContext(Dispatchers.IO) {
        val users = host.hiddenScreens().filter { HiddenScreenHost.isUsers(it.owner) }
        val chosen = if (which.equals("all", true)) users else users.filter { it.owner.equals(which, true) }
        if (chosen.isEmpty()) return@withContext ToolResult.error("No such hidden screen. ${listing(host)}")
        chosen.forEach { it.close() }
        val left = chosen.filterNot { it.removed }
        if (left.isEmpty()) ToolResult("Closed ${chosen.joinToString { it.owner }}.")
        else ToolResult.error("${left.joinToString { it.owner }} could not be removed yet. Backstage keeps trying.")
    }

    private fun listing(host: HiddenScreenHost): String {
        val users = host.hiddenScreens().filter { HiddenScreenHost.isUsers(it.owner) }
        return if (users.isEmpty()) "The user has no hidden screens open."
        else "The user's hidden screens:\n" + users.joinToString("\n") { "- ${it.owner}: ${appOn(it) ?: "no app"}" }
    }

    companion object {
        const val NAME = "hidden_screens"

        /** The app in front on [screen], or null. */
        internal fun appOn(screen: HiddenScreen): String? = runCatching { screen.tasks() }.getOrNull()
            ?.let { tasks -> tasks.firstOrNull { it.focused || it.visible } ?: tasks.firstOrNull() }?.name

        internal class Opened(val owner: String?, val problem: String?)

        /** Opens [packageName] on a new screen of the user. A screen without its app goes again. */
        internal suspend fun openForUser(host: HiddenScreenHost, packageName: String): Opened = withContext(Dispatchers.IO) {
            // Creating the display is not interrupted, so a cancelled request still knows which screen to remove.
            val screen = try {
                withContext(NonCancellable) { host.openUserScreen() }
            } catch (e: Exception) {
                return@withContext Opened(null, e.message ?: "The hidden screen did not open.")
            }
            var done = false
            try {
                ensureActive()
                done = HiddenLaunch.run { screen.launchPackage(packageName) }
                Opened(screen.owner, if (done) null else screen.launchProblem ?: "The app did not open.")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Opened(screen.owner, e.message ?: "The app did not open.")
            } finally {
                if (!done) withContext(NonCancellable) { screen.close() }
            }
        }
    }
}
