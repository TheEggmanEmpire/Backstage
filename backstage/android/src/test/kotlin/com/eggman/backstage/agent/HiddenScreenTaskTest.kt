package com.eggman.backstage.agent

import com.eggman.backstage.BuildConfig.PLAY_DISTRIBUTION
import com.eggman.backstage.agent.api.Source
import com.eggman.backstage.agent.api.Target
import com.eggman.backstage.agent.api.TaskRequest
import com.eggman.backstage.agent.api.TaskStatus
import com.eggman.backstage.exec.ActionResult
import com.eggman.backstage.exec.Executor
import com.eggman.backstage.exec.TargetContext
import com.eggman.backstage.exec.TargetKind
import com.eggman.backstage.host.HiddenScreenHost.Companion.MAIN_OWNER
import com.eggman.backstage.llm.LlmClient
import com.eggman.backstage.llm.LlmReply
import com.eggman.backstage.llm.LlmRequest
import com.eggman.backstage.llm.ProviderId
import com.eggman.backstage.testutil.FakeExecutor
import com.eggman.backstage.testutil.ScriptedLlm
import com.eggman.backstage.testutil.ScriptedLlm.Companion.call
import com.eggman.backstage.testutil.ScriptedLlm.Companion.text
import com.eggman.backstage.testutil.script
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeFalse
import org.junit.Test

/** Whole tasks on per-app screens: which screen they use, when it closes, and that own screens never wait for each other. */
class HiddenScreenTaskTest {
    private class HiddenEnv(
        val base: FakeEnv,
        private val screens: (String) -> Executor = { FakeExecutor(kind = TargetKind.HIDDEN) },
    ) : AgentEnvironment by base {
        var problem: String? = null
        val open = linkedMapOf<String, Executor>()
        val closed = mutableListOf<String>()
        val prepared = mutableListOf<Target>()

        override fun targetContext(request: TaskRequest, conversationTarget: TargetKind?): TargetContext =
            base.targetContext(request, conversationTarget).copy(hiddenAvailable = problem == null, hiddenProblem = problem)

        override suspend fun beforeTask(request: TaskRequest) { prepared += request.target }

        override suspend fun executor(kind: TargetKind): Executor = executor(kind, MAIN_OWNER)
        override suspend fun executor(kind: TargetKind, owner: String): Executor {
            if (kind != TargetKind.HIDDEN) return base.executor(kind)
            return open.getOrPut(owner) { screens(owner) }
        }

        override fun peekExecutor(kind: TargetKind): Executor? = peekExecutor(kind, MAIN_OWNER)
        override fun peekExecutor(kind: TargetKind, owner: String): Executor? =
            if (kind == TargetKind.HIDDEN) open[owner] else base.peekExecutor(kind)

        override suspend fun releaseHidden(owner: String) { if (open.remove(owner) != null) closed += owner }
    }

    private fun TestScope.controller(env: HiddenEnv) = AgentControllerImpl(env, StandardTestDispatcher(testScheduler))

    @Test fun anUnavailableHiddenScreenFailsTheTaskWithoutTouchingThePhone() = runTest {
        val llm = ScriptedLlm(script(call("tap", """{"x":5,"y":5}"""), text("done")))
        for (source in listOf(Source.CHAT, Source.MCP)) {
            val env = HiddenEnv(FakeEnv(this, llm)).apply { problem = "Unlock the phone to use a per-app screen." }
            val result = controller(env).submit(TaskRequest("Open the notes app", source, Target.HIDDEN)).await()
            assertEquals(TaskStatus.FAILED, result.status)
            assertEquals("Unlock the phone to use a per-app screen.", result.result)
            assertTrue(env.base.phone.actions.isEmpty())
        }
        assertTrue(llm.requests.isEmpty())
    }

    @Test fun aHiddenTaskActsOnItsScreenAndIsRefusedThePhone() = runTest {
        assumeFalse("Play offers no per-app screen tools", PLAY_DISTRIBUTION)
        val llm = ScriptedLlm(script(
            call("tap", """{"x":5,"y":5}"""),
            call("tap", """{"x":7,"y":7,"target":"phone"}"""),
            call("switch_screen", """{"screen":"phone"}"""),
            call("finish", """{"summary":"done","success":true}"""),
        ))
        val screen = FakeExecutor(kind = TargetKind.HIDDEN)
        val env = HiddenEnv(FakeEnv(this, llm), screens = { screen })
        // The phone is the default target and open to remote callers; naming the per-app screen still keeps the task there.
        val result = controller(env).submit(TaskRequest("On a per-app screen, open the notes", Source.CHAT)).await()
        assertEquals(TaskStatus.SUCCEEDED, result.status)
        assertEquals(Target.HIDDEN, result.resolvedTarget)
        assertEquals(listOf(Target.HIDDEN), env.prepared)
        assertEquals(listOf("tap 5,5"), screen.actions)
        assertTrue(env.base.phone.actions.isEmpty())
    }

