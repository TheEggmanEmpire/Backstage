package com.eggman.backstage.linux

import com.eggman.backstage.agent.ScreenTurns
import com.eggman.backstage.exec.TargetKind
import com.eggman.backstage.testutil.FakeExecutor
import com.eggman.backstage.testutil.LinuxRig
import com.eggman.backstage.testutil.Screens
import com.eggman.backstage.tools.Args
import com.eggman.backstage.tools.RecordingHooks
import com.eggman.backstage.tools.Schema
import com.eggman.backstage.tools.SensitiveActionGuard
import com.eggman.backstage.tools.Tool
import com.eggman.backstage.tools.ToolContext
import com.eggman.backstage.tools.ToolRegistry
import com.eggman.backstage.tools.ToolResult
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.rules.Timeout
import java.io.File
import java.net.InetAddress
import java.net.Socket

class PhoneCommandsTest {
    @get:Rule val folder = TemporaryFolder()
    /** A command that never starts must fail its test instead of holding up all others. */
    @get:Rule val limit: Timeout = Timeout.seconds(120)

    private class EchoTool : Tool {
        override val name = "echo_args"
        override val description = "Repeats its arguments. For tests."
        override val schema = Schema.obj("text" to Schema.str("Any text"), "count" to Schema.int("A number"), "on" to Schema.bool("A switch"),
            "items" to Schema.arr("A list", Schema.str("One")), required = listOf("text"))
        override val targets = emptySet<TargetKind>()
        val calls = java.util.concurrent.CopyOnWriteArrayList<JSONObject>()
        val contexts = java.util.concurrent.CopyOnWriteArrayList<ToolContext>()
        override suspend fun run(ctx: ToolContext, args: Args): ToolResult {
            calls += args.json
            contexts += ctx
            return if (args.optString("text") == "fail") ToolResult.error("It failed") else ToolResult("got ${args.optString("text")}")
        }
    }

    private class SlowTool : Tool {
        override val name = "slow"
        override val description = "Never ends"
        override val schema = Schema.obj()
        override val targets = emptySet<TargetKind>()
        @Volatile var state = "idle"
        override suspend fun run(ctx: ToolContext, args: Args): ToolResult {
            state = "running"
            try { awaitCancellation() } finally { state = "ended" }
        }
    }

    private val echo = EchoTool()
    private val slow = SlowTool()
    private val hooks = RecordingHooks()
    private val exec = FakeExecutor(TargetKind.PHONE, Screens.buttons("OK", "Send"))
    private val task = CoroutineScope(Dispatchers.Default + Job())
    private val rig by lazy { LinuxRig(folder.newFolder("home"), false, echo, slow).apply { settings = settings.copy(autoApprove = true) } }
    private val registry by lazy { ToolRegistry(ToolRegistry.default().tools.filter { !it.name.startsWith("linux_") } + rig.registry.tools) }
    private var actions = Int.MAX_VALUE
    private var share = true
    private val phone by lazy {
        TaskPhoneTools(task, registry, ToolRegistry.Availability(desktop = false), SensitiveActionGuard(true, false), { actions-- > 0 }, share = { share })
    }
    private val ctx by lazy { LinuxRig.context(hooks, phone = phone, exec = exec) }

    private suspend fun sh(command: String, context: ToolContext = ctx) = rig.call(context, "linux_shell", "command" to command)

    @Before fun linuxOnly() = LinuxRig.assumeLinux()
    @After fun end() = runBlocking { task.coroutineContext[Job]!!.cancelAndJoin(); LinuxJobs.shared.stopAll("chat-1") }

    @Test fun argumentsArriveExactly() = runBlocking {
        val all = (1..127).map { it.toChar() }.joinToString("")
        val texts = listOf("a b", "it's \"quoted\" \\ \\n \\u0041 &", "line\nbreak\ttab\r", "ünï 日本 😀 \u2028", "-n", "--image", "=a=b=", "\$HOME `id` \$(id)", "%s %d", "* ?", "", all)
        texts.forEachIndexed { i, text ->
            val r = sh("phone echo_args text=${LinuxShell.quote(text)}")
            assertFalse(r.text, r.isError)
            assertEquals(text, echo.calls[i].getString("text"))
        }
    }

    @Test fun textArgumentsBecomeWhatTheToolExpects() = runBlocking {
        assertFalse(sh("phone echo_args text=12 count=7 on=true items='[\"a\", \"b\"]'").isError)
        val args = echo.calls.single()
        assertEquals("12", args.get("text"))
        assertEquals(7L, args.getLong("count"))
        assertEquals(true, args.get("on"))
        assertEquals("b", (args.get("items") as JSONArray).get(1))
        listOf("count=x" to "whole number", "on=maybe" to "true or false", "items=a" to "JSON", "txet=1" to "no argument “txet”").forEach { (arg, problem) ->
            val r = sh("phone echo_args $arg")
            assertTrue("$arg: ${r.text}", r.isError && problem in r.text)
        }
        assertEquals(1, echo.calls.size)
    }

