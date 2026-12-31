package com.eggman.backstage.ui

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.lifecycle.compose.LifecycleResumeEffect
import com.eggman.backstage.agent.api.Source
import com.eggman.backstage.entry.AgentAccess
import com.eggman.backstage.entry.EntryRouter
import com.eggman.backstage.entry.EntryRouter.Screen
import com.eggman.backstage.entry.SurfaceScope
import com.eggman.backstage.notify.TaskNotifier
import com.eggman.backstage.overlay.Overlay
import com.eggman.backstage.shell.ShellMenu
import com.eggman.backstage.shell.ShellPage
import com.eggman.backstage.ui.chat.ChatScreen
import com.eggman.backstage.ui.desktop.DesktopScreen
import com.eggman.backstage.ui.history.HistoryScreen
import com.eggman.backstage.ui.licenses.LicensesScreen
import com.eggman.backstage.ui.onboarding.SetupScreen
import com.eggman.backstage.ui.schedule.ScheduleScreen
import com.eggman.backstage.ui.settings.SettingsGroup
import com.eggman.backstage.ui.settings.SettingsScreen
import com.eggman.backstage.ui.theme.BackstageTheme
import com.eggman.backstage.ui.theme.MatchSystemBars
import com.eggman.backstage.ui.theme.fillScreen
import com.eggman.backstage.voice.WakeWord
import kotlinx.coroutines.launch

/**
 * The start screen of Backstage: the chat with the live desktop and the per-app screens above it, and the agent's own
 * pages. Also opened by the backstage://agent deep link, ASSIST, the share target, PROCESS_TEXT, notifications, widgets
 * and the bubble; external intents only ever prefill the UI. The launcher icon reaches it through Dextop's activity,
 * which stays below it in the task and shows Linux, Settings and the desktop options.
 */
class AgentScreenActivity : ComponentActivity() {
    private val vm: AgentViewModel by viewModels()

