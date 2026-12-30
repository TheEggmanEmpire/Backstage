package com.eggman.backstage.linux

import com.eggman.backstage.data.FolderRule
import com.eggman.backstage.data.FolderRule.FULL
import com.eggman.backstage.data.FolderRule.KEEP
import com.eggman.backstage.data.FolderRule.READ_ONLY
import com.eggman.backstage.data.KeyValueStore
import com.eggman.backstage.data.MemoryStore
import com.eggman.backstage.data.Settings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.IOException
import java.io.InputStream

class PickedFolderGuardTest {
    @get:Rule val folder = TemporaryFolder()
    private var free = 1_000_000L
    private val trash by lazy { FolderTrash(folder.root, free = { free }) }
    private var state: PickedFolderGuard.State? = null
    private val guard by lazy { PickedFolderGuard({ state }, trash) }

    private class Bytes(val data: ByteArray, val reported: Long = data.size.toLong(), val broken: Boolean = false) : FolderTrash.Content {
        var closed = false
        override val size get() = reported
        override fun stream(): InputStream = if (broken) object : InputStream() { override fun read(): Int = throw IOException("gone") } else data.inputStream()
        override fun close() { closed = true }
    }
    private fun rule(rule: FolderRule?, trash: Boolean = true) { state = PickedFolderGuard.State(if (rule == null) emptyMap() else mapOf("/media/android/Work" to rule), trash) }
    private fun discard(content: Bytes = Bytes("text".toByteArray()), directory: Boolean = false, overwritten: Boolean = false) =
        guard.discard("/media/android/Work/a.txt", "content://x", directory, overwritten) { content }

    @Test fun withoutARuleNothingIsAskedOrRead() {
        for (r in listOf(null, FULL)) {
            rule(r)
            assertEquals(0, guard.write("/media/android/Work/a"))
            assertEquals(0, guard.discard("/media/android/Work/a", "", false, false) { error("must not be opened") })
        }
    }

    @Test fun readOnlyRefusesEveryChange() {
        rule(READ_ONLY)
        assertEquals(PickedFolderGuard.EROFS, guard.write("/media/android/work/a"))
        assertEquals(PickedFolderGuard.EROFS, discard())
        assertEquals(0, guard.write("/media/android/Work 2/a"))
    }

    @Test fun protectedContentIsInTheTrashBeforeTheRequestGoesOn() {
        rule(KEEP)
        val content = Bytes("text".toByteArray())
        assertEquals(0, guard.write("/media/android/Work/a.txt"))
        assertEquals(0, discard(content))
        assertTrue(content.closed)
        val entry = trash.list().single()
        assertEquals("/media/android/Work/a.txt", entry.path)
        assertEquals("text", trash.content(entry.id)!!.readText())
        assertEquals(0, discard(directory = true))
        assertEquals(1, trash.list().size)
    }

    @Test fun whatCannotBeKeptIsNotDeleted() {
        rule(KEEP)
        assertEquals(PickedFolderGuard.EIO, discard(Bytes(ByteArray(10), broken = true)))
        assertEquals(PickedFolderGuard.EIO, discard(Bytes(ByteArray(10), reported = 11)))
        assertEquals(PickedFolderGuard.EIO, discard(Bytes(ByteArray(10), reported = 9)))
        assertEquals(PickedFolderGuard.EIO, discard(Bytes(ByteArray(10), reported = -1)))
        assertEquals(PickedFolderGuard.ENOSPC, discard(Bytes(ByteArray(10), reported = 100_001)))
        assertEquals(PickedFolderGuard.EFBIG, discard(Bytes(ByteArray(0), reported = PickedFolderGuard.MAX_COPY + 1), overwritten = true))
        rule(KEEP, trash = false)
        assertEquals(PickedFolderGuard.EPERM, discard())
        assertEquals(PickedFolderGuard.EPERM, discard(directory = true))
        assertEquals(PickedFolderGuard.EPERM, discard(overwritten = true))
        assertEquals(0, discard(Bytes(ByteArray(0)), overwritten = true))
        assertTrue(folder.root.list()!!.isEmpty())
    }

    private fun change(content: Bytes) = guard.change("/media/android/Work/a.txt", "content://x") { content }

    @Test fun changesInPlaceKeepTheEarlierContentWhenPossible() {
        rule(KEEP)
        val content = Bytes("text".toByteArray())
        assertEquals(0, change(content))
        assertTrue(content.closed)
        assertEquals("text", trash.list().single().let { assertTrue(it.overwritten); trash.content(it.id)!!.readText() })
        assertEquals(0, change(Bytes("text".toByteArray())))
        assertEquals(0, change(Bytes(ByteArray(0))))
        assertEquals(1, trash.list().size)
    }

    @Test fun changesInPlaceGoOnWithoutACopyWhenNoneIsPossible() {
        rule(KEEP)
        assertEquals(0, change(Bytes(ByteArray(10), reported = PickedFolderGuard.MAX_IN_PLACE + 1)))
        assertEquals(0, change(Bytes(ByteArray(10), broken = true)))
        free = 10
        assertEquals(0, change(Bytes(ByteArray(10))))
        rule(KEEP, trash = false)
        assertEquals(0, change(Bytes(ByteArray(10))))
        assertTrue(trash.list().isEmpty())
        rule(READ_ONLY)
        assertEquals(PickedFolderGuard.EROFS, change(Bytes(ByteArray(10))))
        rule(FULL)
        assertEquals(0, guard.change("/media/android/Work/a", "") { error("must not be opened") })
    }

    @Test fun rulesThatCannotBeReadProtectEverything() {
        state = null
        assertEquals(PickedFolderGuard.EROFS, guard.write("/media/android/Any/a"))
        assertEquals(PickedFolderGuard.EROFS, discard())
    }

    @Test fun theCacheFollowsChangesAndKeepsTheLastRulesOnAnError() {
        var broken = true
        val memory = MemoryStore()
        val settings = Settings(object : KeyValueStore by memory {
            override fun getBoolean(key: String, def: Boolean): Boolean { check(!broken) { "unreadable" }; return memory.getBoolean(key, def) }
        })
        val cache = FolderRulesCache { settings }
        assertNull(cache.state())
        broken = false
        assertEquals(emptyMap<String, FolderRule>(), cache.state()!!.rules)
        settings.folderRules = mapOf("/media/android/A" to KEEP)
        settings.folderTrash = false
        assertEquals(PickedFolderGuard.State(mapOf("/media/android/A" to KEEP), false), cache.state())
        broken = true
        settings.folderTrash = true
        assertEquals(mapOf("/media/android/A" to KEEP), cache.state()!!.rules)
    }
}
