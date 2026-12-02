package com.eggman.backstage.mcp

import com.eggman.backstage.agent.AgentControllerImpl
import com.eggman.backstage.agent.FakeEnv
import com.eggman.backstage.testutil.ScriptedLlm
import com.eggman.backstage.testutil.ScriptedLlm.Companion.text
import com.eggman.backstage.testutil.script
import com.eggman.backstage.tools.ToolRegistry
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** An MCP server without device control serves only assistant tools and refuses every screen, app or desktop tool. */
class McpWithoutDeviceControlTest {
    @Test fun onlyAssistantToolsAreListedAndDeviceToolsAreRefused() = runTest {
        val env = FakeEnv(this, ScriptedLlm(script(text("done"))))
        val c = AgentControllerImpl(env, StandardTestDispatcher(testScheduler))
        val tools = BackstageMcpTools({ c }, env, deviceControl = false)
        env.settings.mcpExtendedTools = true
        env.settings.mcpEnabledTools = setOf("execute_task", "get_screen_state", "get_device_status", "wake_device")

        val listed = tools.tools()
        val names = listed.map { it.name }
        assertEquals(listOf("execute_task", "get_device_status"), names.take(2))
        assertFalse("get_screen_state" in names || "wake_device" in names)
        assertTrue(names.none { n -> env.registry[n]?.let(ToolRegistry::operatesDevice) == true })
        assertTrue("web_search" in names)
        val executeTask = listed.first { it.name == "execute_task" }
        assertTrue(executeTask.description.contains("does not operate apps or the screen"))
        assertFalse(executeTask.inputSchema.getJSONObject("properties").has("target"))

        for (name in listOf("tap", "get_screen", "launch_app", "desktop_launch_app", "get_screen_state", "wake_device")) {
            val refused = runCatching { tools.call(name, JSONObject()) }.exceptionOrNull()
            assertTrue(name, refused is McpInvalidParams)
            assertEquals(ToolRegistry.deviceControlUnavailable(name), refused!!.message)
        }
    }
}