    private val micPermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        vm.onMicPermission(granted)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        fillScreen()
        if (!vm.settings.onboardingDone) vm.screen.value = Screen.SETUP
        if (savedInstanceState == null) route(intent)
        // Android may kill the app while Install unknown apps Settings is in front. Restore the settings page (Compose
        // saves its pending action), so returning can re-check approval and continue.
        SettingsGroup.parse(savedInstanceState?.getString(SAVED_SETTINGS))?.let {
            vm.settingsGroup.value = it
            vm.screen.value = Screen.SETTINGS
        }
        setContent { BackstageTheme { MatchSystemBars(); AppRoot(vm) } }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        if (vm.screen.value == Screen.SETTINGS) outState.putString(SAVED_SETTINGS, vm.settingsGroup.value.name)
        super.onSaveInstanceState(outState)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        route(intent)
    }

    override fun onResume() {
        super.onResume()
        TaskNotifier.appVisible = true
        // Foreground = allowed to (re)start the microphone service and the bubble.
        WakeWord.refresh(this)
        Overlay.refresh(this)
        // Refresh the last task's readiness banner because the lock state may differ.
        refreshReadiness()
    }

    override fun onPause() {
        TaskNotifier.appVisible = false
        super.onPause()
    }

    private fun route(intent: Intent?) {
        if (intent == null) return
        val extras = com.eggman.backstage.automation.SafeExtras.read(
            com.eggman.backstage.automation.SafeExtras.of(intent), listOf(Intent.EXTRA_TEXT, Intent.EXTRA_SUBJECT,
                Intent.EXTRA_PROCESS_TEXT, EntryRouter.EXTRA_VOICE, EntryRouter.EXTRA_SCREEN, EntryRouter.EXTRA_TRUST,
                EntryRouter.EXTRA_SETTINGS_GROUP, EntryRouter.EXTRA_REVEAL_TOOLS))
        val action = EntryRouter.route(
            EntryRouter.Incoming(
                action = intent.action,
                dataUri = intent.dataString,
                type = intent.type,
                sendText = extras[Intent.EXTRA_TEXT] as? String,
                sendSubject = extras[Intent.EXTRA_SUBJECT] as? String,
                processText = extras[Intent.EXTRA_PROCESS_TEXT] as? String,
                streams = com.eggman.backstage.files.SharedFiles.streams(intent),
                ownPackage = packageName,
                voiceExtra = (extras[EntryRouter.EXTRA_VOICE] as? Boolean ?: false),
                screenExtra = extras[EntryRouter.EXTRA_SCREEN] as? String,
                // Only our own components (which carry the per-process token) may arm the microphone or open screens:
                // an exported activity cannot trust a plain MAIN intent from another app.
                internal = (intent.action == null || intent.action == Intent.ACTION_MAIN) &&
                    (extras[EntryRouter.EXTRA_TRUST] as? String) == EntryRouter.trustToken,
            ),
        )
        val source = when (intent.action) {
            Intent.ACTION_ASSIST, Intent.ACTION_VOICE_COMMAND -> Source.ASSIST
            Intent.ACTION_SEND, Intent.ACTION_SEND_MULTIPLE, Intent.ACTION_PROCESS_TEXT -> Source.SHARE
            else -> if ((extras[EntryRouter.EXTRA_VOICE] as? Boolean ?: false)) Source.TILE else null
        }
        if ((action == EntryRouter.Action.Voice || action == EntryRouter.Action.VoiceDraft) && checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            // Remember the entry (voice draft or our own auto-submitting tile); the permission callback starts listening.
            vm.awaitMicPermission(action, source)
            micPermission.launch(Manifest.permission.RECORD_AUDIO)
            return
        }
        val own = (extras[EntryRouter.EXTRA_TRUST] as? String) == EntryRouter.trustToken
        if (action == EntryRouter.Action.Open(Screen.SETTINGS)) {
            val group = SettingsGroup.parse(extras[EntryRouter.EXTRA_SETTINGS_GROUP] as? String).takeIf { own }
            if (group == null) {
                // The list of all settings is the app's Settings page.
                if (vm.settings.onboardingDone) openPage(this, ShellPage.SETTINGS)
                return
            }
            vm.settingsGroup.value = group
            vm.revealMcpTools.value = extras[EntryRouter.EXTRA_REVEAL_TOOLS] == true
        }
        // The menu's Home opens the chat, not the settings page this activity showed before.
        if (own && action == EntryRouter.Action.None && vm.screen.value in settingsScreens) vm.screen.value = Screen.CHAT
        vm.handle(action, source)
    }
}

private const val SAVED_SETTINGS = "backstage_settings_group"

/** Pages that belong to the Settings destination. */
private val settingsScreens = setOf(Screen.SETTINGS, Screen.SKILLS, Screen.LICENSES)

/** Kept so prototype code that references `ui.MainActivity` keeps compiling (the core's notification). */
typealias MainActivity = AgentScreenActivity

/**
 * Opens a page of the Flutter side in the same task, no transition. The page's name survives cold starts and reordered
 * warm activities. [section]: the category of Dextop's settings to show, with [ShellPage.SETTINGS].
 */
internal fun openPage(activity: android.app.Activity, page: ShellPage, section: String? = null) {
    val intent = (com.eggman.backstage.notify.SessionNotification.pagesIntent(activity) ?: return)
        .setFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT or Intent.FLAG_ACTIVITY_NO_ANIMATION)
        .putExtra(ShellPage.EXTRA, page.wireName)
        .apply { if (section != null) putExtra(ShellPage.EXTRA_SECTION, section) }
        .putExtra(EntryRouter.EXTRA_TRUST, EntryRouter.trustToken)
    runCatching {
        activity.startActivity(intent)
        @Suppress("DEPRECATION")
        activity.overridePendingTransition(0, 0)
    }
}

