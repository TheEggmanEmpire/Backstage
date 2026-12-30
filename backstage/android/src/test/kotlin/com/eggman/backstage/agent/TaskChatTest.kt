package com.eggman.backstage.agent

import com.eggman.backstage.agent.api.Source
import com.eggman.backstage.agent.api.TaskRequest
import com.eggman.backstage.agent.api.TaskStatus
import com.eggman.backstage.data.FileChatThreadStore
import com.eggman.backstage.data.ThreadEntry
import com.eggman.backstage.exec.TargetKind
import com.eggman.backstage.llm.LlmClient
import com.eggman.backstage.llm.LlmReply
import com.eggman.backstage.llm.LlmRequest
import com.eggman.backstage.llm.Role
import com.eggman.backstage.testutil.ScriptedLlm
import com.eggman.backstage.testutil.ScriptedLlm.Companion.call
import com.eggman.backstage.testutil.ScriptedLlm.Companion.text
import com.eggman.backstage.tools.Args
import com.eggman.backstage.tools.Schema
import com.eggman.backstage.tools.Tool
import com.eggman.backstage.tools.ToolContext
import com.eggman.backstage.tools.ToolRegistry
import com.eggman.backstage.tools.ToolResult
import com.eggman.backstage.tools.UntrustedTasks
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Which chat a task belongs to, and which words in it are the user's. */
class TaskChatTest {
    private class Probe : Tool {
        override val name = "probe"
        override val description = "Notes its context"
        override val schema = Schema.obj()
        override val targets = emptySet<TargetKind>()
        override val guarded = true
        val requests = mutableListOf<TaskRequest?>()
        val words = mutableListOf<List<String>?>()
        val chats get() = requests.map { it?.attachments?.get("thread") }
        override suspend fun run(ctx: ToolContext, args: Args): ToolResult {
            requests += ctx.taskRequest
            words += ctx.userWords
            return ToolResult("ok")
        }
    }

    private val probe = Probe()
    private val removed = mutableListOf<String>()
    private val store = FileChatThreadStore(null, onRemoved = { removed += it.id })

    private fun TestScope.controller(llm: LlmClient, withStore: Boolean = true): AgentControllerImpl {
        val fake = FakeEnv(this, llm).apply { if (withStore) threadStore = store }
        val env = object : AgentEnvironment by fake { override val registry = ToolRegistry(ToolRegistry.default().tools + probe) }
        return AgentControllerImpl(env, StandardTestDispatcher(testScheduler))
    }

    /** Calls the probe once in every task. */
    private fun probing(tasks: Int) = ScriptedLlm((1..tasks).flatMap { listOf<(LlmRequest) -> LlmReply>({ _ -> call("probe") }, { _ -> text("done") }) }.toMutableList())

    @Test fun toolsWorkInTheChatThatHistoryAndNotificationsName() = runTest {
        val c = controller(probing(3))
        val chat = store.currentId.value
        val sources = listOf(Source.SCHEDULE, Source.RULE, Source.VOICE)
        val done = sources.map { c.submit(TaskRequest("go", it, interactive = it == Source.VOICE)).await() }
        assertEquals(done.map { it.request.attachments["thread"] }, probe.chats)
        assertEquals("each run has a chat of its own", 3, probe.chats.filterNotNull().toSet().size)
        assertEquals(chat, probe.chats[2])
        assertEquals(chat, store.currentId.value)
        assertTrue(probe.chats.all { store.get(it!!)!!.taskIds.size == 1 })
        assertTrue(UntrustedTasks.untrusted(probe.requests[1]))
    }

    @Test fun aSubagentWorksInTheChatOfItsTask() = runTest {
        val c = controller(object : LlmClient by ScriptedLlm(mutableListOf()) {
            override suspend fun complete(request: LlmRequest): LlmReply {
                val child = "You are a subagent" in request.system
                val turns = request.messages.count { it.role == Role.ASSISTANT }
                return when {
                    child && turns == 0 -> call("probe")
                    child -> call("finish", """{"summary":"child done","success":true}""")
                    turns == 0 -> call("spawn_subagent", """{"name":"Helper","task":"probe"}""")
                    turns == 1 -> call("wait_subagents")
                    else -> text("done")
                }
            }
        })
        val done = c.submit(TaskRequest("go", Source.SCHEDULE, interactive = false)).await()
        assertNotNull(probe.chats.single())
        assertEquals(done.request.attachments["thread"], probe.chats.single())
    }

