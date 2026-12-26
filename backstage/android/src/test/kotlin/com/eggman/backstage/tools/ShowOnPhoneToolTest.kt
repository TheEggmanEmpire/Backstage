package com.eggman.backstage.tools

import android.content.Intent
import android.graphics.Bitmap
import com.eggman.backstage.agent.api.PlanStep
import com.eggman.backstage.exec.Executor
import com.eggman.backstage.exec.HiddenExecutor
import com.eggman.backstage.exec.TargetKind
import com.eggman.backstage.host.DesktopTask
import com.eggman.backstage.host.HiddenScreen
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ShowOnPhoneToolTest {
    private class Screen(var tasks: List<DesktopTask>?) : HiddenScreen {
        val moved = mutableListOf<Int>()
        override val owner = "main"
        override val displayId = 9
        override val width = 1080
        override val height = 2400
        override val densityDpi = 420
        override var open = true
        override suspend fun captureFrame(): Bitmap? = null
        override suspend fun tap(x: Float, y: Float) = true
        override suspend fun longPress(x: Float, y: Float, durationMs: Long) = true
        override suspend fun swipe(x1: Float, y1: Float, x2: Float, y2: Float, durationMs: Long) = true
        override suspend fun key(keyCode: Int, metaState: Int) = true
        override suspend fun typeText(text: String) = true
        override fun launchRefusal(packageName: String): String? = null
        override fun launchPackage(packageName: String) = true
        override fun launchIntent(intent: Intent) = true
        override fun tasks() = tasks
        override suspend fun showOnPhone(taskId: Int): Boolean { moved += taskId; return true }
        override suspend fun close() { open = false }
    }

    private class User(private val approve: Boolean, private val onAsk: () -> Unit = {}) : AgentHooks {
        val asked = mutableListOf<String>()
        override fun onPlan(steps: List<PlanStep>) = Unit
        override suspend fun ask(question: String, choices: List<String>): String? = null
        override suspend fun confirm(action: String) = error("this question can be waived")
        override fun onFinish(summary: String, success: Boolean) = Unit
        override suspend fun confirmAlways(action: String): Boolean { asked += action; onAsk(); return approve }
    }

    private fun app(id: Int, name: String) = DesktopTask(id, "app.$id", name, 9, visible = true)

    private fun run(screen: Screen, user: User?): ToolResult = runBlocking {
        val exec = HiddenExecutor(screen, setOf("own"))
        val ctx = object : ToolContext {
            override val currentTarget = TargetKind.HIDDEN
            override suspend fun executor(kind: TargetKind?): Executor = exec
            override fun switchTarget(kind: TargetKind) = Unit
            override val services: DeviceServices get() = error("unused")
            override val hooks: AgentHooks? = user
            override val visionEnabled = false
            override val autoScreenshot = false
        }
        ShowOnPhoneTool().run(ctx, Args(JSONObject()))
    }

    @Test fun movesTheAppOnlyAfterTheUserApproved() {
        val screen = Screen(listOf(app(3, "Bank")))
        val user = User(approve = true)
        assertFalse(run(screen, user).isError)
        assertEquals(listOf(3), screen.moved)
        assertTrue(user.asked.single().contains("Bank"))
    }

    @Test fun aRefusalOrAMissingUserLeavesTheAppHidden() {
        for (user in listOf(User(approve = false), null)) {
            val screen = Screen(listOf(app(3, "Bank")))
            assertTrue(run(screen, user).isError)
            assertTrue(screen.moved.isEmpty())
        }
    }

    @Test fun anotherAppInFrontDuringTheQuestionIsNotMoved() {
        val screen = Screen(listOf(app(3, "Bank")))
        val user = User(approve = true) { screen.tasks = listOf(app(4, "Mail"), app(3, "Bank")) }
        assertTrue(run(screen, user).isError)
        assertTrue(screen.moved.isEmpty())
    }

    @Test fun aClosedScreenAnswersEveryActionWithAReason() = runBlocking {
        val screen = Screen(emptyList()).apply { open = false }
        val exec = HiddenExecutor(screen, setOf("own"))
        for (result in listOf(exec.tap(1f, 1f), exec.swipe(1f, 1f, 2f, 2f, 100), exec.key("back"), exec.setText(null, "x"), exec.scrollElement(null, "down"))) {
            assertFalse(result.ok)
            assertTrue(result.message, result.message.contains("closed"))
        }
    }
}