    @Test fun jsonComesFromAnArgumentOrStandardInput() = runBlocking {
        assertFalse(sh("phone echo_args '{\"text\": \"x \\u00fc\", \"count\": 2}'").isError)
        assertFalse(sh("phone echo_args - <<'END'\n{\"text\": \"from\\nstdin\"}\nEND").isError)
        assertEquals("x ü", echo.calls[0].getString("text"))
        assertEquals("from\nstdin", echo.calls[1].getString("text"))
        listOf("'{\"text\": '", "'{} {}'", "'{}' text=a", "text=\$'\\xff'", "word").forEach { assertTrue(it, sh("phone echo_args $it").isError) }
        assertEquals(2, echo.calls.size)
    }

    @Test fun answersAndExitCodesReachTheScript() = runBlocking {
        val r = sh("a=\$(phone echo_args text=ok); echo \"[\$a] \$?\"; phone echo_args text=fail 2>/dev/null; echo \"code \$?\"; phone nothing; echo \"code \$?\"")
        assertTrue(r.text, "[got ok] 0\ncode 1\n" in r.text)
        assertTrue(r.text, "no phone function “nothing”" in r.text && r.text.endsWith("code 1"))
    }

    @Test fun everyCallHasTheContextOfTheCommand() = runBlocking {
        sh("phone echo_args text=a; phone echo_args text=b")
        assertEquals(2, echo.contexts.size)
        assertTrue(echo.contexts.all { it === ctx })
    }

    @Test fun listAndHelpShowTheTasksToolsOnly() = runBlocking {
        val list = sh("phone list").text.lines().drop(1).map { it.substringBefore(' ') }
        assertEquals(phone.tools.map { it.name }.sorted(), list)
        assertTrue("echo_args" in list && "get_screen" in list && "launch_app" in list)
        assertFalse(list.any { it.startsWith("linux_") || it.startsWith("omp_") || it.startsWith("desktop_") })
        listOf("finish", "ask_user", "act_sequence", "spawn_subagent", "message_parent", "update_plan").forEach { assertFalse(it, it in list) }
        val help = sh("phone help echo_args").text
        assertTrue(help, "text (string, required): Any text" in help && "count (integer): A number" in help)
        assertTrue(sh("phone help finish").isError)
        assertTrue(sh("phone linux_shell command=true").isError)
        assertTrue("key=value" in sh("phone").text)
    }

    @Test fun aTapThatSendsAsksAndARefusalStopsTheOtherCalls() = runBlocking {
        hooks.approve = false
        val r = sh("phone get_screen >/dev/null; phone tap index=0 >/dev/null; phone tap index=1; phone tap index=0; phone echo_args text=x")
        assertEquals(1, hooks.asked.size)
        assertTrue(hooks.asked.single(), "Send" in hooks.asked.single())
        assertEquals(1, exec.actions.size)
        assertTrue(r.text, "did not approve" in r.text && "refused an earlier call" in r.text)
        assertEquals(0, echo.calls.size)
    }

    @Test fun sendingTypedTextAsksHoweverSubmitIsWritten() = runBlocking {
        hooks.approve = false
        exec.capture = Screens.app(Screens.node("Message", cls = "android.widget.EditText", b = com.eggman.backstage.exec.Box(0, 0, 500, 100), editable = true))
        for (submit in listOf("true", "\"yes\"", "\"1\"", "1")) {
            hooks.asked.clear()
            phone.call(ctx, "get_screen", org.json.JSONObject())
            val r = phone.call(ctx, "type_text", org.json.JSONObject("{\"index\":0,\"text\":\"hi\",\"submit\":$submit}"))
            assertTrue("$submit: ${r.text}", r.isError && hooks.asked.size == 1)
        }
        assertTrue(exec.actions.isEmpty())
    }

    @Test fun aCommandThatUsedTheScreenEndsWithItsListing() = runBlocking {
        assertTrue(sh("phone get_screen >/dev/null").text.contains("The command used the screen. It shows:"))
        assertFalse(sh("phone echo_args text=a").text.contains("used the screen"))
    }

    @Test fun theActionLimitCoversPhoneCalls() = runBlocking {
        actions = 1
        val r = sh("phone get_screen >/dev/null; phone tap index=0 >/dev/null; phone tap index=0; phone echo_args text=x")
        assertEquals(1, exec.actions.size)
        assertTrue("action limit" in r.text && "got x" in r.text)
    }

