package com.eggman.backstage.ui.hidden

import android.content.Context
import android.view.View
import androidx.core.graphics.drawable.toBitmap
import com.eggman.backstage.agent.AgentScreens
import com.eggman.backstage.agent.SessionStop
import com.eggman.backstage.entry.AgentAccess
import com.eggman.backstage.entry.SurfaceScope
import com.eggman.backstage.host.AppScreenSize
import com.eggman.backstage.host.DesktopHosts
import com.eggman.backstage.host.DeviceScreens
import com.eggman.backstage.host.HiddenScreen
import com.eggman.backstage.host.hidden
import com.eggman.backstage.tools.HiddenScreensTool
import com.eggman.backstage.ui.settings.SettingsStores
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/** The user's side of the per-app screens, shared by the chat, Home and the floating windows. */
object AppScreens {
    /** One screen as Home lists it. [id] names this very screen: one that replaces it under the same owner has another. */
    class Info(val id: String, val title: String, val width: Int, val height: Int, val poppedOut: Boolean, val agentWorking: Boolean,
        val packageName: String?)

    /** What the last "open an app" is doing: the app being opened, or why it did not open. */
    data class Opening(val app: String? = null, val failure: String? = null)

    private val _opening = MutableStateFlow(Opening())
    val opening: StateFlow<Opening> = _opening.asStateFlow()

    /** One size to choose for new screens. [width] and [height] are pixels of the phone's own screens, dp otherwise, 0 when they vary. */
    class SizeChoice(val size: AppScreenSize, val detail: String, val width: Int, val height: Int)

    /** The sizes this phone offers, a foldable's own screens included. */
    fun sizes(context: Context): List<SizeChoice> {
        val own = DeviceScreens.choices(context)
        val settings = SettingsStores.get(context)
        return AppScreenSize.entries.mapNotNull { size ->
            when (size) {
                AppScreenSize.PHONE -> SizeChoice(size, "The screen in use when the app opens", 0, 0)
                AppScreenSize.INNER_SCREEN, AppScreenSize.MIDDLE_SCREEN, AppScreenSize.OUTER_SCREEN ->
                    own[size]?.let { SizeChoice(size, "${it.width} × ${it.height}", it.width, it.height) }
                AppScreenSize.CUSTOM -> SizeChoice(size, "${settings.appScreenWidthDp} × ${settings.appScreenHeightDp} dp", settings.appScreenWidthDp, settings.appScreenHeightDp)
                else -> SizeChoice(size, "${size.widthDp} × ${size.heightDp} dp", size.widthDp, size.heightDp)
            }
        }
    }

    fun size(context: Context): AppScreenSize = SettingsStores.get(context).appScreenSize
    fun setSize(context: Context, name: String?): Boolean {
        SettingsStores.get(context).appScreenSize = AppScreenSize.entries.firstOrNull { it.name == name } ?: return false
        return true
    }

    /** Asks the system for each screen's app: never on the main thread. */
    internal fun cards(): List<HiddenScreenCard> =
        DesktopHosts.hidden()?.hiddenScreens().orEmpty().filter { HiddenScreensPaneRules.listed(it.owner) }.map { screen ->
            val task = HiddenScreensTool.taskOn(screen)
            HiddenScreenCard(screen.owner, task?.name, screen.width, screen.height, screen, AgentScreens.working(screen.owner), task?.packageName)
        }

    /** Whether Home shows its per-app tab: the user works with these screens, whatever the agent's chip says. */
    @Volatile var onHome = false

    fun list(): List<Info> {
        val popped = HiddenScreenPopups.shown.value
        return cards().map { Info(it.screen?.let(::id) ?: it.owner, it.title, it.width, it.height, it.owner in popped, it.agentWorking, it.packageName) }
    }

    /** The icon of [packageName] as a PNG, or null. Never on the main thread. */
    fun icon(context: Context, packageName: String): ByteArray? = runCatching {
        java.io.ByteArrayOutputStream().also { out ->
            context.packageManager.getApplicationIcon(packageName).toBitmap(ICON_PX, ICON_PX)
                .compress(android.graphics.Bitmap.CompressFormat.PNG, 100, out)
        }.toByteArray()
    }.getOrNull()

    private const val ICON_PX = 96

    /** Why no further screen can be opened, or null. */
    fun problem(): String? {
        val host = DesktopHosts.hidden() ?: return "Per-app screens are unavailable in this build."
        return runCatching { host.hiddenScreenProblem() }.getOrNull()
    }

    fun canAdd(problem: String?): Boolean =
        opening.value.app == null && HiddenScreensPaneRules.canAdd(DesktopHosts.hidden()?.hiddenScreens()?.size ?: 0, problem)

    private fun id(screen: HiddenScreen) = "${screen.owner}#${System.identityHashCode(screen)}"
    private fun find(id: String): HiddenScreen? = DesktopHosts.hidden()?.hiddenScreens()?.firstOrNull { id(it) == id }

    /** The live, touchable picture of a listed screen; black once that screen is gone. */
    fun view(context: Context, id: String): View = find(id)?.let { HiddenScreenView(context, it.owner, it) }
        ?: View(context).apply { setBackgroundColor(android.graphics.Color.BLACK) }

    internal fun owners(): List<String> =
        DesktopHosts.hidden()?.hiddenScreens().orEmpty().filter { it.open && HiddenScreensPaneRules.listed(it.owner) }.map { it.owner }
    internal fun shown(): Set<String> = HiddenScreenPopups.shown.value + HiddenScreenPopups.fullScreen

    /** Leaving the app: never opens a settings page over what the user went to. */
    internal fun popInByItself(owner: String) = HiddenScreenPopups.hide(owner)
    internal fun popOutByItself(context: Context, owner: String) = HiddenScreenPopups.show(context, owner, asked = false)
    fun popOut(context: Context, id: String) { find(id)?.let { HiddenScreenPopups.show(context, it.owner, it) } }
    fun popIn(id: String) { find(id)?.let { HiddenScreenPopups.hide(it.owner) } }
    fun fullScreen(context: Context, id: String): Boolean = find(id)?.let { AppScreenActivity.showFullScreen(context, it.owner) } == true
    fun pick(context: Context): Boolean = AppScreenActivity.pickApp(context)

    /** Opens [packageName] on a screen of its own; [opening] tells how it goes. */
    internal fun open(label: String, packageName: String) {
        val host = DesktopHosts.hidden() ?: return
        _opening.value = Opening(app = label)
        SurfaceScope.launch {
            val problem = try {
                HiddenScreensTool.openForUser(host, packageName).problem
            } catch (e: Exception) {
                e.message ?: "The app did not open."
            }
            _opening.value = Opening(failure = problem?.let { "$label: $it" })
        }
    }

    fun close(id: String) { find(id)?.let(::close) }

    /** Closes [screen] with its app. A screen that is gone already leaves nothing to stop or close. */
    internal fun close(screen: HiddenScreen) {
        if (!screen.open) return
        HiddenScreenPopups.hide(screen.owner)
        // Without its screen the agent would open a new one: closing it also stops the task there.
        if (AgentScreens.working(screen.owner)) SessionStop.stopAgent(AgentAccess.controller())
        SurfaceScope.launch(Dispatchers.IO) { runCatching { screen.close() } }
    }
}