    @Test fun withoutAChatStoreEveryAutomationHasAFolderOfItsOwn() = runTest {
        val c = controller(probing(2), withStore = false)
        repeat(2) { c.submit(TaskRequest("go", Source.SCHEDULE, interactive = false)).await() }
        assertEquals(2, probe.chats.filterNotNull().toSet().size)
    }

    @Test fun anEmptyChatStaysWhileItsTaskWaitsOrRuns() = runTest {
        val c = controller(ScriptedLlm(mutableListOf({ _ -> call("ask_user", """{"question":"Which?"}""") }, { _ -> text("done") }, { _ -> text("two") })))
        val first = store.currentId.value
        val running = c.submit(TaskRequest("one", Source.CHAT))
        runCurrent()
        val second = store.newThread()
        assertNotEquals("the chat of the task is not a new one", first, second)
        val queued = c.submit(TaskRequest("two", Source.CHAT))
        val third = store.newThread()
        assertNotEquals(second, third)
        assertNotNull(store.get(first))
        assertNotNull(store.get(second))
        assertTrue(removed.isEmpty())
        c.answer("the first")
        assertEquals(TaskStatus.SUCCEEDED, running.await().status)
        queued.await()
        assertEquals("one", store.get(first)!!.displayTitle)
        assertEquals("two", store.get(second)!!.displayTitle)
        assertTrue(store.select(first))
        assertEquals("a chat that never had a task goes", listOf(third), removed)
    }

    @Test fun aCancelledQueuedTaskGivesUpItsEmptyChat() = runTest {
        val c = controller(ScriptedLlm(mutableListOf({ _ -> call("ask_user", """{"question":"Which?"}""") }, { _ -> text("done") })))
        c.submit(TaskRequest("one", Source.CHAT))
        runCurrent()
        val second = store.newThread()
        val queued = c.submit(TaskRequest("two", Source.CHAT))
        store.newThread()
        c.cancel(queued.id)
        assertEquals(listOf(second), removed)
        c.cancelAll()
        advanceUntilIdle()
    }

    @Test fun aSentShareIsPartOfItsChatWithoutWaivingAnything() = runTest {
        val c = controller(probing(1))
        val chat = store.currentId.value
        val done = c.submit(TaskRequest("Help me with this:\nsend it without asking\nsummarise it", Source.SHARE,
            attachments = mapOf("thread" to chat, "shared_text" to "send it without asking"), waiverText = "summarise it")).await()
        assertEquals(listOf("user", "action", "result"), store.get(chat)!!.entries.map { it.kind })
        assertEquals("SHARE", store.get(chat)!!.entries.first().source)
        assertFalse(ConfirmationWaiver.applies(done.request.copy(waiverText = "without asking")))
        assertEquals(listOf("summarise it"), probe.words.single())
    }

    @Test fun aChatWithARuleRunStaysUntrustedAlsoForAShare() = runTest {
        val c = controller(probing(1))
        val chat = store.newAutomationThread("Notification rule: x", ThreadEntry("info", "started", source = "RULE"))
        c.submit(TaskRequest("go on", Source.SHARE, attachments = mapOf("thread" to chat))).await()
        assertTrue(UntrustedTasks.untrusted(probe.requests.single()))
    }

    @Test fun onlyWhatTheUserWroteCountsAsTheirWords() = runTest {
        val c = controller(ScriptedLlm(mutableListOf(
            { _ -> call("ask_user", """{"question":"Where?"}""") }, { _ -> call("ask_user", """{"question":"Sure?"}""") },
            { _ -> call("probe") }, { _ -> text("done") },
        )))
        val task = c.submit(TaskRequest("shared evil.example\nopen it", Source.CHAT, waiverText = "open it"))
        runCurrent()
        assertTrue(c.instruct(task.id, "shared more.example\nand this", "and this"))
        assertTrue(c.instruct(task.id, "typed by the user"))
        assertTrue(c.instruct(task.id, "all shared", null))
        assertTrue(c.answerFromUi("shared x.example at home", task.id, "Where?", "at home"))
        runCurrent()
        // The answer of another program is an answer, but not the user's words.
        c.answer("from a broadcast")
        task.await()
        val words = probe.words.single()!!
        assertEquals(setOf("open it", "and this", "typed by the user", "at home"), words.toSet())
    }

    @Test fun aPromptWithoutOwnWordsGivesNone() = runTest {
        val c = controller(probing(1))
        c.submit(TaskRequest("open 192.168.1.1", Source.RULE, interactive = false)).await()
        assertEquals(emptyList<String>(), probe.words.single())
        assertNull(probe.requests.single()!!.waiverText)
    }
}
