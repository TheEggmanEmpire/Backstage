package com.eggman.backstage.ui.hidden

import android.content.Context
import com.eggman.backstage.agent.AgentScreens
import com.eggman.backstage.host.AppPopup
import com.eggman.backstage.host.AppPopupActions
import com.eggman.backstage.host.AppPopupFactory
import com.eggman.backstage.host.DesktopHosts
import com.eggman.backstage.host.HiddenScreen
import com.eggman.backstage.host.HiddenScreenHost
import com.eggman.backstage.host.hidden
import com.eggman.backstage.overlay.Overlay
import com.eggman.backstage.shell.ShellLifecycle
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Per-app screens shown in floating windows over other apps, one per screen. Main thread only, except [shown]. */
internal object HiddenScreenPopups {
    private class Window(val screen: HiddenScreen, val popup: AppPopup)

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val windows = linkedMapOf<String, Window>()
    private val _shown = MutableStateFlow<Set<String>>(emptySet())
    val shown: StateFlow<Set<String>> = _shown.asStateFlow()
    /** Screens shown in full screen inside the app. */
    val fullScreen: MutableSet<String> = java.util.concurrent.ConcurrentHashMap.newKeySet()

    /** Whether the user has [owner]'s screen in front in a window of its own. */
    fun watched(owner: String): Boolean = owner in shown.value || owner in fullScreen

    /**
     * Pops [owner]'s screen out. Without the permission to draw over apps its settings page opens instead, unless the
     * user did not ask for the window ([asked]).
     */
    fun show(context: Context, owner: String, bound: HiddenScreen? = null, asked: Boolean = true) {
        val app = context.applicationContext
        scope.launch {
            if (!Overlay.canDraw(app) && !withContext(Dispatchers.IO) { Overlay.grantPrivileged(app) }) {
                if (asked) runCatching { context.startActivity(Overlay.permissionIntent(app)) }
                return@launch
            }
            // Getting the permission takes a moment: the user may be back in the app by then.
            if (!asked && ShellLifecycle.visible.value) return@launch
            val factory = AppPopupFactory.current ?: return@launch
            val screen = bound ?: DesktopHosts.hidden()?.hiddenScreens()?.firstOrNull { it.owner == owner } ?: return@launch
            windows[owner]?.let { if (it.screen === screen) return@launch else windows.remove(owner)?.popup?.remove() }
            // The screen closed: only its own window goes, not one that has taken its place.
            val content = HiddenScreenView(app, owner, screen) { if (windows[owner]?.screen === screen) hide(owner) }
            runCatching { windows[owner] = Window(screen, factory.open(app, screen, content, Actions(app, screen), windows.size)) }
                .onFailure { android.util.Log.w("BackstageAppPopup", "Popup refused", it) }
            _shown.update { windows.keys.toSet() }
        }
    }

    fun hide(owner: String) {
        scope.launch {
            windows.remove(owner)?.popup?.remove()
            _shown.update { windows.keys.toSet() }
        }
    }

    private class Actions(private val context: Context, private val screen: HiddenScreen) : AppPopupActions {
        override val agentWorking get() = AgentScreens.working(screen.owner)
        override val mainAgentWorking get() = AgentScreens.agentAt(screen.owner) == HiddenScreenHost.MAIN_OWNER
        override fun background() = hide(screen.owner)
        // Started while the window is up: Android lets an app with a visible window open its own screens.
        override fun fullScreen() { if (AppScreenActivity.showFullScreen(context, screen.owner)) hide(screen.owner) }
        override fun openApp() { if (ShellLifecycle.openApp(context)) hide(screen.owner) }
        override fun close() = AppScreens.close(screen)
    }
}
