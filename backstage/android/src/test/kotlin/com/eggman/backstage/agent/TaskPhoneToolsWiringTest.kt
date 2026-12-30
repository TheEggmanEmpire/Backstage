package com.eggman.backstage.agent

import com.eggman.backstage.agent.api.Source
import com.eggman.backstage.agent.api.TaskRequest
import com.eggman.backstage.agent.api.TaskStatus
import com.eggman.backstage.exec.TargetKind
import com.eggman.backstage.linux.PhoneTools
import com.eggman.backstage.testutil.Screens
import com.eggman.backstage.testutil.ScriptedLlm
import com.eggman.backstage.testutil.ScriptedLlm.Companion.call
import com.eggman.backstage.testutil.ScriptedLlm.Companion.text
import com.eggman.backstage.tools.Args
import com.eggman.backstage.tools.Schema
import com.eggman.backstage.tools.Tool
import com.eggman.backstage.tools.ToolContext
import com.eggman.backstage.tools.ToolRegistry
import com.eggman.backstage.tools.ToolResult
import kotlinx.coroutines.isActive
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TaskPhoneToolsWiringTest {
    private class Probe : Tool {
        override val name = "probe"
        override val description = "Calls phone tools"
        override val schema = Schema.obj()
        override val targets = emptySet<TargetKind>()
        val phones = mutableListOf<PhoneTools?>()
        val results = mutableListOf<String>()
        override suspend fun run(ctx: ToolContext, args: Args): ToolResult {
            val phone = ctx.phoneTools
            phones += phone
            if (args.bool("tap", false)) for ((tool, a) in listOf("get_screen" to "{}", "tap" to """{"index":0}""", "tap" to """{"index":1}""")) results += phone!!.call(ctx, tool, JSONObject(a)).text
            return ToolResult("ok")
        }
    }

    @Test fun aTasksPhoneCallsAskCountAndEndWithIt() = runTest {
        val probe = Probe()
        val fake = FakeEnv(this, ScriptedLlm(mutableListOf({ _ -> call("probe", """{"tap":true}""") }, { _ -> text("done") })))
        fake.phone.capture = Screens.buttons("OK", "Send")
        val env = object : AgentEnvironment by fake { override val registry = ToolRegistry(ToolRegistry.default().tools + probe) }
        val c = AgentControllerImpl(env, StandardTestDispatcher(testScheduler))
        val task = c.submit(TaskRequest("go", Source.CHAT))
        runCurrent()
        testScheduler.advanceTimeBy(60_000)
        runCurrent()
        val waiting = c.state.value.current!!
        assertEquals(TaskStatus.WAITING_FOR_USER, waiting.status)
        assertTrue(waiting.question!!.text, "Send" in waiting.question!!.text)
        assertEquals(1, fake.phone.actions.size)
        val names = probe.phones.single()!!.tools.map { it.name }
        assertTrue("get_screen" in names && "probe" in names)
        assertFalse("finish" in names || "spawn_subagent" in names)
        c.answer("no")
        assertEquals(TaskStatus.FAILED, task.await().status)
        assertEquals(1, fake.phone.actions.size)
        assertTrue(probe.results.last().startsWith("Not done"))
        assertFalse(probe.phones.single()!!.scope.isActive)
        assertTrue(c.transcript.value.any { it.text.startsWith("Linux: tap") })
    }

    @Test fun aSubagentHasPhoneToolsOfItsOwnThatEndWithIt() = runTest {
        val probe = Probe()
        val fake = FakeEnv(this, object : com.eggman.backstage.llm.LlmClient by ScriptedLlm(mutableListOf()) {
            override suspend fun complete(request: com.eggman.backstage.llm.LlmRequest): com.eggman.backstage.llm.LlmReply {
                val child = "You are a subagent" in request.system
                val turns = request.messages.count { it.role == com.eggman.backstage.llm.Role.ASSISTANT }
                return when {
                    child && turns == 0 -> call("probe")
                    child -> call("finish", """{"summary":"child done","success":true}""")
                    turns == 0 -> call("spawn_subagent", """{"name":"Helper","task":"probe"}""")
                    turns == 1 -> call("wait_subagents")
                    turns == 2 -> call("probe")
                    else -> text("done")
                }
            }
        })
        val env = object : AgentEnvironment by fake { override val registry = ToolRegistry(ToolRegistry.default().tools + probe) }
        val c = AgentControllerImpl(env, StandardTestDispatcher(testScheduler))
        c.submit(TaskRequest("go", Source.CHAT)).await()
        assertEquals(2, probe.phones.size)
        val (child, main) = probe.phones
        assertNotNull(child)
        assertTrue(child !== main)
        assertFalse(child!!.tools.any { it.name == "get_screen" })
        assertTrue(main!!.tools.any { it.name == "get_screen" })
    }
}
