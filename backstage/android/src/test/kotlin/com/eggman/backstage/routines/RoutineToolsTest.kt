package com.eggman.backstage.routines

import com.eggman.backstage.agent.api.Source
import com.eggman.backstage.exec.TargetKind
import com.eggman.backstage.testutil.Screens
import com.eggman.backstage.tools.AgentHooks
import com.eggman.backstage.tools.Args
import com.eggman.backstage.tools.RecordingHooks
import com.eggman.backstage.tools.TapTool
import com.eggman.backstage.tools.TestToolContext
import com.eggman.backstage.tools.ToolResult
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Test

class RoutineToolsTest {
    private class MemoryStore : RoutineStore {
        var raw = ""
        override val revision = MutableStateFlow(0)
        override fun list() = RoutineCodec.decode(raw)
        override suspend fun save(routine: Routine) { raw = RoutineCodec.encode(list() + routine) }
        override suspend fun edit(id: String, name: String, blanks: List<RoutineBlank>) = error("unused")
        override suspend fun delete(id: String) = error("unused")
    }

    private val store = MemoryStore()

    @After fun removeStore() = RoutineTools.install(null as RoutineStore?)

    private suspend fun call(task: RoutineTask, tool: String, ctx: TestToolContext, args: JSONObject): ToolResult =
        withContext(task) { RoutineTools.all().first { it.name == tool }.run(ctx, Args(args)) }

    /** Records one tap on [label] as the task [id] and ends it. */
    private suspend fun recordTap(id: String, label: String) {
        val ctx = TestToolContext()
        ctx.phone.capture = Screens.buttons(label)
        ctx.phone.screen()
        RoutineTools.recorder.begin(id)
        withContext(RoutineTask(id, Source.CHAT)) {
            val tap = TapTool()
            val args = Args(JSONObject().put("index", 0))
            assertFalse(RoutineTools.track(ctx, tool = tap, args = args) { tap.run(it, args) }.isError)
        }
        RoutineTools.recorder.finish(id, true)
    }

    @Test fun savedRoutinesCannotBeChangedOrRunFromRemoteOrUnnamedRules() = runTest {
        val args = Args(JSONObject().put("name", "Morning"))
        val tools = RoutineTools.all()
        assertTrue(tools.all { it.agentOnly })
        val restricted = tools.filter { it.name == "save_routine" || it.name == "run_routine" }
        for (source in listOf(Source.MCP, Source.BROADCAST, Source.RULE)) {
            withContext(RoutineTask("task", source, "Notify the user about Morning")) {
                for (tool in restricted) {
                    val result = tool.run(TestToolContext(), args)
                    assertTrue(result.isError)
                    assertTrue(result.text.contains(if (source == Source.RULE) "does not name" else "local"))
                }
            }
        }
        assertTrue(restricted.all { it.run(TestToolContext(), args).isError })
        for (named in listOf("Run routine “Morning” after the alert.", "Führe die Routine „Morning“ aus")) {
            assertNull(RoutineSourcePolicy.refusal(RoutineTask("task", Source.RULE, named), "Morning"))
        }
        assertNotNull(RoutineSourcePolicy.refusal(RoutineTask("task", Source.RULE, "Run routine Morning news."), "Morning"))
    }

    @Test fun followUpTaskSavesTheLastTaskAfterShowingEveryStep() = runTest {
        RoutineTools.install(store)
        recordTap("done", "Next")
        RoutineTools.recorder.begin("save")
        val task = RoutineTask("save", Source.CHAT)
        val refusing = RecordingHooks(approve = false)
        assertTrue(call(task, "save_routine", TestToolContext(hooks = refusing), JSONObject().put("name", "Morning")).isError)
        assertTrue(store.list().isEmpty())
        assertTrue(refusing.asked.single().contains("Tap Next"))
        assertFalse(call(task, "save_routine", TestToolContext(hooks = RecordingHooks()), JSONObject().put("name", "Morning")).isError)
        assertEquals(listOf("Open com.example", "Tap Next"), store.list().single().steps.map { it.description() })
    }

    @Test fun unclearSendIsNeitherRepeatedNorReplayedAgainInTheSameTask() = runTest {
        RoutineTools.install(store)
        recordTap("done", "Send now")
        RoutineTools.recorder.begin("run")
        val task = RoutineTask("run", Source.CHAT)
        val hooks = RecordingHooks()
        val ctx = TestToolContext(hooks = hooks)
        ctx.phone.capture = Screens.buttons("Send now")
        assertFalse(call(task, "save_routine", ctx, JSONObject().put("name", "Morning")).isError)
        hooks.asked.clear()
        ctx.phone.failTaps = true
        val first = call(task, "run_routine", ctx, JSONObject().put("name", "Morning"))
        assertTrue(first.text.contains("never repeat a send"))
        val taps = ctx.phone.actions.count { it.startsWith("click") }
        assertEquals(1, taps)
        assertEquals(1, hooks.asked.count { "Tap “Send now”" in it })
        assertTrue(call(task, "run_routine", ctx, JSONObject().put("name", "Morning")).text.contains("already ran"))
        assertEquals(taps, ctx.phone.actions.count { it.startsWith("click") })
    }

    @Test fun waivedConfirmationsDoNotCoverRoutineSteps() = runTest {
        RoutineTools.install(store)
        recordTap("done", "Send now")
        RoutineTools.recorder.begin("run")
        val task = RoutineTask("run", Source.CHAT)
        val always = mutableListOf<String>()
        val base = RecordingHooks()
        val ctx = TestToolContext(hooks = object : AgentHooks by base {
            override suspend fun confirm(action: String) = error("A waivable approval was used")
            override suspend fun confirmAlways(action: String): Boolean { always += action; return true }
        })
        ctx.phone.capture = Screens.buttons("Send now")
        assertFalse(call(task, "save_routine", ctx, JSONObject().put("name", "Morning")).isError)
        repeat(2) { n ->
            val result = call(RoutineTask("run$n", Source.CHAT), "run_routine", ctx, JSONObject().put("name", "Morning"))
            assertFalse(result.text, result.isError)
        }
        assertEquals(2, always.count { "Tap “Send now”" in it })
        assertEquals(TargetKind.PHONE, store.list().single().target)
    }
}
