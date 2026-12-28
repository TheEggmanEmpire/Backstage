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

/** Opens, lists and closes per-app screens. Those opened here belong to the user: they stay after the task. */
class HiddenScreensTool(private val host: () -> HiddenScreenHost? = { DesktopHosts.hidden() }) : Tool {
    override val name = NAME
    override val description = "Manage the user's per-app screens: phone-sized screens that each run one app without covering the phone. " +
        "open starts an app on a new one, which stays open after the task for the user to watch, touch or pop out (up to " +
        "${HiddenScreenHost.MAX_SCREENS} in total); call it once per app to open several. close removes one, or all. list shows them. use makes one the screen you work on. Use it when " +
        "the user asks to open or close per-app screens. To work in an app yourself use launch_app instead: it goes to the screen where the app is open."
    override val schema = Schema.obj(
        "action" to Schema.enum("What to do", "open", "list", "use", "close"),
        "app" to Schema.str("open: app name or package"),
        "screen" to Schema.str("use, close: a screen's name from list (e.g. user-1); close also takes all"),
        required = listOf("action"),
    )
    // The user's screens can be managed from a task on any screen.
    override val targets = emptySet<TargetKind>()
    override val agentOnly = true
    override val mutating = true

    override suspend fun run(ctx: ToolContext, args: Args): ToolResult {
        val host = host() ?: return ToolResult.error("Per-app screens are unavailable in this build.")
        return when (args.string("action").lowercase()) {
            "list" -> ToolResult(withContext(Dispatchers.IO) { listing(host) })
            "open" -> open(ctx, host, args.string("app"))
            "use" -> {
                val exec = ctx.useAppScreen(args.string("screen"))
                    ?: return ToolResult.error("No such per-app screen. ${withContext(Dispatchers.IO) { listing(host) }}")
                ToolResult("Now working on ${exec.description}.\n\n" + Observe.fullListing(exec, exec.screen(), ctx))
            }
            "close" -> close(host, args.string("screen").trim())
            else -> throw ToolArgumentException("action must be open, list, use or close")
        }
    }

    private suspend fun open(ctx: ToolContext, host: HiddenScreenHost, query: String): ToolResult {
        val app = ctx.services.defaultFor(query)?.let { AppEntry(it.label, it.packageName) }
            ?: AppCatalog.match(ctx.services.installedApps(), query).firstOrNull()
            ?: return ToolResult.error("No installed app matches \"$query\". Use list_apps to see what is installed.")
        withContext(Dispatchers.IO) {
            host.hiddenScreens().firstOrNull { screen -> HiddenScreenHost.isUsers(screen.owner) && screen.tasks()?.any { it.packageName == app.packageName } == true }
        }?.let { return ToolResult("${app.label} is already open on per-app screen ${it.owner}. To work in it use launch_app.") }
        val opened = openForUser(host, app.packageName)
        return if (opened.problem == null) ToolResult("Opened ${app.label} on per-app screen ${opened.owner}. It stays open; the user can see it in the chat.")
        else ToolResult.error("${app.label} did not open: ${opened.problem}")
    }

    private suspend fun close(host: HiddenScreenHost, which: String): ToolResult = withContext(Dispatchers.IO) {
        val users = host.hiddenScreens().filter { HiddenScreenHost.isUsers(it.owner) }
        val chosen = if (which.equals("all", true)) users else users.filter { it.owner.equals(which, true) }
        if (chosen.isEmpty()) return@withContext ToolResult.error("No such per-app screen. ${listing(host)}")
        chosen.forEach { it.close() }
        val left = chosen.filterNot { it.removed }
        if (left.isEmpty()) ToolResult("Closed ${chosen.joinToString { it.owner }}.")
        else ToolResult.error("${left.joinToString { it.owner }} could not be removed yet. Backstage keeps trying.")
    }

    private fun listing(host: HiddenScreenHost): String {
        val users = host.hiddenScreens().filter { HiddenScreenHost.isUsers(it.owner) }
        return if (users.isEmpty()) "The user has no per-app screens open."
        else "The user's per-app screens:\n" + users.joinToString("\n") { "- ${it.owner}: ${appOn(it) ?: "no app"}" }
    }

    companion object {
        const val NAME = "app_screens"

        /** The app in front on [screen], or null. */
        internal fun appOn(screen: HiddenScreen): String? = taskOn(screen)?.name

        internal fun taskOn(screen: HiddenScreen): com.eggman.backstage.host.DesktopTask? = runCatching { screen.tasks() }.getOrNull()
            ?.let { tasks -> tasks.firstOrNull { it.focused || it.visible } ?: tasks.firstOrNull() }

        internal class Opened(val owner: String?, val problem: String?)

        /** Opens [packageName] on a new screen of the user. A screen without its app goes again. */
        internal suspend fun openForUser(host: HiddenScreenHost, packageName: String): Opened = withContext(Dispatchers.IO) {
            // Creating the display is not interrupted, so a cancelled request still knows which screen to remove.
            val screen = try {
                withContext(NonCancellable) { host.openUserScreen() }
            } catch (e: Exception) {
                return@withContext Opened(null, e.message ?: "The per-app screen did not open.")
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
