package moe.n4tsu.dextop

import android.app.Activity
import android.app.Application
import android.os.Bundle
import android.content.Intent
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.view.Display
import android.view.MotionEvent
import com.eggman.backstage.entry.EntryRouter
import com.eggman.backstage.host.DesktopHost
import com.eggman.backstage.ui.AgentScreenActivity
import com.eggman.backstage.shell.ShellMenu
import com.eggman.backstage.shell.ShellPage
import com.eggman.backstage.ui.settings.SettingsCatalog
import com.eggman.backstage.ui.settings.SettingsStores
import io.flutter.embedding.engine.FlutterEngine
import io.flutter.plugin.common.MethodChannel
import java.util.concurrent.Executors

/**
 * Native side of the Flutter pages (lib/backstage_shell.dart), one session per Flutter engine of Dextop's activities:
 * opens the start screen and the agent's pages in the same task without a transition, and tells the pages which of them
 * is asked for. Also forwards the touches on the start screen's live desktop.
 */
internal object BackstageShell {
    private const val TAG = "BackstageShell"
    const val CHANNEL = "com.eggman.backstage/shell"
    private const val ACTION_DOWN = 0
    private const val ACTION_MOVE = 1
    private const val ACTION_UP = 2
    /** The settings categories that may be opened by name; the same list as in lib/backstage_menu.dart. */
    private val SECTIONS = setOf("display", "auto", "mouse", "keyboard", "apps", "interaction", "status", "device", "about")
    private const val MAX_TITLE = 80

    private val main by lazy { Handler(Looper.getMainLooper()) }
    private val worker = Executors.newSingleThreadExecutor { task -> Thread(task, "Backstage-shell").apply { isDaemon = true } }
    private val sessions = HashMap<FlutterEngine, Session>()
    private class Session(val activity: Activity, val channel: MethodChannel) {
        var pendingPage: String? = null
        val lifecycle = object : Application.ActivityLifecycleCallbacks {
            override fun onActivityResumed(a: Activity) { if (a === activity) BackstageDesktopBridge.observeDisplay(a) }
            override fun onActivityPaused(a: Activity) = Unit
            override fun onActivityCreated(a: Activity, b: Bundle?) = Unit
            override fun onActivityStarted(a: Activity) = Unit
            override fun onActivityStopped(a: Activity) = Unit
            override fun onActivitySaveInstanceState(a: Activity, b: Bundle) = Unit
            override fun onActivityDestroyed(a: Activity) = Unit
        }
        val phoneUi: Boolean
            get() = runCatching { activity.display?.displayId == Display.DEFAULT_DISPLAY }.getOrDefault(false)
    }

    fun install() {
        BackstageShellHooks.externalDex = BackstageDesktopBridge::externalDesktop
        BackstageShellHooks.checkingDex = BackstageDesktopBridge::checkingDex
        BackstageShellHooks.launchExternal = { pkg, bounds, slot ->
            BackstageDesktopBridge.externalDesktop() && if (slot != null)
                BackstageDesktopBridge.launchPackageAt(pkg, slot) else BackstageDesktopBridge.launchPackage(pkg, bounds)
        }
        BackstageShellHooks.onIntent = ::onIntent
        BackstageShellHooks.onEngine = ::attach
        BackstageShellHooks.onEngineCleanup = ::detach
    }

