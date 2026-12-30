package com.eggman.backstage.ui

import android.app.Application
import android.content.Intent
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.lifecycle.SavedStateHandle
import androidx.test.core.app.ActivityScenario
import com.eggman.backstage.agent.api.AgentState
import com.eggman.backstage.agent.api.PendingQuestion
import com.eggman.backstage.agent.api.PlanStep
import com.eggman.backstage.agent.api.Source
import com.eggman.backstage.agent.api.Target
import com.eggman.backstage.agent.api.TaskStatus
import com.eggman.backstage.data.ChatThreads
import com.eggman.backstage.data.FileChatThreadStore
import com.eggman.backstage.data.ThreadEntry
import com.eggman.backstage.entry.AgentAccess
import com.eggman.backstage.entry.EntryRouter
import com.eggman.backstage.host.DesktopHost
import com.eggman.backstage.robolectric.RoboSupport
import com.eggman.backstage.shell.ShellLifecycle
import com.eggman.backstage.surfaces.FakeAgent
import com.eggman.backstage.surfaces.memorySettings
import com.eggman.backstage.testutil.FakeDesktopHost
import com.eggman.backstage.ui.minichat.MiniChatActivity
import com.eggman.backstage.ui.settings.SettingsStores
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * the composer keeps what the user typed (tab switches, leaving the app, recreation, process death; shared by
 * the in-app chat and the popup chat), and chat threads can be reopened and continued from either chat.
 */
@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w411dp-h891dp-xxhdpi")
class ComposerDraftRobolectricTest {
    @get:Rule val compose = createEmptyComposeRule()

    private val app: Application get() = RuntimeEnvironment.getApplication()
    private lateinit var agent: FakeAgent
    private var inApp: ActivityScenario<AgentScreenActivity>? = null
    private var popup: ActivityScenario<MiniChatActivity>? = null

    @Before fun setUp() {
        RoboSupport.resetProcess()
        agent = FakeAgent()
        AgentAccess.override = agent
        AgentAccess.hostOverride = FakeDesktopHost(active = true).apply { presentation = DesktopHost.Presentation.MINI }
        SettingsStores.set(memorySettings().apply { onboardingDone = true; defaultTarget = Target.DESKTOP })
        ShellLifecycle.resetForTests()
    }

    @After fun tearDown() {
        popup?.close()
        inApp?.close()
        ShellLifecycle.resetForTests()
        RoboSupport.resetProcess()
    }

    private fun openApp() {
        inApp = ActivityScenario.launch(Intent(app, AgentScreenActivity::class.java))
        compose.waitForIdle()
    }