@Composable
private fun AppRoot(vm: AgentViewModel) {
    val screen by vm.screen.collectAsState()
    val settingsGroup by vm.settingsGroup.collectAsState()
    val revealMcpTools by vm.revealMcpTools.collectAsState()
    val snack by vm.snackbar.collectAsState()
    val host = remember { SnackbarHostState() }
    LaunchedEffect(snack) {
        snack?.let { host.showSnackbar(it); vm.snackbar.value = null }
    }
    val activity = androidx.activity.compose.LocalActivity.current
    if (activity != null && screen != Screen.SETUP && vm.settings.onboardingDone) {
        LifecycleResumeEffect(activity) {
            com.eggman.backstage.shell.ShellLifecycle.onMainScreenShown(activity)
            onPauseOrDispose {}
        }
    }
    val menuState = rememberMenuState()
    val paneOpen = LocalConfiguration.current.screenWidthDp >= ShellMenu.PANE_MIN_WIDTH && menuState.isOpen(ShellMenu.KEY_PANE_OPEN)
    var setupFromSettings by rememberSaveable { mutableStateOf(false) }
    // Beside the open menu there is no list of settings to go back to: the menu is that list.
    val backToSettings = { if (paneOpen) vm.screen.value = Screen.CHAT else activity?.let { openPage(it, ShellPage.SETTINGS) } ?: Unit }
    val back: () -> Unit = {
        when (screen) {
            // The start screen: the app stays as it is behind the phone's home screen.
            Screen.CHAT -> activity?.moveTaskToBack(true)
            Screen.SETTINGS, Screen.LICENSES -> backToSettings()
            Screen.SKILLS -> { vm.settingsGroup.value = SettingsGroup.INSTRUCTIONS; vm.screen.value = Screen.SETTINGS }
            Screen.SETUP -> { vm.screen.value = if (setupFromSettings) Screen.SETTINGS else Screen.CHAT; setupFromSettings = false }
            else -> vm.screen.value = Screen.CHAT
        }
    }
    BackHandler(onBack = back)
    AgentMenu(MenuTarget.of(screen, settingsGroup), enabled = screen != Screen.SETUP, state = menuState, onSelect = { target ->
        when (target) {
            is MenuTarget.Agent -> {
                target.group?.let { vm.settingsGroup.value = it; vm.revealMcpTools.value = false }
                vm.screen.value = target.screen
            }
            is MenuTarget.Page -> activity?.let { openPage(it, target.page, target.section) }
        }
    }) { menu ->
        val narrow = LocalConfiguration.current.screenWidthDp < ShellMenu.PANE_MIN_WIDTH
        Scaffold(Modifier.fillMaxSize(), snackbarHost = { SnackbarHost(host) }) { padding ->
            // The navigation bar's space counts towards the keyboard, which covers it: no empty strip above the keyboard.
            Column(Modifier.padding(padding).consumeWindowInsets(padding).fillMaxSize()) {
                val m = Modifier.weight(1f).fillMaxSize()
                when (screen) {
                    Screen.CHAT -> ChatScreen(vm, onOpenSetup = { vm.screen.value = Screen.SETUP }, modifier = m, menu = menu)
                    Screen.HISTORY -> HistoryScreen(vm, m, menu)
                    Screen.DESKTOP -> DesktopScreen(m, menu)
                    Screen.SCHEDULES -> ScheduleScreen(m, menu)
                    // A narrow window shows settings below the list they were opened from.
                    Screen.SETTINGS -> SettingsScreen(vm.settings, settingsGroup, onBack = back,
                        onOpenSetup = { setupFromSettings = true; vm.screen.value = Screen.SETUP },
                        onOpenSkills = { vm.screen.value = Screen.SKILLS }, revealMcpTools = revealMcpTools, modifier = m,
                        menu = menu, showBack = narrow)
                    Screen.SETUP -> SetupScreen(
                        onOpenSettings = { vm.settingsGroup.value = SettingsGroup.MODEL; vm.screen.value = Screen.SETTINGS },
                        onDone = {
                            vm.screen.value = Screen.CHAT
                            refreshReadiness()
                        },
                        modifier = m,
                    )
                    Screen.LICENSES -> LicensesScreen(m, back)
                    Screen.SKILLS -> com.eggman.backstage.ui.settings.SkillsScreen(onBack = back, modifier = m)
                }
            }
        }
    }
}

private fun refreshReadiness() {
    SurfaceScope.launch { runCatching { AgentAccess.controller()?.readiness() } }
}