    private fun attach(activity: Activity, engine: FlutterEngine) {
        BackstageDesktopBridge.observeDisplay(activity)
        detach(activity, engine)
        val channel = MethodChannel(engine.dartExecutor.binaryMessenger, CHANNEL)
        val session = Session(activity, channel)
        sessions[engine] = session
        activity.application.registerActivityLifecycleCallbacks(session.lifecycle)
        onIntent(activity, activity.intent)
        if (session.pendingPage == null && opensStartScreen(session)) openAgent(activity, null, null, false)
        channel.setMethodCallHandler { call, result ->
            runCatching {
                when (call.method) {
                    "moveApp" -> result.success(runCatching {
                        check(BackstageDesktopBridge.externalDesktop())
                        val monitor = checkNotNull(BackstageDesktopBridge.geometry()).displayId
                        val target = if (session.phoneUi) monitor else Display.DEFAULT_DISPLAY
                        val options = android.app.ActivityOptions.makeBasic().setLaunchDisplayId(target)
                        activity.startActivity(Intent(activity, MainActivity::class.java)
                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT),
                            options.toBundle())
                    }.isSuccess)
                    "takeShellPage" -> result.success(session.pendingPage.also { session.pendingPage = null })
                    "checkUpdates" -> {
                        val manual = call.argument<Boolean>("manual") == true
                        worker.execute {
                            val status = runCatching { com.eggman.backstage.update.AppUpdates.checkStatus(activity.applicationContext, manual) }
                            main.post { status.fold({ result.success(it) }, { result.error("backstage_update", it.message, null) }) }
                        }
                    }
                    "openUpdates" -> {
                        com.eggman.backstage.update.AppUpdates.open(activity)
                        result.success(true)
                    }
                    "openAgent" -> result.success(openAgent(activity,
                        call.argument<String>("screen"), call.argument<String>("group"), call.argument<Boolean>("tools") == true))
                    "menuEntries" -> {
                        val entries = menuEntries(call.argument<List<*>>("entries"))
                        if (entries.isNotEmpty()) ShellMenu.setDextop(activity.applicationContext, entries)
                        result.success(entries.isNotEmpty())
                    }
                    "settingsGroups" -> result.success(SettingsCatalog.groups(activity))
                    "searchSettings" -> result.success(SettingsCatalog.search(activity, call.argument<String>("query").orEmpty()))
                    "onboardingDone" -> result.success(SettingsStores.get(activity).onboardingDone)
                    "desktopStartPrerequisite", "openDesktopManager", "openDesktopManagerDownload",
                    "openDesktopOverlaySettings" -> {
                        if (BuildConfig.DISTRIBUTION_CHANNEL != "play" || !session.phoneUi) result.notImplemented()
                        else when (call.method) {
                            "desktopStartPrerequisite" -> result.success(PlayDesktopStart.prerequisite(activity, call.argument<Boolean>("requiresOverlay") == true))
                            "openDesktopManager" -> result.success(PlayDesktopStart.openManager(activity))
                            "openDesktopManagerDownload" -> result.success(PlayDesktopStart.openDownload(activity, call.argument<String>("manager")))
                            else -> result.success(PlayDesktopStart.openOverlaySettings(activity))
                        }
                    }
                    else -> result.notImplemented()
                }
            }.onFailure { error ->
                Log.w(TAG, "shell call ${call.method} failed", error)
                result.error("backstage_shell", error.message, null)
            }
        }
    }

    private fun menuEntries(list: List<*>?): List<ShellMenu.Entry> = list.orEmpty().mapNotNull { row ->
        val entry = row as? Map<*, *> ?: return@mapNotNull null
        val id = (entry["id"] as? String)?.takeIf { it in SECTIONS } ?: return@mapNotNull null
        val title = (entry["title"] as? String)?.trim()?.take(MAX_TITLE)?.takeIf { it.isNotEmpty() } ?: return@mapNotNull null
        ShellMenu.Entry(id, title)
    }.distinctBy { it.id }

    private fun detach(@Suppress("UNUSED_PARAMETER") activity: Activity, engine: FlutterEngine) {
        val session = sessions.remove(engine) ?: return
        session.activity.application.unregisterActivityLifecycleCallbacks(session.lifecycle)
        session.channel.setMethodCallHandler(null)
    }

    /** The app opened by its icon shows the start screen; a full-screen desktop, shown or asked for, needs this activity in front. */
    private fun opensStartScreen(session: Session): Boolean {
        val intent = session.activity.intent
        if (intent.action != null && intent.action != Intent.ACTION_MAIN) return false
        return BackstageDesktopBridge.externalDesktop() ||
            session.phoneUi && BackstageDesktopBridge.presentation() != DesktopHost.Presentation.FULL
    }

    /** Keep cold intents until Dart subscribes; acknowledge warm delivery before consuming it. */
    private fun onIntent(activity: Activity, intent: Intent) {
        val page = ShellPage.parse(intent.getStringExtra(ShellPage.EXTRA)) ?: return
        val session = sessions.values.firstOrNull { it.activity === activity && (it.phoneUi || BackstageDesktopBridge.externalDesktop()) } ?: return
        intent.removeExtra(ShellPage.EXTRA)
        val section = intent.getStringExtra(ShellPage.EXTRA_SECTION)?.takeIf { page == ShellPage.SETTINGS && it in SECTIONS }
        intent.removeExtra(ShellPage.EXTRA_SECTION)
        // The activity is exported: only this app may start the desktop with it.
        if (page == ShellPage.START_DEXTOP && intent.getStringExtra(EntryRouter.EXTRA_TRUST) != EntryRouter.trustToken) return
        val target = if (section == null) page.wireName else "${page.wireName}/$section"
        session.pendingPage = target
        session.channel.invokeMethod("selectPage", target, object : MethodChannel.Result {
            override fun success(result: Any?) {
                if (result == true && session.pendingPage == target) session.pendingPage = null
            }
            override fun error(code: String, message: String?, details: Any?) = Unit
            override fun notImplemented() = Unit
        })
    }

    /** The start screen or an agent page in the same task (shared affinity), no transition, never a second recents card. */
    private fun openAgent(activity: Activity, screen: String?, group: String?, tools: Boolean): Boolean = runCatching {
        activity.startActivity(
            Intent(activity, AgentScreenActivity::class.java)
                .putExtra(EntryRouter.EXTRA_TRUST, EntryRouter.trustToken)
                .putExtra(EntryRouter.EXTRA_SCREEN, screen?.takeIf { it in setOf("chat", "history", "schedules", "settings", "skills", "licenses") })
                .putExtra(EntryRouter.EXTRA_SETTINGS_GROUP, group).putExtra(EntryRouter.EXTRA_REVEAL_TOOLS, tools)
                .addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT or Intent.FLAG_ACTIVITY_NO_ANIMATION),
        )
        @Suppress("DEPRECATION")
        activity.overridePendingTransition(0, 0)
    }.onFailure { Log.w(TAG, "agent screen refused", it) }.isSuccess

    private var touchDownTime = 0L

    /** One touch on the live desktop, in desktop display pixels ([ACTION_DOWN]..cancel, the same codes as PlayerFit's). */
    fun playerTouch(action: Int, x: Float, y: Float): Boolean {
        val geometry = BackstageDesktopBridge.geometry() ?: return false
        val motion = when (action) {
            ACTION_DOWN -> MotionEvent.ACTION_DOWN.also { touchDownTime = SystemClock.uptimeMillis() }
            ACTION_MOVE -> MotionEvent.ACTION_MOVE
            ACTION_UP -> MotionEvent.ACTION_UP
            else -> MotionEvent.ACTION_CANCEL
        }
        val downTime = touchDownTime
        val px = x.coerceIn(0f, geometry.width - 1f)
        val py = y.coerceIn(0f, geometry.height - 1f)
        // One ordered lane with the agent's input: a stream never interleaves with another.
        BackstageDesktopBridge.inputExecutor.execute {
            runCatching { BackstageDesktopBridge.touch(geometry.displayId, downTime, SystemClock.uptimeMillis(), motion, px, py) }
                .onFailure { Log.w(TAG, "player touch failed", it) }
        }
        return true
    }
}
