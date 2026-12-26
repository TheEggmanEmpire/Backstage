package com.eggman.backstage.routines

import com.eggman.backstage.agent.AgentControllerImpl
import com.eggman.backstage.agent.ExecutionLease
import com.eggman.backstage.agent.FakeEnv
import com.eggman.backstage.agent.api.TaskStatus
import com.eggman.backstage.exec.TargetKind
import com.eggman.backstage.testutil.ScriptedLlm
import com.eggman.backstage.testutil.Screens
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.*
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class RoutineReplayTaskTest {
    private val pkg = "com.example"
    private val id = "935cbf93-fb7d-4202-9ba7-d7cae2a6e136"

    private inner class Fixture(scope: TestScope, label: String, steps: Int) {
        val env = FakeEnv(scope, ScriptedLlm(mutableListOf())).also { it.phone.capture = Screens.buttons(label) }
        val controller = AgentControllerImpl(env, StandardTestDispatcher(scope.testScheduler))
        val current get() = controller.state.value.current!!

        init {
            val tap = RoutineAction.Tap(RoutineElement(label, "", "Button", "", pkg))
            val routine = Routine(id, "Morning", TargetKind.PHONE, List(steps) { RoutineStep(pkg, tap) }, createdBy = "CHAT")
            RoutineTools.install(object : RoutineStore {
                override val revision = MutableStateFlow(0)
                override fun list() = listOf(routine)
                override suspend fun save(routine: Routine) = error("unused")
                override suspend fun edit(id: String, name: String, blanks: List<RoutineBlank>) = error("unused")
                override suspend fun delete(id: String) = error("unused")
            })
        }

        fun start() = controller.submitRoutine(RoutineRunRequest(id))
    }

    @After fun removeStore() = RoutineTools.install(null as RoutineStore?)

    @Test fun replayRunsWithoutAModelAndIsKeptInHistory() = runTest {
        val f = Fixture(this, "Next", 2)
        val launch = f.start()
        advanceUntilIdle()
        assertEquals(TaskStatus.SUCCEEDED, launch.task.await().status)
        assertEquals(RoutineResult.Completed(2), launch.result.await())
        assertEquals(2, f.env.phone.actions.size)
        assertTrue(f.env.configs.isEmpty())
        assertEquals("Run routine “Morning”", f.env.history.list(5).single().snapshot.request.prompt)
    }

    @Test fun stopEndsAReplayThatWaitsForApproval() = runTest {
        val f = Fixture(this, "Pay now", 1)
        val launch = f.start()
        advanceTimeBy(1_000)
        assertEquals(TaskStatus.WAITING_FOR_USER, f.current.status)
        // Only the phone's own UI can approve a step.
        f.controller.answer("approve")
        advanceTimeBy(1_000)
        assertTrue(f.env.phone.actions.isEmpty())
        f.controller.cancel(launch.task.id)
        advanceUntilIdle()
        assertEquals(TaskStatus.CANCELLED, launch.task.await().status)
        assertTrue(f.env.phone.actions.isEmpty())
        assertFalse(ExecutionLease.held)
    }

    @Test fun pauseHoldsTheNextStep() = runTest {
        val f = Fixture(this, "Pay now", 2)
        val launch = f.start()
        advanceTimeBy(1_000)
        assertTrue(f.controller.pause())
        assertTrue(f.controller.answerFromUi("approve", launch.task.id, f.current.question!!.text))
        advanceTimeBy(60_000)
        assertEquals(1, f.env.phone.actions.size)
        assertEquals(TaskStatus.RUNNING, f.current.status)
        f.controller.resume()
        advanceTimeBy(1_000)
        // The second identical step asks again.
        assertTrue(f.controller.answerFromUi("approve", launch.task.id, f.current.question!!.text))
        advanceUntilIdle()
        assertEquals(RoutineResult.Completed(2), launch.result.await())
        assertEquals(2, f.env.phone.actions.size)
    }
}
