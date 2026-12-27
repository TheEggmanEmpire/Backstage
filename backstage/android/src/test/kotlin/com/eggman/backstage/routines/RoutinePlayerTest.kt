package com.eggman.backstage.routines

import com.eggman.backstage.agent.ExecutionLease
import com.eggman.backstage.exec.Box
import com.eggman.backstage.exec.TargetKind
import com.eggman.backstage.testutil.FakeExecutor
import com.eggman.backstage.testutil.Screens
import com.eggman.backstage.exec.Executor
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class RoutinePlayerTest {
    private val pkg = "com.example"
    private val id = "935cbf93-fb7d-4202-9ba7-d7cae2a6e136"

    private fun routine(vararg steps: RoutineStep) = Routine(id, "Morning", TargetKind.PHONE, steps.toList(), createdBy = "CHAT")
    private suspend fun FakeExecutor.selector() = screen().let { RoutineElement.from(it, it.elements.first()) }

    @Test fun matcherRejectsTiesAndDoesNotUseAnIdenticallyNamedRowIdAlone() = runTest {
        val exec = FakeExecutor(capture = Screens.buttons("Next", "Next"))
        val first = exec.selector()
        assertEquals(RoutineMatcher.Match.Ambiguous, RoutineMatcher.find(first, exec.screen()))
        exec.capture = Screens.app(Screens.node("Someone else", cls = "android.widget.Button",
            b = Box(10, 10, 100, 100), id = "row", clickable = true))
        assertEquals(RoutineMatcher.Match.Missing, RoutineMatcher.find(first.copy(resourceId = "row"), exec.screen()))
    }

    @Test fun replaysLaunchScrollTapAndWaitUnderOneLease() = runTest {
        val exec = FakeExecutor(capture = Screens.buttons("Contact"))
        val contact = exec.selector()
        exec.capture = Screens.app(pkg = "com.launcher")
        exec.onAction = { action ->
            when (action) {
                "launch $pkg" -> exec.capture = Screens.buttons("Other")
                "scroll down" -> exec.capture = Screens.buttons("Contact")
            }
        }
        val confirmations = mutableListOf<String>()
        val steps = mutableListOf<Int>()
        val player = RoutinePlayer({ requested ->
            assertEquals(TargetKind.PHONE, requested)
            assertTrue(ExecutionLease.held)
            exec
        }, { confirmations += it; true }, { number, _ ->
            assertNull(ExecutionLease.direct { "should not acquire" })
            steps += number
        })
        val result = player.play(routine(
            RoutineStep("com.launcher", RoutineAction.OpenApp(pkg), pkg),
            RoutineStep(pkg, RoutineAction.ScrollUntil(contact, "down", 2), pkg),
            RoutineStep(pkg, RoutineAction.Tap(contact), pkg),
            RoutineStep(pkg, RoutineAction.WaitFor(contact), pkg),
        ))
        assertEquals(RoutineResult.Completed(4), result)
        assertEquals(listOf(1, 2, 3, 4), steps)
        assertEquals(listOf("launch $pkg", "scroll down", "click [0] Contact"), exec.actions)
        assertTrue(confirmations.isEmpty())
        assertFalse(ExecutionLease.held)
    }

    @Test fun stopsAtFirstMismatchAndDescribesCompletedAndRemainingSteps() = runTest {
        val exec = FakeExecutor(capture = Screens.buttons("Next"))
        val next = exec.selector()
        exec.onAction = { exec.capture = Screens.app(pkg = "com.other") }
        val result = RoutinePlayer({ exec }, { true }).play(routine(
            RoutineStep(pkg, RoutineAction.Tap(next)),
            RoutineStep(pkg, RoutineAction.Key("back")),
            RoutineStep(pkg, RoutineAction.Key("enter")),
        )) as RoutineResult.Stopped
        assertEquals(2, result.step)
        assertTrue(result.reason.contains("com.other"))
        assertTrue(result.agentPrompt.orEmpty().contains("1. \"Tap Next\""))
        assertTrue(result.agentPrompt.orEmpty().contains("3. \"Press enter\""))
        assertEquals(1, exec.actions.size)
    }

    @Test fun asksOnEverySensitiveActionAndNeverRetriesAnUnverifiedDispatch() = runTest {
        val exec = FakeExecutor(capture = Screens.buttons("Send now"))
        val send = exec.selector()
        val confirmation = mutableListOf<String>()
        val player = RoutinePlayer({ exec }, { confirmation += it; true })
        val replay = routine(RoutineStep(pkg, RoutineAction.Tap(send)), RoutineStep(pkg, RoutineAction.Tap(send)))
        assertEquals(RoutineResult.Completed(2), player.play(replay))
        assertEquals(2, confirmation.size)
        exec.failTaps = true
        val stopped = player.play(replay) as RoutineResult.Stopped
        assertEquals(1, stopped.step)
        assertTrue(stopped.actionMayHaveRun)
        assertEquals(3, exec.actions.size)
        assertEquals(3, confirmation.size)
    }

    @Test fun playBuildRefusesShellKeysAndHiddenTargets() = runTest {
        val exec = FakeExecutor(capture = Screens.buttons("Next"))
        val player = RoutinePlayer({ exec }, { error("Should fail before asking") }, playDistribution = true)
        val key = player.play(routine(RoutineStep(pkg, RoutineAction.Key("ctrl+l")))) as RoutineResult.Stopped
        assertTrue(key.reason.contains("shell input"))
        val hidden = player.play(routine(RoutineStep(pkg, RoutineAction.Key("back"))).copy(target = TargetKind.HIDDEN))
            as RoutineResult.Stopped
        assertTrue(hidden.reason.contains("unavailable"))
        assertTrue(exec.actions.isEmpty())
    }

    @Test fun changingScreenDuringApprovalWithholdsTheTap() = runTest {
        val exec = FakeExecutor(capture = Screens.buttons("Pay now"))
        val pay = exec.selector()
        val result = RoutinePlayer({ exec }, {
            exec.capture = Screens.app(pkg = "com.other")
            true
        }).play(routine(RoutineStep(pkg, RoutineAction.Tap(pay)))) as RoutineResult.Stopped
        assertFalse(result.actionMayHaveRun)
        assertTrue(exec.actions.isEmpty())
    }

    private fun row(text: String, id: String = "com.example:id/row", checkable: Boolean = false, checked: Boolean = false) =
        Screens.node(text, cls = "android.widget.Button", b = Box(0, 200, 1080, 330), id = id, clickable = true)
            .copy(checkable = checkable, checked = checked)

    @Test fun unlabelledRecordingNeverTapsALabelledControlWithTheSameId() = runTest {
        val exec = FakeExecutor(capture = Screens.app(row("")))
        val unlabelled = exec.selector()
        assertTrue(RoutineMatcher.find(unlabelled, exec.screen()) is RoutineMatcher.Match.Found)
        exec.capture = Screens.app(row("Delete everything"))
        assertEquals(RoutineMatcher.Match.Missing, RoutineMatcher.find(unlabelled, exec.screen()))
    }

    @Test fun toggleAlreadyInTheWantedStateIsNotFlippedBack() = runTest {
        val exec = FakeExecutor(capture = Screens.app(row("Wi-Fi", checkable = true)))
        val off = exec.selector()
        exec.capture = Screens.app(row("Wi-Fi", checkable = true, checked = true))
        val result = RoutinePlayer({ exec }, { true }).play(routine(RoutineStep(pkg, RoutineAction.Tap(off)))) as RoutineResult.Stopped
        assertTrue(exec.actions.isEmpty())
        assertFalse(result.actionMayHaveRun)
    }

    @Test fun approvalGivenFromAnotherWindowContinuesOnceTheScreenIsBack() = runTest {
        val screen = Screens.buttons("Send now")
        val exec = FakeExecutor(capture = screen)
        val send = exec.selector()
        val result = RoutinePlayer({ exec }, {
            exec.capture = Screens.app(pkg = "com.android.systemui")
            backgroundScope.launch { delay(3_000); exec.capture = screen }
            true
        }).play(routine(RoutineStep(pkg, RoutineAction.Tap(send), pkg)))
        assertEquals(RoutineResult.Completed(1), result)
        assertEquals(1, exec.actions.size)
    }

    @Test fun refusedStepIsNotRunAndEndsTheReplay() = runTest {
        val exec = FakeExecutor(capture = Screens.buttons("Send now"))
        val send = exec.selector()
        val result = RoutinePlayer({ exec }, { false }).play(routine(
            RoutineStep(pkg, RoutineAction.Tap(send)), RoutineStep(pkg, RoutineAction.Key("back")))) as RoutineResult.Stopped
        assertTrue(result.declined)
        assertEquals(1, result.step)
        assertTrue(exec.actions.isEmpty())
    }

    @Test fun stopDuringApprovalDispatchesNothingAndReleasesTheLease() = runTest {
        val exec = FakeExecutor(capture = Screens.buttons("Pay now"))
        val pay = exec.selector()
        val job = launch { RoutinePlayer({ exec }, { awaitCancellation() }).play(routine(RoutineStep(pkg, RoutineAction.Tap(pay)))) }
        runCurrent()
        assertTrue(ExecutionLease.held)
        job.cancelAndJoin()
        assertTrue(exec.actions.isEmpty())
        assertFalse(ExecutionLease.held)
    }

    @Test fun stopWhileTheScreenIsReadDispatchesNothing() = runTest {
        val fake = FakeExecutor(capture = Screens.buttons("Next"))
        val next = fake.selector()
        lateinit var job: Job
        val exec = object : Executor by fake {
            override suspend fun observe() = fake.observe().also { job.cancel() }
        }
        job = launch(start = CoroutineStart.LAZY) { RoutinePlayer({ exec }, { true }).play(routine(RoutineStep(pkg, RoutineAction.Tap(next)))) }
        job.join()
        assertTrue(job.isCancelled)
        assertTrue(fake.actions.isEmpty())
    }

    @Test fun pauseHoldsTheReplayBetweenSteps() = runTest {
        val exec = FakeExecutor(capture = Screens.buttons("Next"))
        val next = exec.selector()
        val resumed = CompletableDeferred<Unit>()
        val result = async {
            RoutinePlayer({ exec }, { true }, { step, _ -> if (step == 2) resumed.await() })
                .play(routine(RoutineStep(pkg, RoutineAction.Tap(next)), RoutineStep(pkg, RoutineAction.Tap(next))))
        }
        advanceTimeBy(60_000)
        assertEquals(1, exec.actions.size)
        resumed.complete(Unit)
        assertEquals(RoutineResult.Completed(2), result.await())
        assertEquals(2, exec.actions.size)
    }

    @Test fun fieldThatBecamePrivateIsNotTypedInto() = runTest {
        fun field(hint: String) = Screens.app(Screens.node(cls = "android.widget.EditText", b = Box(0, 200, 1080, 330),
            id = "com.example:id/input", desc = "Input", editable = true, hint = hint, focused = true))
        val exec = FakeExecutor(capture = field("Name"))
        val input = exec.selector()
        val replay = routine(RoutineStep(pkg, RoutineAction.Type(input, "Alice")))
        assertEquals(RoutineResult.Completed(1), RoutinePlayer({ exec }, { true }).play(replay))
        exec.actions.clear()
        exec.capture = field("Verification code")
        assertTrue(RoutinePlayer({ exec }, { true }).play(replay) is RoutineResult.Stopped)
        assertTrue(exec.actions.isEmpty())
    }

    @Test fun linkIsConfirmedWithItsFilledAddressAndOpensFromAnyScreen() = runTest {
        val exec = FakeExecutor(capture = Screens.app(pkg = "com.other"))
        val asked = mutableListOf<String>()
        val replay = routine(RoutineStep("com.launcher", RoutineAction.OpenUrl("https://example.com/?q={what}")))
            .copy(blanks = listOf(RoutineBlank("what")))
        val result = RoutinePlayer({ exec }, { asked += it; true }).play(replay, mapOf("what" to "a&b"))
        assertEquals(RoutineResult.Completed(1), result)
        assertTrue(asked.single().contains("https://example.com/?q=a%26b"))
    }

    private fun twoApps() = routine(
        RoutineStep("com.launcher", RoutineAction.OpenApp("com.first"), "com.first"),
        RoutineStep("com.first", RoutineAction.OpenApp("com.second"), "com.second"),
    ).copy(target = TargetKind.HIDDEN)

    @Test fun anotherAppOpensOnItsOwnPerAppScreen() = runTest {
        val first = FakeExecutor(kind = TargetKind.HIDDEN, capture = Screens.app(pkg = "com.launcher"))
        first.onAction = { first.capture = Screens.app(pkg = "com.first") }
        val second = FakeExecutor(kind = TargetKind.HIDDEN, capture = Screens.app(pkg = "com.launcher"))
        second.onAction = { second.capture = Screens.app(pkg = "com.second") }
        val chosen = mutableListOf<String?>()
        val result = RoutinePlayer({ first }, { true }, launchScreen = { chosen += it.opens { null }; second }).play(twoApps())
        assertEquals(RoutineResult.Completed(2), result)
        assertEquals(listOf<String?>("com.second"), chosen)
        assertEquals(listOf("launch com.first"), first.actions)
        assertEquals(listOf("launch com.second"), second.actions)
    }

    @Test fun anAppThatWasAlreadyOpenOnItsScreenIsFoundThere() = runTest {
        val first = FakeExecutor(kind = TargetKind.HIDDEN, capture = Screens.app(pkg = "com.first"))
        val second = FakeExecutor(kind = TargetKind.HIDDEN, capture = Screens.app(pkg = "com.second"))
        // Recorded with both apps open: each step has its own app in front from the start.
        val routine = routine(
            RoutineStep("com.first", RoutineAction.OpenApp("com.first"), "com.first"),
            RoutineStep("com.second", RoutineAction.OpenApp("com.second"), "com.second"),
        ).copy(target = TargetKind.HIDDEN)
        assertEquals(RoutineResult.Completed(2), RoutinePlayer({ first }, { true }, launchScreen = { second }).play(routine))
        assertEquals(listOf("launch com.second"), second.actions)
    }

    @Test fun startsWhereTheFirstStepWasRecorded() {
        assertEquals("com.first", twoApps().startApp { null })
        assertEquals("com.browser", routine(RoutineStep("com.launcher", RoutineAction.OpenUrl("https://example.com"))).startApp { "com.browser" })
        assertEquals(pkg, routine(RoutineStep(pkg, RoutineAction.Key("back")), RoutineStep(pkg, RoutineAction.OpenApp("com.second"))).startApp { null })
    }
}