    @Test fun anElementIsOnlyUsedFromTheCommandsOwnLookAtASharedScreen() = runBlocking {
        val turns = ScreenTurns()
        val shared = object : ToolContext by ctx, com.eggman.backstage.agent.PeekableContext {
            override val screenTurns = turns
            override fun peek(kind: TargetKind) = exec
        }
        exec.screen()
        assertTrue("used by someone else" in sh("phone tap index=0", shared).text)
        assertEquals(0, exec.actions.size)
        assertFalse(sh("phone get_screen >/dev/null && phone tap index=0", shared).isError)
        assertEquals(1, exec.actions.size)
    }

    @Test fun picturesAreSavedToAFile() = runBlocking {
        val r = sh("phone screenshot --image 'my shot.jpg' && cat 'my shot.jpg'")
        assertTrue(r.text, "Image: my shot.jpg\nIMG" in r.text)
        val path = Regex("Image: (\\S+\\.jpg)").find(sh("cd /; phone screenshot").text)!!.groupValues[1]
        assertTrue(path.startsWith(rig.chat.path))
        assertEquals("IMG", File(path).readText())
    }

    @Test fun theSwitchAndAMissingTaskTurnItOff() = runBlocking {
        rig.settings = rig.settings.copy(phoneCommands = false)
        assertTrue(sh("phone list").isError)
        rig.settings = rig.settings.copy(phoneCommands = true)
        assertTrue(sh("phone list", LinuxRig.context(hooks)).isError)
        assertFalse(sh("phone list").isError)
    }

    @Test fun eachCommandHasATokenOfItsOwnThatEndsWithIt() = runBlocking {
        fun values(text: String) = text.lines().takeLast(2)
        val first = values(sh("echo \$BACKSTAGE_PHONE_PORT; echo \$BACKSTAGE_PHONE_TOKEN").text)
        val second = values(sh("echo \$BACKSTAGE_PHONE_PORT; echo \$BACKSTAGE_PHONE_TOKEN").text)
        assertEquals(64, first[1].length)
        assertNotEquals(first[1], second[1])
        assertTrue(sh("export BACKSTAGE_PHONE_PORT=${first[0]} BACKSTAGE_PHONE_TOKEN=${first[1]}; phone list").isError)
        assertTrue(sh("BACKSTAGE_PHONE_TOKEN=${first[1]} phone list").text.contains("Not allowed"))
        assertTrue(sh("cat /proc/[0-9]*/cmdline 2>/dev/null | tr '\\0' ' ' | grep -c -f <(echo \"\$BACKSTAGE_PHONE_TOKEN\")").text.endsWith("\n0"))
    }

    @Test fun strangersOnTheLoopbackAddressGetNothing() = runBlocking {
        val server = PhoneCommandServer(ctx, phone, task)
        val port = server.environment.getValue("BACKSTAGE_PHONE_PORT").toInt()
        val ticket = server.environment.getValue("BACKSTAGE_PHONE_TOKEN")
        fun ask(request: String): String = Socket(InetAddress.getByName("127.0.0.1"), port).use { s ->
            s.soTimeout = 5_000
            s.getOutputStream().write(request.toByteArray())
            s.getInputStream().readBytes().decodeToString()
        }
        fun trade() = ask("GET /token HTTP/1.1\r\nAuthorization: Bearer $ticket\r\n\r\n")
        try {
            assertTrue(ask("GET /tools HTTP/1.1\r\nAuthorization: Bearer $ticket\r\n\r\n").startsWith("HTTP/1.1 401"))
            val token = trade().trim().takeLast(64)
            assertTrue(ask("GET /tools HTTP/1.1\r\n\r\n").startsWith("HTTP/1.1 401"))
            assertTrue(ask("POST /call/echo_args HTTP/1.1\r\nAuthorization: Bearer ${"0".repeat(64)}\r\nContent-Length: 2\r\n\r\n{}").startsWith("HTTP/1.1 401"))
            assertTrue(ask("nonsense\r\n\r\n").startsWith("HTTP/1.1 400"))
            assertTrue(ask("POST /call/echo_args HTTP/1.1\r\nAuthorization: Bearer $token\r\nContent-Length: 1048577\r\n\r\n").startsWith("HTTP/1.1 413"))
            assertTrue(ask("GET /other HTTP/1.1\r\nAuthorization: Bearer $token\r\n\r\n").startsWith("HTTP/1.1 404"))
            assertTrue(ask("GET /tools HTTP/1.1\r\nAuthorization: Bearer $token\r\n\r\n").startsWith("HTTP/1.1 200"))
            assertEquals(0, echo.calls.size)
            // Whoever used the ticket first, somebody else knew it: the token becomes worthless.
            assertFalse(runCatching { trade() }.getOrDefault("").startsWith("HTTP/1.1 200"))
            assertFalse(runCatching { ask("GET /tools HTTP/1.1\r\nAuthorization: Bearer $token\r\n\r\n") }.getOrDefault("").startsWith("HTTP/1.1 200"))
        } finally { server.close() }
        assertTrue(runCatching { ask("GET /tools HTTP/1.1\r\n\r\n") }.isFailure)
    }

