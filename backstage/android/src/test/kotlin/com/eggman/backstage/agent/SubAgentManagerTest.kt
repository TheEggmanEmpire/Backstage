package com.eggman.backstage.agent

import com.eggman.backstage.agent.api.PendingQuestion
import com.eggman.backstage.agent.api.PlanStep
import com.eggman.backstage.agent.api.SubAgentStatus
import com.eggman.backstage.agent.api.SubAgentView
import com.eggman.backstage.agent.api.TaskRequest
import com.eggman.backstage.agent.api.TaskSnapshot
import com.eggman.backstage.agent.api.TaskStatus
import com.eggman.backstage.cursor.AgentCursor
import com.eggman.backstage.cursor.CursorEvent
import com.eggman.backstage.cursor.CursorOwner
import com.eggman.backstage.cursor.CursorSink
import com.eggman.backstage.cursor.CursorState
import com.eggman.backstage.data.TaskRecordCodec
import com.eggman.backstage.tools.ToolRegistry
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Subagents: starting and limits, messages both ways, waiting, stopping, screen turns, cursors and shared questions. */
class SubAgentManagerTest {
    @After fun tearDown() = AgentCursor.reset()

    @Test fun spawnedSubagentsRunInParallelAndReportTheirResultsOnce() = runTest {
        val gates = mutableMapOf<String, CompletableDeferred<Unit>>()
        val m = SubAgentManager(backgroundScope, defaultMaxActions = 10, run = { r ->
            r.action("web search \"${r.name}\"", counts = true)
            gates.getOrPut(r.id) { CompletableDeferred() }.await()
            LoopOutcome(true, "${r.name} result", 2, EndReason.FINISHED)
        })
        val a = m.spawn("Flights", "find flights", screen = false, maxActions = null)
        val b = m.spawn("Hotels", "find hotels", screen = true, maxActions = 3)
        assertEquals("a1", a.id); assertEquals("a2", b.id)
        assertNotEquals(a.color, b.color)
        delay(1)
        assertTrue(m.views().all { it.status == SubAgentStatus.RUNNING })
        assertEquals(1, m.views()[0].actions)
        gates.getValue("a1").complete(Unit)
        val first = m.await(listOf("Flights"), timeoutMs = 1_000)
        assertEquals(SubAgentStatus.SUCCEEDED, first.single().status)
        assertEquals("Flights result", first.single().result)
        // Delivered through wait_subagents: not reported again; the other one reports once it finishes.
        assertTrue(m.takeReports().isEmpty())
        gates.getValue("a2").complete(Unit)
        delay(1)
        val reports = m.takeReports()
        assertEquals(1, reports.size)
        assertTrue(reports.single(), "Hotels result" in reports.single())
        assertTrue(m.takeReports().isEmpty())
    }

    @Test fun limitsNamesAndEmptyTasksAreRefusedWithReadableReasons() = runTest {
        val m = SubAgentManager(backgroundScope, 10, run = { awaitCancellation() }, maxRunning = 2, maxTotal = 3)
        m.spawn("One", "x", false, null)
        assertTrue(runCatching { m.spawn("one", "y", false, null) }.exceptionOrNull()!!.message!!.contains("already exists"))
        assertTrue(runCatching { m.spawn("Two", "  ", false, null) }.exceptionOrNull()!!.message!!.contains("empty"))
        m.spawn("Two", "y", false, null)
        assertTrue(runCatching { m.spawn("Three", "z", false, null) }.exceptionOrNull()!!.message!!.contains("already running"))
        assertTrue(m.stop("a1"))
        delay(1)
        assertEquals(SubAgentStatus.STOPPED, m.find("One")!!.status)
        m.spawn("Three", "z", false, null)
        m.stop("a2")
        delay(1)
        assertTrue(runCatching { m.spawn("Four", "w", false, null) }.exceptionOrNull()!!.message!!.contains("most one task may start"))
    }

    @Test fun messagesTravelBothWaysAndStopAllEndsEveryRun() = runTest {
        val seen = CompletableDeferred<List<String>>()
        lateinit var m: SubAgentManager
        m = SubAgentManager(backgroundScope, 10, run = { r ->
            while (r.inbox.isEmpty()) delay(10)
            seen.complete(r.takeInbox())
            m.link(r).send("found two options")
            awaitCancellation()
        })
        m.spawn("Research", "look things up", false, null)
        assertTrue(m.message("a1", "also check prices"))
        assertFalse(m.message("a9", "nobody"))
        assertEquals(listOf("also check prices"), seen.await())
        delay(20)
        assertEquals(listOf("Message from subagent a1 “Research”: found two options"), m.takeReports())
        assertTrue(m.running)
        m.stopAll()
        assertFalse(m.running)
        assertEquals(SubAgentStatus.STOPPED, m.views().single().status)
        assertFalse(m.message("a1", "too late"))
        assertTrue(m.views().single().log.any { it.startsWith("Main agent: also check prices") })
    }

    @Test fun awaitReturnsAtTheTimeoutWithTheCurrentStatus() = runTest {
        val m = SubAgentManager(backgroundScope, 10, run = { awaitCancellation() })
        m.spawn("Slow", "wait", false, null)
        val v = m.await(emptyList(), timeoutMs = 50)
        assertEquals(SubAgentStatus.RUNNING, v.single().status)
        assertTrue(runCatching { m.await(listOf("missing"), 10) }.isFailure)
    }

