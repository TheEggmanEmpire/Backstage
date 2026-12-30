package com.eggman.backstage.testutil

import com.eggman.backstage.agent.PeekableContext
import com.eggman.backstage.agent.api.Source
import com.eggman.backstage.agent.api.TaskRequest
import com.eggman.backstage.exec.Executor
import com.eggman.backstage.exec.TargetKind
import com.eggman.backstage.linux.LinuxHost
import com.eggman.backstage.linux.PhoneTools
import com.eggman.backstage.tools.AgentHooks
import com.eggman.backstage.tools.LinuxAccess
import com.eggman.backstage.tools.LinuxSettings
import com.eggman.backstage.tools.LinuxTools
import com.eggman.backstage.tools.TestToolContext
import com.eggman.backstage.tools.Tool
import com.eggman.backstage.tools.ToolContext
import com.eggman.backstage.tools.ToolRegistry
import com.eggman.backstage.tools.ToolResult
import org.json.JSONObject
import org.junit.Assume.assumeTrue
import java.io.File

/** The agent's Linux tools on this machine's own bash, with [home] as the Linux home. */
class LinuxRig(val home: File, privileged: Boolean = false, vararg extra: Tool) {
    val local = LocalLinuxHost(home)
    val host: LinuxHost = if (!privileged) local else object : LinuxHost by local { override val privileged = true }
    var settings = LinuxSettings()
    val registry = ToolRegistry(LinuxTools.all(LinuxAccess({ host }, { settings })) + extra)
    val chat = File(home, "backstage/chats/chat-1")

    suspend fun call(ctx: ToolContext, name: String, vararg args: Pair<String, Any>): ToolResult =
        registry.execute(ctx, name, JSONObject().apply { args.forEach { (k, v) -> put(k, v) } })

    companion object {
        fun assumeLinux() = assumeTrue(File("/usr/bin/setsid").exists() && File("/bin/bash").exists())

        fun context(hooks: AgentHooks? = null, thread: String? = "chat-1", source: Source = Source.CHAT, phone: PhoneTools? = null,
                    services: FakeServices = FakeServices(), exec: FakeExecutor = FakeExecutor(TargetKind.PHONE)): ToolContext =
            object : ToolContext by TestToolContext(phone = exec, hooks = hooks, services = services), PeekableContext {
                override val taskRequest = TaskRequest("do it", source, attachments = thread?.let { mapOf("thread" to it) } ?: emptyMap())
                override val phoneTools = phone
                override fun peek(kind: TargetKind): Executor = exec
            }
    }
}
