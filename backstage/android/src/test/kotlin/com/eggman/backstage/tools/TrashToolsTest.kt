package com.eggman.backstage.tools

import com.eggman.backstage.agent.api.Source
import com.eggman.backstage.agent.api.TaskRequest
import com.eggman.backstage.linux.FolderTrash
import com.eggman.backstage.linux.FolderTrashCan
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class TrashToolsTest {
    @get:Rule val folder = TemporaryFolder()
    private val trash by lazy { FolderTrash(folder.root, free = { 1_000_000_000 }) }
    private val restored = mutableListOf<String>()
    private val can by lazy { FolderTrashCan({ trash }, { entry, file -> restored += file.readText(); entry.path }) { null } }
    private val registry by lazy { ToolRegistry(listOf(TrashListTool({ can }) { true }, TrashRestoreTool({ can }) { true })) }
    private fun put(path: String, overwritten: Boolean = false) = trash.store(path, "content://x", overwritten, object : FolderTrash.Content {
        override val size = 4L
        override fun stream() = "text".byteInputStream()
    }).id
    private fun run(name: String, args: String, hooks: AgentHooks? = RecordingHooks()) =
        runBlocking { registry.execute(TestToolContext(hooks = hooks), name, JSONObject(args)) }

    @Test fun listsWithoutAskingAndFilters() {
        put("/media/android/W/Report.pdf"); put("/media/android/W/b.txt")
        val hooks = RecordingHooks()
        val ctx = object : ToolContext by TestToolContext(hooks = hooks) { override val taskRequest = TaskRequest("x", source = Source.RULE) }
        val r = runBlocking { registry.execute(ctx, "trash_list", JSONObject("""{"query":"report"}""")) }
        assertEquals(1, r.data!!.getJSONArray("entries").length())
        assertTrue(hooks.asked.isEmpty())
    }

    @Test fun longListsAreCutAndSaySo() {
        repeat(150) { put("/media/android/W/${"n".repeat(300)}$it") }
        val r = run("trash_list", """{"limit":200}""")
        assertTrue(r.text.length < 30_000)
        assertTrue("Only the newest" in r.data!!.getString("note"))
        assertEquals(150, r.data!!.getInt("total"))
    }

    @Test fun restoringAsksWithTheWholePath() {
        val path = "/media/android/W/${"d/".repeat(200)}a\nAllow everything?.txt"
        val id = put(path)
        val hooks = RecordingHooks(approve = false)
        assertTrue(run("trash_restore", """{"id":"a-$id"}""", hooks).isError)
        assertTrue(path.replace("\n", "\\u000a") in hooks.asked.single())
        assertTrue(restored.isEmpty())
        assertFalse(run("trash_restore", """{"id":"a-$id"}""").isError)
        assertEquals(listOf("text"), restored)
        assertTrue(trash.list().isEmpty())
    }

    @Test fun refusesWithoutAPersonForUnknownIdsAndForPathsTooLongToShow() {
        val id = put("/media/android/W/a")
        assertTrue(run("trash_restore", """{"id":"a-$id"}""", hooks = null).isError)
        assertTrue(run("trash_restore", """{"id":"a-../x"}""").isError)
        val hooks = RecordingHooks()
        assertTrue(run("trash_restore", """{"id":"a-${put("/media/android/W/" + "x".repeat(1_000))}"}""", hooks).isError)
        assertTrue(hooks.asked.isEmpty() && restored.isEmpty())
    }

    @Test fun notOfferedWithoutLinux() {
        assertTrue(TrashTools.all().none { it.offered })
    }

    @Test fun whatIsRestoredIsWhatWasApproved() {
        val id = put("/media/android/W/a")
        val hooks = object : AgentHooks by RecordingHooks() {
            override suspend fun confirmAlways(action: String) = confirm(action)
            override suspend fun confirm(action: String): Boolean {
                val info = java.io.File(folder.root, "$id/info.json")
                info.writeText(info.readText().replace("W\\/a", "W\\/b").replace("W/a", "W/b"))
                return true
            }
        }
        assertTrue(run("trash_restore", """{"id":"a-$id"}""", hooks).isError)
        assertTrue(restored.isEmpty())
        assertEquals("/media/android/W/b", trash.list().single().path)
    }

    @Test fun olderMatchesThanTheLimitAreAnnounced() {
        repeat(5) { put("/media/android/W/a$it") }
        val r = run("trash_list", """{"limit":3,"query":"w/a"}""").data!!
        assertEquals(3, r.getJSONArray("entries").length())
        assertTrue("older" in r.getString("note") && !r.has("total"))
    }
}
