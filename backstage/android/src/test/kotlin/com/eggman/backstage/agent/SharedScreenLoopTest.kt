package com.eggman.backstage.agent

import com.eggman.backstage.llm.LlmClient
import com.eggman.backstage.llm.LlmRequest
import com.eggman.backstage.llm.Message
import com.eggman.backstage.llm.RetryPolicy
import com.eggman.backstage.testutil.FakeExecutor
import com.eggman.backstage.testutil.Screens
import com.eggman.backstage.testutil.ScriptedLlm
import com.eggman.backstage.testutil.ScriptedLlm.Companion.call
import com.eggman.backstage.testutil.script
import com.eggman.backstage.tools.SensitiveActionGuard
import com.eggman.backstage.tools.ToolRegistry
import com.eggman.backstage.tools.ToolResult
import com.eggman.backstage.llm.Part
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** An agent loop next to subagents: only offered tools run, element actions need the agent's own look, one task budget. */
class SharedScreenLoopTest {
    private val exec = FakeExecutor().apply { capture = Screens.buttons("Compose", "Send") }

    private class Results : LoopListener {
        val errors = mutableListOf<String>()
        override fun onToolResult(call: Part.ToolCall, result: ToolResult) { if (result.isError) errors += "${call.name}: ${result.text}" }
    }

    private fun loop(llm: LlmClient, availability: ToolRegistry.Availability, turns: ScreenTurns? = null, budget: TaskBudget? = null,
        listener: LoopListener = object : LoopListener {}) = AgentLoop(
        llm = llm,
        registry = ToolRegistry.default(),
        config = LoopConfig(
            system = "SYS", maxActions = 10, planMode = false, maxTokens = 1000,
            retry = RetryPolicy(maxAttempts = 1, baseDelayMs = 1, jitter = 0.0),
            guard = SensitiveActionGuard(enabled = false, preAuthorized = true),
            availability = availability, taskBudget = budget,
        ),
        user = AgentLoopTest.User(),
        contextFactory = { hooks -> SubAgentToolContext(AgentLoopTest.Ctx(hooks, exec), taskOwner = null, turns = { turns }) },
        listener = listener,
    )

    @Test fun sequenceFinalListingCanBeUsedByItsOwner() = runBlocking {
        val llm = ScriptedLlm(script(
            call("get_screen"),
            call("act_sequence", """{"steps":[{"tool":"tap","args":{"index":0}}]}"""),
            call("tap", """{"index":0}"""),
            call("finish", """{"summary":"done"}"""),
        ))
        loop(llm, ToolRegistry.Availability(desktop = false), turns = ScreenTurns())
            .run(mutableListOf(Message.user("tap twice")))
        assertEquals(listOf("click [0] Compose", "click [0] Compose"), exec.actions)
    }

    @Test fun aToolTheAgentWasNotOfferedNeverRuns() = runBlocking {
        val results = Results()
        val llm = ScriptedLlm(script(
            call("tap", """{"index":0}"""),
            call("finish", """{"summary":"done","success":true}"""),
        ))
        // A subagent without the screen: no screen tools are offered, so a tap the model sends anyway is refused.
        loop(llm, ToolRegistry.Availability(desktop = false, phone = false, subAgentChild = true), listener = results)
            .run(mutableListOf(Message.user("research")))
        assertTrue(exec.actions.isEmpty())
        assertTrue(results.errors.single(), results.errors.single().contains("not available to you"))
    }

    @Test fun anElementActionAfterAnotherAgentsLookAsksForAFreshLook() = runBlocking {
        val results = Results()
        val scripted = ScriptedLlm(script(
            call("get_screen"),
            call("tap", """{"index":0}"""),
            call("get_screen"),
            call("tap", """{"index":0}"""),
            call("finish", """{"summary":"done","success":true}"""),
        ))
        var request = 0
        // Before the agent's first tap, another agent of the task reads the screen (its listing replaces this one's).
        val llm = object : LlmClient by scripted {
            override suspend fun complete(request0: LlmRequest) =
                scripted.complete(request0).also { if (++request == 2) exec.screen() }
        }
        loop(llm, ToolRegistry.Availability(desktop = false), turns = ScreenTurns(), listener = results)
            .run(mutableListOf(Message.user("open the composer")))
        assertEquals(listOf("click [0] Compose"), exec.actions)
        assertTrue(results.errors.single(), results.errors.single().contains("another agent used the screen"))
    }

    @Test fun listingPerAppScreensIsNoLookAtTheScreen() = runBlocking {
        val results = Results()
        val scripted = ScriptedLlm(script(
            call("get_screen"),
            call("app_screens", """{"action":"list"}"""),
            call("tap", """{"index":0}"""),
            call("finish", """{"summary":"done","success":true}"""),
        ))
        var request = 0
        // Another agent reads the screen before this one lists the per-app screens.
        val llm = object : LlmClient by scripted {
            override suspend fun complete(request0: LlmRequest) =
                scripted.complete(request0).also { if (++request == 2) exec.screen() }
        }
        loop(llm, ToolRegistry.Availability(desktop = false), turns = ScreenTurns(), listener = results)
            .run(mutableListOf(Message.user("open the composer")))
        assertTrue(exec.actions.isEmpty())
        assertTrue(results.errors.toString(), results.errors.any { it.startsWith("tap") && it.contains("another agent used the screen") })
    }

    @Test fun theTaskBudgetLimitsEveryAgentOfTheTask() = runBlocking {
        val budget = TaskBudget(1)
        assertTrue(budget.tryTake())
        val llm = ScriptedLlm(script(
            call("tap", """{"index":0}"""),
            call("finish", """{"summary":"done","success":true}"""),
        ))
        val out = loop(llm, ToolRegistry.Availability(desktop = false), budget = budget).run(mutableListOf(Message.user("tap")))
        assertEquals(EndReason.STEP_LIMIT, out.reason)
        assertTrue(exec.actions.isEmpty())
        assertEquals(1, budget.used)
    }
}