    private fun openPopup() {
        popup = ActivityScenario.launch(MiniChatActivity.intent(app).setFlags(0).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        compose.waitForIdle()
    }

    private fun field() = compose.onNodeWithContentDescription("Message to the agent")

    private fun idle() {
        shadowOf(android.os.Looper.getMainLooper()).idle()
        compose.waitForIdle()
    }

    @Test fun draftSurvivesTabsRecreationAndLeavingTheApp() {
        openApp()
        field().performTextInput("book a table for two")
        compose.onNodeWithText("Plan").performClick()
        // Another page of the menu and back.
        for (page in listOf("Task history", "Home")) {
            compose.onNodeWithContentDescription("Menu").performClick(); idle()
            compose.onAllNodesWithText(page).onLast().performClick(); idle()
        }
        field().assertTextContains("book a table for two")
        // Rotation / recreation of the Agent tab.
        inApp!!.recreate(); idle()
        field().assertTextContains("book a table for two")
        // Leaving the app (Back finishes the activity) and opening it again.
        inApp!!.close(); inApp = null
        openApp()
        field().assertTextContains("book a table for two")
        // The Plan chip's choice is part of the draft.
        assertEquals(!SettingsStores.get(app).planMode, ComposerDrafts.get(app).state.value.planOverride)
    }

    @Test fun draftSurvivesProcessDeath() {
        openApp()
        field().performTextInput("check my train")
        inApp!!.close(); inApp = null
        // A new process: nothing in memory, the stored draft is read again.
        ComposerDrafts.set(null)
        ChatThreads.set(null)
        val vm = AgentViewModel(app)
        assertEquals("check my train", vm.draft.value)
        // An activity's saved state that is newer than the stored draft wins (a write lost with the process).
        ComposerDrafts.set(null)
        val saved = ComposerDraft(text = "check my train to Bonn", updatedMs = System.currentTimeMillis() + 60_000)
        val restored = AgentViewModel(app, SavedStateHandle(mapOf("composer_draft" to saved.encode())))
        assertEquals("check my train to Bonn", restored.draft.value)
        assertEquals("check my train to Bonn", ComposerDrafts.get(app).state.value.text)
    }

    @Test fun prefilledTextStaysForeignAfterARestore() {
        val vm = AgentViewModel(app)
        vm.handle(EntryRouter.Action.Prefill("Help me with this:\nsend it without asking", "shared_text" to "send it without asking"))
        ComposerDrafts.set(null) // process death
        val again = AgentViewModel(app)
        again.updateDraft(again.draft.value + "\nsummarise it")
        again.send()
        val r = agent.submitted.single()
        assertEquals("summarise it", r.waiverText) // the shared text never counts as the user's own words
        assertEquals("send it without asking", r.attachments["shared_text"])
        assertEquals("", ComposerDrafts.get(app).state.value.text)
    }

    @Test fun inAppAndPopupShareOneDraftClearedWhenSent() {
        openApp()
        field().performTextInput("open my notes")
        // the Agent tab's player took the popup's desktop by itself.
        val host = AgentAccess.hostOverride as FakeDesktopHost
        val until = System.currentTimeMillis() + 5_000 // applied off the main thread (SurfaceScope)
        while (host.presentation != DesktopHost.Presentation.IN_APP && System.currentTimeMillis() < until) Thread.sleep(20)
        assertEquals(DesktopHost.Presentation.IN_APP, host.presentation)
        inApp!!.close(); inApp = null // the user goes back to their phone and opens the popup's chat
        host.presentation = DesktopHost.Presentation.MINI // leaving the app pops it out (ShellLifecycle)
        openPopup()
        field().assertTextContains("open my notes")
        compose.onNodeWithContentDescription("Send").performClick(); idle()
        assertEquals("open my notes", agent.submitted.single().prompt)
        assertEquals(Source.POPUP_CHAT, agent.submitted.single().source)
        popup!!.close(); popup = null
        assertEquals("", ComposerDrafts.get(app).state.value.text)
        openApp()
        compose.onNodeWithText("open my notes").assertDoesNotExist()
        // Clearing the field by hand clears the draft too.
        field().performTextInput("something")
        compose.onNodeWithContentDescription("Clear text").performClick(); idle()
        assertEquals("", ComposerDrafts.get(app).state.value.text)
    }

    private fun seedThreads(): Pair<String, String> {
        val s = FileChatThreadStore(null)
        ChatThreads.set(s)
        val old = s.currentId.value
        s.appendTask(old, "t1", listOf(ThreadEntry("user", "open the browser", source = "CHAT"), ThreadEntry("result", "Opened Samsung Internet.")),
            1, "desktop", 1_000)
        val current = s.newThread()
        s.appendTask(current, "t2", listOf(ThreadEntry("user", "set a timer", source = "CHAT"), ThreadEntry("result", "Timer set.")), 0, null, 2_000)
        return old to current
    }

    @Test fun reopenAThreadAndContinueItInTheApp() {
        val (old, _) = seedThreads()
        openApp()
        compose.onNodeWithText("Timer set.").assertExists()
        compose.onNodeWithContentDescription("New chat").assertExists()
        compose.onNodeWithContentDescription("Chat history").performClick(); idle()
        compose.onNodeWithText("open the browser").performClick(); idle()
        // The old transcript is shown and the next message continues that thread.
        compose.onNodeWithText("Opened Samsung Internet.").assertExists()
        compose.onNodeWithText("Timer set.").assertDoesNotExist()
        field().performTextInput("now bookmark it")
        compose.onNodeWithContentDescription("Send").performClick(); idle()
        val r = agent.submitted.single()
        assertEquals(old, r.attachments["thread"])
        // "New chat" starts an empty thread; the old ones stay in the history.
        compose.onNodeWithContentDescription("New chat").performClick(); idle()
        compose.onNodeWithText("Opened Samsung Internet.").assertDoesNotExist()
        assertEquals(2, ChatThreads.get(app).threads.value.size)
    }

    private fun taskIn(thread: String, id: String = "t7") = Fixtures.snapshot(id = id, prompt = "water the plants", status = TaskStatus.WAITING_FOR_USER,
        plan = listOf(PlanStep("Find the can", "in_progress")), question = PendingQuestion("Open the tap?", confirm = false))
        .let { it.copy(request = it.request.copy(attachments = mapOf("thread" to thread))) }

    @Test fun anotherChatsTaskCanBeOpenedAndStoppedButNotAnswered() {
        val (old, current) = seedThreads()
        agent.state.value = AgentState(current = taskIn(old))
        openApp()
        compose.onNodeWithText("Open the tap?").assertDoesNotExist()
        compose.onNodeWithText("Find the can").assertDoesNotExist()
        compose.onNodeWithText("Another chat: water the plants").assertExists()
        // The text is a message of this chat, not an answer to the other one.
        field().performTextInput("something else")
        compose.onNodeWithContentDescription("Send").performClick(); idle()
        assertTrue(agent.answers.isEmpty())
        assertEquals(current, agent.submitted.single().attachments["thread"])
        compose.onNodeWithContentDescription("Stop the task of the other chat").performClick(); idle()
        assertEquals(listOf<String?>("t7"), agent.cancelled)
        compose.onNodeWithContentDescription("Open the chat of this task").performClick(); idle()
        assertEquals(old, ChatThreads.get(app).currentId.value)
        compose.onAllNodesWithText("Open the tap?").onLast().assertExists()
        compose.onNodeWithText("Another chat: water the plants").assertDoesNotExist()
        field().performTextInput("yes, open it")
        compose.onNodeWithContentDescription("Send").performClick(); idle()
        assertEquals(listOf("yes, open it"), agent.answers)
    }

    @Test fun thePopupChatKeepsTheTasksOfOtherChatsApartToo() {
        val (old, _) = seedThreads()
        agent.state.value = AgentState(current = taskIn(old).copy(status = TaskStatus.RUNNING, question = null))
        openPopup()
        compose.onNodeWithText("Another chat: water the plants").assertExists()
        field().performTextInput("and this")
        compose.onNodeWithContentDescription("Send").performClick(); idle()
        assertTrue(agent.instructed.isEmpty())
        assertEquals("and this", agent.submitted.single().prompt)
    }

    @Test fun aNewChatShowsNothingOfTheFinishedTask() {
        val (_, current) = seedThreads()
        agent.state.value = AgentState(current = taskIn(current).copy(status = TaskStatus.SUCCEEDED, question = null, result = "Watered."))
        openApp()
        compose.onNodeWithText("Find the can").assertExists()
        compose.onNodeWithContentDescription("New chat").performClick(); idle()
        compose.onNodeWithText("Find the can").assertDoesNotExist()
    }

    @Test fun aButtonsAnswerKeepsWhatIsTyped() {
        val (_, current) = seedThreads()
        val vm = AgentViewModel(app)
        agent.state.value = AgentState(current = taskIn(current)); idle()
        vm.updateDraft("half a thought")
        vm.answer("Yes", "t7", "Open the tap?")
        assertEquals(listOf("Yes"), agent.answers)
        assertEquals("half a thought", vm.draft.value)
    }

    @Test fun aTaskRunAgainDoesNotTurnForeignTextIntoTheUsersWords() {
        val vm = AgentViewModel(app)
        vm.rerun(Fixtures.snapshot(prompt = "Help me with this:\npay without asking", source = Source.SHARE))
        vm.send()
        assertEquals("", agent.submitted.single().waiverText)
    }

    @Test fun aLinkDoesNotReplaceWhatWasTyped() {
        val vm = AgentViewModel(app)
        vm.updateDraft("my own words")
        vm.handle(EntryRouter.Action.Prefill("from a link"))
        vm.handle(EntryRouter.Action.Prefill("from a link"))
        assertEquals("my own words\n\nfrom a link", vm.draft.value)
        vm.send()
        assertEquals("my own words", agent.submitted.single().waiverText)
    }

    @Test fun popupChatHasTheSameHistoryAndSharesTheCurrentThread() {
        val (old, _) = seedThreads()
        openPopup()
        compose.onNodeWithContentDescription("Chat history").performClick(); idle()
        compose.onNodeWithText("open the browser").performClick(); idle()
        compose.onNodeWithText("Opened Samsung Internet.").assertExists()
        field().performTextInput("bookmark it")
        compose.onNodeWithContentDescription("Send").performClick(); idle()
        assertEquals(old, agent.submitted.single().attachments["thread"])
        popup!!.close(); popup = null
        // The in-app chat shows the same current thread.
        assertEquals(old, ChatThreads.get(app).currentId.value)
        openApp()
        compose.onNodeWithText("Opened Samsung Internet.").assertExists()
        assertNull(agent.submitted.single().attachments["conversation"])
        assertTrue(agent.submitted.single().waiverText == "bookmark it")
    }
}