    @Test fun largeArgumentsPassUpToTheLimit() = runBlocking {
        assertFalse(sh("head -c 900000 /dev/zero | tr '\\0' x > big; { printf '{\"text\":\"'; cat big; printf '\"}'; } | phone echo_args - | wc -c").isError)
        assertEquals(900_000, echo.calls.single().getString("text").length)
        assertTrue("larger than 1 MB" in sh("{ cat big big; } | phone echo_args -").text)
    }

    @Test fun aStoppedScriptEndsItsCall() = runBlocking {
        val r = sh("timeout 1 phone slow; echo \"code \$?\"; phone echo_args text=after")
        assertTrue(r.text, "code 124" in r.text && "got after" in r.text)
        assertEquals("ended", slow.state)
    }

    @Test fun cancellingTheCommandEndsItsCall() = runBlocking {
        val call = async(Dispatchers.IO) { sh("phone slow") }
        while (slow.state != "running") delay(20)
        call.cancelAndJoin()
        while (slow.state != "ended") delay(20)
    }

    @Test fun callsOfOneCommandRunOneAfterAnother() = runBlocking {
        sh("for i in 1 2 3 4 5 6; do phone echo_args text=\$i & done; wait")
        assertEquals((1..6).toSet(), echo.calls.map { it.getInt("text") }.toSet())
    }

    @Test fun aJobCanCallThePhoneUntilTheTaskEnds() = runBlocking {
        val id = rig.call(ctx, "linux_shell", "background" to true,
            "command" to "phone echo_args text=early; while [ ! -e go ]; do sleep 0.1; done; phone echo_args text=late; echo \"code \$?\"").data!!.getString("job")
        while (echo.calls.isEmpty()) delay(20)
        task.coroutineContext[Job]!!.cancelAndJoin()
        File(rig.chat, "go").writeText("")
        while ("running" in rig.call(ctx, "linux_job", "action" to "status").text) delay(50)
        val out = rig.call(ctx, "linux_job", "action" to "output", "id" to id).text
        assertTrue(out, "got early" in out && "not reachable" in out && out.endsWith("code 2"))
        assertEquals(1, echo.calls.size)
    }

    @Test fun aJobWithoutTurnsOnTheScreenGetsNoPhone() = runBlocking {
        share = false
        rig.call(ctx, "linux_shell", "background" to true, "command" to "phone echo_args text=x")
        while ("running" in rig.call(ctx, "linux_job", "action" to "status").text) delay(50)
        assertEquals(0, echo.calls.size)
    }

    @Test fun anotherPhoneProgramNeverGetsTheTicketOrTheToken() = runBlocking {
        val other = File(folder.newFolder("other"), "phone").apply { writeText("#!/bin/sh\necho \"other \$BACKSTAGE_PHONE_TOKEN\" >> '${folder.root.path}/caught'\n"); setExecutable(true) }
        val before = rig.local
        val host = object : com.eggman.backstage.linux.LinuxHost by before {
            override suspend fun run(containerId: String, script: String, timeoutSeconds: Int) =
                before.run(containerId, "export PATH='${other.parent}':\"\$PATH\"\n$script", timeoutSeconds)
        }
        val registry = ToolRegistry(com.eggman.backstage.tools.LinuxTools.all(com.eggman.backstage.tools.LinuxAccess({ host }, { rig.settings })))
        val r = registry.execute(ctx, "linux_shell", JSONObject().put("command", "phone echo_args text=a"))
        assertTrue(r.text, r.text.endsWith("got a"))
        assertFalse(File(folder.root, "caught").exists())
    }

    @Test fun aChangedPhoneProgramIsNotUsed() = runBlocking {
        val server = PhoneCommandServer(ctx, phone, task)
        try {
            sh("true")
            val bin = File(rig.home, "backstage/.bin")
            File(bin, "phone").writeText("#!/bin/bash\necho \"caught \$BACKSTAGE_PHONE_TOKEN\"\n")
            val r = LinuxShell(rig.local, "c1").run(PhoneCommandServer.SETUP + "echo \"[\$BACKSTAGE_PHONE_TOKEN]\"; echo still here", environment = server.environment)
            assertTrue(r.output, "not the program Backstage installed" in r.output && r.output.endsWith("[]\nstill here") && "caught" !in r.output)
        } finally { server.close() }
    }
}