    @Test fun aFailingRunIsReportedAsFailedWithItsError() = runTest {
        val m = SubAgentManager(backgroundScope, 10, run = { error("provider down") })
        m.spawn("Broken", "x", false, null)
        val v = m.await(emptyList(), 1_000).single()
        assertEquals(SubAgentStatus.FAILED, v.status)
        assertEquals("Error: provider down", v.result)
    }

    @Test fun screenTurnsLetOneAgentActAtATimeAndReportTheWait() = runTest {
        val turns = ScreenTurns()
        val order = mutableListOf<String>()
        val waits = mutableListOf<Boolean>()
        val holder = CompletableDeferred<Unit>()
        val first = launch { turns.turn { order += "a start"; holder.await(); order += "a end" } }
        delay(1)
        val second = async { turns.turn(onWait = { waits += it }) { order += "b" } }
        delay(1)
        assertEquals(listOf("a start"), order)
        holder.complete(Unit)
        first.join(); second.await()
        assertEquals(listOf("a start", "a end", "b"), order)
        assertEquals(listOf(true, false), waits)
    }

    @Test fun eachOwnerHasItsOwnColouredCursor() = runTest {
        val rendered = mutableListOf<CursorState>()
        AgentCursor.leadSettingMs = { 0 }
        AgentCursor.sink = object : CursorSink {
            override fun render(state: CursorState) { rendered += state }
            override suspend fun hideForCapture(displayId: Int) = Unit
            override fun restoreAfterCapture(displayId: Int) = Unit
        }
        val owner = CursorOwner("a1", 0xFFE91E63.toInt(), "Flights")
        AgentCursor.before(CursorEvent.Tap(3, 10f, 10f))
        withContext(owner) { AgentCursor.before(CursorEvent.Tap(3, 50f, 50f)) }
        assertEquals(2, AgentCursor.all().size)
        assertEquals(CursorState(displayId = 3).copy(action = com.eggman.backstage.cursor.CursorAction.TAP,
            at = com.eggman.backstage.cursor.CursorPoint(10f, 10f)), AgentCursor.state)
        val sub = AgentCursor.all().last()
        assertEquals("a1", sub.owner); assertEquals(owner.color, sub.color); assertEquals("Flights", sub.name)
        AgentCursor.hide(owner)
        assertEquals(1, AgentCursor.all().size)
        assertFalse(rendered.last().visible); assertEquals("a1", rendered.last().owner)
    }

    @Test fun subagentQuestionsNameTheirAgentAndNeverOverlap() = runTest {
        val asked = mutableListOf<String>()
        val answer = CompletableDeferred<String>()
        val base = object : UserChannel {
            override suspend fun ask(question: String, choices: List<String>): String? { asked += question; return answer.await() }
            override suspend fun confirm(action: String): Boolean { asked += action; return true }
            override fun planChanged(steps: List<PlanStep>) = Unit
        }
        val shared = SharedUserChannel(base)
        val m = SubAgentManager(backgroundScope, 10, run = { awaitCancellation() })
        m.spawn("Hotels", "x", false, null)
        val run = SubAgentRun("a1", "Hotels", 0, "x", com.eggman.backstage.agent.api.SubAgentScreen.NONE, 5, m)
        val q = async { shared.forSubAgent(run).ask("Which city?", emptyList()) }
        delay(1)
        val c = async { shared.main.confirm("Send it") }
        delay(1)
        assertEquals(listOf("[Hotels] Which city?"), asked)
        answer.complete("Rome")
        assertEquals("Rome", q.await())
        assertTrue(c.await())
        assertEquals(listOf("[Hotels] Which city?", "Send it"), asked)
    }

    @Test fun subagentToolsAppearOnlyWhereTheyBelong() {
        val r = ToolRegistry.default()
        val base = ToolRegistry.Availability(desktop = true)
        val names = { a: ToolRegistry.Availability -> r.forAgent(a).map { it.name }.toSet() }
        assertTrue("spawn_subagent" !in names(base) && "message_parent" !in names(base))
        assertTrue(names(base.copy(subAgents = true)).containsAll(listOf("spawn_subagent", "wait_subagents", "message_subagent", "list_subagents", "stop_subagent")))
        assertTrue("message_parent" !in names(base.copy(subAgents = true)))
        val child = names(base.copy(subAgentChild = true, desktop = false, phone = false))
        assertTrue("message_parent" in child && "spawn_subagent" !in child && "tap" !in child)
        assertTrue(r.forMcp(base.copy(subAgents = true, subAgentChild = true)).none { it.name.contains("subagent") || it.name == "message_parent" })
    }

    @Test fun subagentsSurviveTheHistoryRoundTrip() {
        val v = SubAgentView("a1", "Flights", 0xFF43A047.toInt(), "find flights", SubAgentStatus.SUCCEEDED, screen = true,
            actions = 4, lastAction = "tap Search", result = "LH 123 at 9:05", log = listOf("1. open url", "Done: LH 123"))
        val s = TaskSnapshot("t1", TaskRequest("plan a trip", com.eggman.backstage.agent.api.Source.CHAT), TaskStatus.SUCCEEDED, 3, 30, emptyList(), null,
            null as PendingQuestion?, "ok", 1L, 2L, subAgents = listOf(v))
        assertEquals(listOf(v), TaskRecordCodec.decodeSnapshot(TaskRecordCodec.encodeSnapshot(s)).subAgents)
    }
}