    @Test fun aChatKeepsItsHiddenScreenForAFollowUpAndThenClosesIt() = runTest {
        assumeFalse("Play offers no per-app screen tools", PLAY_DISTRIBUTION)
        val env = HiddenEnv(FakeEnv(this, ScriptedLlm(script(call("tap", """{"x":5,"y":5}"""), text("one"), text("two")))))
        val c = controller(env)
        env.base.settings.defaultTarget = Target.AUTO
        c.submit(TaskRequest("Use a per-app screen", Source.CHAT)).await()
        advanceTimeBy(30_000)
        assertEquals(setOf(MAIN_OWNER), env.open.keys)
        assertEquals(Target.HIDDEN, c.submit(TaskRequest("go on", Source.CHAT)).await().resolvedTarget)
        assertTrue(env.closed.isEmpty())
        advanceTimeBy(AgentControllerImpl.HIDDEN_KEEP_MS + 1)
        runCurrent()
        assertEquals(listOf(MAIN_OWNER), env.closed)
    }

    @Test fun anAutomationOrAStoppedTaskClosesItsHiddenScreenAtOnce() = runTest {
        assumeFalse("Play offers no per-app screen tools", PLAY_DISTRIBUTION)
        val finished = HiddenEnv(FakeEnv(this, ScriptedLlm(script(call("tap", """{"x":5,"y":5}"""), text("done")))))
        controller(finished).submit(TaskRequest("x", Source.TASKER, Target.HIDDEN, interactive = false)).await()
        assertEquals(listOf(MAIN_OWNER), finished.closed)

        val hanging = object : LlmClient {
            override val provider = ProviderId.ANTHROPIC
            override val model = "test-model"
            private var first = true
            override suspend fun complete(request: LlmRequest): LlmReply =
                if (first) { first = false; call("tap", """{"x":5,"y":5}""") } else awaitCancellation()
        }
        val stopped = HiddenEnv(FakeEnv(this, hanging))
        val c = controller(stopped)
        val task = c.submit(TaskRequest("x", Source.CHAT, Target.HIDDEN))
        advanceTimeBy(30_000)
        assertEquals(setOf(MAIN_OWNER), stopped.open.keys)
        c.cancelAll()
        assertEquals(TaskStatus.CANCELLED, task.await().status)
        assertEquals(listOf(MAIN_OWNER), stopped.closed)
    }

    @Test fun aTaskThatNeedsNoScreenOfItsOwnTakesNone() = runTest {
        val env = HiddenEnv(FakeEnv(this, ScriptedLlm(script(text("closed them")))))
        val result = controller(env).submit(TaskRequest("Close all per-app screens", Source.CHAT, Target.HIDDEN)).await()
        assertEquals(TaskStatus.SUCCEEDED, result.status)
        assertTrue(env.open.isEmpty() && env.closed.isEmpty())
    }

    @Test fun twoOwnScreenSubagentsAreInsideTheirActionsAtTheSameTime() = runTest {
        assumeFalse("Play offers no per-app screen tools", PLAY_DISTRIBUTION)
        val inside = mutableMapOf<String, CompletableDeferred<Unit>>()
        val both = CompletableDeferred<Unit>()
        // Each tap returns only once the other screen's tap has started: taking turns would never finish.
        val env = HiddenEnv(FakeEnv(this, object : LlmClient {
            override val provider = ProviderId.ANTHROPIC
            override val model = "test-model"
            private var main = 0
            private val steps = mutableMapOf<String, Int>()
            override suspend fun complete(request: LlmRequest): LlmReply {
                val child = Regex("You are subagent (a\\d)").find(request.system)?.groupValues?.get(1)
                    ?: return when (main++) {
                        0 -> call("spawn_subagent", """{"name":"One","task":"first app","screen":"own"}""")
                        1 -> call("spawn_subagent", """{"name":"Two","task":"second app","screen":"own"}""")
                        2 -> call("wait_subagents")
                        else -> call("finish", """{"summary":"both done","success":true}""")
                    }
                val step = steps.merge(child, 1, Int::plus)
                return if (step == 1) call("tap", """{"x":5,"y":5}""") else call("finish", """{"summary":"$child done","success":true}""")
            }
        }), screens = { owner ->
            val fake = FakeExecutor(kind = TargetKind.HIDDEN)
            object : Executor by fake {
                override suspend fun tap(x: Float, y: Float): ActionResult {
                    inside.getOrPut(owner) { CompletableDeferred() }.complete(Unit)
                    if (inside.size == 2) both.complete(Unit)
                    both.await()
                    return fake.tap(x, y)
                }
            }
        })
        val result = controller(env).submit(TaskRequest("Do both", Source.CHAT)).await()
        assertEquals(TaskStatus.SUCCEEDED, result.status)
        assertEquals(2, inside.size)
        assertFalse(MAIN_OWNER in inside)
        assertEquals(inside.keys, env.closed.toSet())
        assertTrue(env.open.isEmpty())
        assertTrue(env.base.phone.actions.isEmpty())
    }
}
