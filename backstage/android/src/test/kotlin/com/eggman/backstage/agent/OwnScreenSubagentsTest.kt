package com.eggman.backstage.agent

import com.eggman.backstage.agent.api.SubAgentScreen
import com.eggman.backstage.agent.api.SubAgentStatus
import com.eggman.backstage.exec.Executor
import com.eggman.backstage.exec.TargetDecision
import com.eggman.backstage.exec.TargetKind
import com.eggman.backstage.testutil.FakeExecutor
import com.eggman.backstage.testutil.ScriptedLlm
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Test

class OwnScreenSubagentsTest {
    @Test fun independentScreensRunTogetherAndStoppingOneReleasesOnlyItsScreen() = runTest {
        val fake = FakeEnv(this, ScriptedLlm(mutableListOf()))
        val env = object : AgentEnvironment by fake {
            val open = mutableMapOf<String, Executor>()
            val released = mutableListOf<String>()

            override suspend fun executor(kind: TargetKind, owner: String): Executor {
                check(kind == TargetKind.HIDDEN)
                return open.getOrPut(owner) {
                    FakeExecutor(kind = kind).also { it.capture = it.capture.copy(displayId = 20 + open.size) }
                }
            }

            override suspend fun releaseHidden(owner: String) {
                open.remove(owner)
                released += owner
            }
        }
        val firstReached = CompletableDeferred<Executor>()
        val secondReached = CompletableDeferred<Executor>()
        val finishSecond = CompletableDeferred<Unit>()
        val manager = SubAgentManager(
            scope = this,
            defaultMaxActions = 2,
            openOwnScreen = { env.executor(TargetKind.HIDDEN, it) },
            releaseOwnScreen = env::releaseHidden,
            run = { child ->
                val ctx = TaskToolContext(env, null, TargetDecision(TargetKind.HIDDEN, false, ""),
                    screenOwner = requireNotNull(child.screenOwner)) {}
                val screen = ctx.executor(null)
                if (child.name == "First") {
                    firstReached.complete(screen)
                    kotlinx.coroutines.awaitCancellation()
                }
                secondReached.complete(screen)
                finishSecond.await()
                LoopOutcome(true, "Done", 0, EndReason.FINISHED)
            },
        )
        val first = manager.spawn("First", "Open an app", SubAgentScreen.OWN, null)
        val second = manager.spawn("Second", "Open a different app", SubAgentScreen.OWN, null)
        withTimeout(1_000L) { assertNotEquals(firstReached.await().displayId, secondReached.await().displayId) }
        assertTrue(manager.stop(first.id))
        assertEquals(SubAgentStatus.STOPPED, manager.await(listOf(first.id), 1_000).single().status)
        assertEquals(listOf(first.screenOwner), env.released)
        assertTrue(second.screenOwner in env.open)
        finishSecond.complete(Unit)
        assertEquals(SubAgentStatus.SUCCEEDED, manager.await(listOf(second.id), 1_000).single().status)
        assertEquals(listOf(first.screenOwner, second.screenOwner), env.released)
    }

    @Test fun crashingOwnScreenSubagentReleasesItsScreen() = runTest {
        val released = mutableListOf<String>()
        val manager = SubAgentManager(this, 2, run = { error("Test crash") },
            openOwnScreen = {}, releaseOwnScreen = { released += it })
        val child = manager.spawn("First", "Open an app", SubAgentScreen.OWN, null)
        assertEquals(SubAgentStatus.FAILED, manager.await(listOf(child.id), 1_000).single().status)
        assertEquals(listOf(child.screenOwner), released)
    }

    @Test fun unavailableHiddenScreenRejectsTheSpawnBeforeRunningTheChild() = runTest {
        val manager = SubAgentManager(this, 2, run = { error("child started") },
            openOwnScreen = { error("The display was refused.") })
        val failure = runCatching { manager.spawn("First", "Open an app", SubAgentScreen.OWN, null) }.exceptionOrNull()
        assertEquals("The display was refused.", failure?.message)
        assertTrue(manager.views().isEmpty())
    }

    @Test fun hiddenToolContextAppliesPhoneAndDesktopGatesToExplicitArguments() = runTest {
        val fake = FakeEnv(this, ScriptedLlm(mutableListOf()))
        val ctx = TaskToolContext(fake, null, TargetDecision(TargetKind.HIDDEN, false, "")) {}
        assertTrue(runCatching { ctx.executor(TargetKind.PHONE) }.isFailure)
        assertTrue(runCatching { ctx.executor(TargetKind.DESKTOP) }.isFailure)
        assertEquals(TargetKind.HIDDEN, ctx.currentTarget)
    }
}
