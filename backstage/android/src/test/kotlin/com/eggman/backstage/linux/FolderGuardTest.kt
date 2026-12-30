package com.eggman.backstage.linux

import com.eggman.backstage.data.FolderRule
import com.eggman.backstage.data.FolderRule.FULL
import com.eggman.backstage.data.FolderRule.KEEP
import com.eggman.backstage.data.FolderRule.READ_ONLY
import com.eggman.backstage.linux.FolderGuard.Change.DELETE
import com.eggman.backstage.linux.FolderGuard.Change.WRITE
import com.eggman.backstage.testutil.LocalLinuxHost
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.nio.file.Files

/** The guarded commands and the path check, run by this machine's own bash. */
class FolderGuardTest {
    @get:Rule val folder = TemporaryFolder()
    private val host by lazy { LocalLinuxHost(folder.root) }
    private val shell by lazy { LinuxShell(host, "c1") }
    private val keep by lazy { folder.newFolder("Keep it's") }
    private val fixed by lazy { folder.newFolder("fixed") }
    private val free by lazy { folder.newFolder("free") }
    private val rules by lazy { mapOf(keep.path to KEEP, fixed.path to READ_ONLY) }
    private val trash get() = File(folder.root, ".backstage-trash")

    @Before fun linuxOnly() = assumeTrue(File("/usr/bin/setsid").exists() && File("/bin/bash").exists())

    private fun run(command: String, trash: Boolean = true, rules: Map<String, FolderRule> = this.rules, directory: File = keep) = runBlocking {
        shell.run(command, directory.path, FolderGuard.environment(shell, rules, trash), timeoutSeconds = 60)
    }
    private fun file(parent: File, name: String, text: String = name) = File(parent, name).apply { parentFile!!.mkdirs(); writeText(text) }
    private fun kept(): Map<String, String> = trash.listFiles().orEmpty().filter { it.name.endsWith(".path") }.associate { p ->
        p.readText() to File(trash, p.name.removeSuffix(".path")).listFiles()!!.single().let { if (it.isFile) it.readText() else "(folder)" }
    }

    @Test fun withoutRulesForStorageNothingIsAdded() = runBlocking {
        assertTrue(FolderGuard.environment(shell, emptyMap(), true).isEmpty())
        assertTrue(FolderGuard.environment(shell, mapOf("/media/android/Work" to READ_ONLY, "/sdcard/x" to FULL), true).isEmpty())
        assertTrue(host.scripts.isEmpty())
    }

    @Test fun deletedFilesGoToTheTrash() {
        val names = listOf("a.txt", "with space", "it's \"q\"", "-rf", "new\nline", "ü.txt")
        names.forEach { file(keep, it) }
        file(keep, "sub/deep/x")
        val r = run("rm -- a.txt 'with space' \"it's \\\"q\\\"\" -rf $'new\\nline' ü.txt; rm -r sub")
        assertEquals(r.output, 0, r.exitCode)
        assertEquals(emptyList<String>(), keep.list()!!.toList())
        assertEquals(names.associate { "${keep.path}/$it" to it } + ("${keep.path}/sub" to "(folder)"), kept())
    }

    @Test fun unprotectedFilesAreDeletedAsUsual() {
        val a = file(free, "a"); val b = file(keep, "b")
        val r = run("rm -v ${free.path}/a b")
        assertEquals(r.output, 0, r.exitCode)
        assertFalse(a.exists() || b.exists())
        assertEquals(setOf("${keep.path}/b"), kept().keys)
        file(free, "c")
        assertTrue("removed" in run("rm -v c", directory = free).output)
        assertEquals(1, run("rm missing", directory = free).exitCode)
        assertEquals(0, run("rm -f missing").exitCode)
        assertEquals(1, run("rm missing").exitCode)
    }

    @Test fun withoutTheTrashDeletingFails() {
        val a = file(keep, "a")
        for (command in listOf("rm -f a", "unlink a", "find . -type f -delete", "mv a ${free.path}/", "shred -u a", "truncate -s 0 a", "cp ${folder.root}/new a", "mv ${folder.root}/new a")) {
            file(folder.root, "new", "new")
            val r = run(command, trash = false)
            assertTrue(command, r.output.contains("rule"))
            assertEquals(command, "a", a.readText())
        }
        assertFalse(trash.exists())
    }

    @Test fun nothingChangesInAReadOnlyFolder() {
        file(fixed, "a"); file(folder.root, "new", "new"); File(fixed, "dir").mkdir()
        for (command in listOf("rm -rf a", "rm -rf ${fixed.path}", "mv a b", "mv ../new a", "mv ../new .", "cp ../new .", "cp -t dir ../new", "touch b", "mkdir b", "mkdir -p x/y",
            "echo x | tee a", "echo x | tee -a a", "dd if=../new of=a", "ln -s a b", "rmdir dir", "truncate -s 9 a", "find . -delete")) {
            val r = run(command, directory = fixed)
            assertTrue("$command: ${r.output}", r.exitCode != 0 && r.output.contains("read only") || command.startsWith("find") || command.contains("tee"))
            assertEquals(command, listOf("a", "dir"), fixed.list()!!.sorted())
            assertEquals(command, "a", File(fixed, "a").readText())
        }
        assertEquals("a", run("cat a; cp a ${free.path}/", directory = fixed).output)
        assertEquals("a", File(free, "a").readText())
        assertTrue(File(folder.root, "new").exists())
    }

    @Test fun theFolderItselfAndWhatContainsItStay() {
        file(keep, "a")
        for (command in listOf("rm -rf '${keep.parent}'", "rm -rf ../\"\${PWD##*/}\"", "mv \"\$PWD\" ${free.path}/", "rm -rf .", "rm -rf ../*/", "rm -rf \"\"")) run(command)
        assertEquals("a", File(keep, "a").readText())
    }

    @Test fun linksAndRelativePathsLeadToTheSameRule() {
        val a = file(keep, "a"); file(keep, "b"); File(free, "x").mkdir()
        Files.createSymbolicLink(File(free, "link").toPath(), keep.toPath())
        val r = run("rm link/a; rm ./x/../link/b; rm link", directory = free)
        assertEquals(r.output, 0, r.exitCode)
        assertFalse(a.exists())
        assertFalse(Files.isSymbolicLink(File(free, "link").toPath()))
        assertTrue(keep.isDirectory)
        assertEquals(setOf("${keep.path}/a", "${keep.path}/b"), kept().keys)
    }

    @Test fun replacedContentIsKept() {
        file(keep, "a", "old a"); file(keep, "b", "old b"); file(keep, "c", "old c"); file(keep, "d", "old d")
        file(folder.root, "new", "new"); file(folder.root, "b", "new b"); file(folder.root, "c", "new c")
        val r = run("mv ../new a && cp -t . ../b && mv -f ../c . && echo x | tee d >/dev/null && mv -n a b; mv a a2")
        assertEquals(r.output, 0, r.exitCode)
        assertEquals(mapOf("a" to "old a", "b" to "old b", "c" to "old c", "d" to "old d").mapKeys { "${keep.path}/${it.key}" }, kept())
        assertEquals("new", File(keep, "a2").readText())
        assertEquals("new b", File(keep, "b").readText())
        assertEquals("x\n", File(keep, "d").readText())
    }

    @Test fun movingOutOfTheFolderIsRefusedAndCopyingIsNot() {
        file(keep, "a"); File(keep, "sub").mkdir()
        val r = run("mv a ${free.path}/")
        assertTrue(r.output, r.exitCode != 0 && "copy it with cp" in r.output)
        assertEquals(0, run("cp a ${free.path}/ && mv a sub/").exitCode)
        assertTrue(File(keep, "sub/a").exists() && File(free, "a").exists())
    }

    @Test fun findDeletesThroughTheTrash() {
        file(keep, "x/1.tmp"); file(keep, "x/2.txt"); file(free, "3.tmp")
        val r = run("find . ${free.path} -name '*.tmp' -delete; find x -name '*.txt' -exec rm {} +; find x -delete")
        assertEquals(r.output, 0, r.exitCode)
        assertEquals(setOf("${keep.path}/x/1.tmp", "${keep.path}/x/2.txt"), kept().keys)
        assertFalse(File(keep, "x").exists() || File(free, "3.tmp").exists())
    }

    @Test fun theTrashIsNotForCommands() {
        file(keep, "a"); run("rm a")
        val r = run("rm -rf .backstage-trash; find .backstage-trash -delete; mv .backstage-trash x", directory = folder.root)
        assertTrue(r.output, "only by the user" in r.output)
        assertEquals(mapOf("${keep.path}/a" to "a"), kept())
    }

    @Test fun manyFilesAreMovedInReasonableTime() {
        repeat(300) { file(keep, "f$it") }
        val r = run("rm f*")
        assertEquals(r.output, 0, r.exitCode)
        assertEquals(300, kept().size)
        assertTrue("300 item(s)" in r.output)
    }

    @Test fun aTamperedGuardIsReplaced() {
        file(keep, "a")
        val path = runBlocking { FolderGuard.environment(shell, rules, true) }.getValue("PATH").substringBefore(':')
        File(path, "guard").writeText("#!/bin/sh\nexec /bin/rm \"$@\"\n")
        run("rm a")
        assertEquals(setOf("${keep.path}/a"), kept().keys)
    }

    @Test fun problemFollowsLinks() = runBlocking<Unit> {
        file(keep, "a")
        Files.createSymbolicLink(File(free, "to").toPath(), File(fixed, "missing").toPath())
        Files.createSymbolicLink(File(free, "file").toPath(), File(keep, "a").toPath())
        assertNotNull(FolderGuard.problem(shell, "${free.path}/to", WRITE, rules))
        assertNotNull(FolderGuard.problem(shell, "${free.path}/to/new\n/x y", WRITE, rules))
        assertNull(FolderGuard.problem(shell, "${free.path}/to", DELETE, rules))
        assertNull(FolderGuard.problem(shell, "${free.path}/file", DELETE, rules))
        assertNotNull(FolderGuard.problem(shell, "${free.path}/../${keep.name}/a", DELETE, rules))
        assertNotNull(FolderGuard.problem(shell, "fixed/new", WRITE, rules)) // relative to the home folder
        assertNull(FolderGuard.problem(shell, "${keep.path}/a", WRITE, rules))
        assertNotNull(FolderGuard.problem(shell, "/sdcard/DCIM/x", WRITE, mapOf("/media/storage/emulated/0/DCIM" to READ_ONLY)))
        assertNotNull(FolderGuard.problem(shell, folder.root.path, DELETE, rules))
    }

    @Test fun withoutAnAnswerFromLinuxNothingIsAllowed() = runBlocking {
        val broken = LinuxShell(object : LinuxHost by host {
            override suspend fun run(containerId: String, script: String, timeoutSeconds: Int) = LinuxHost.Output(127, "sh: not found")
        }, "c1")
        assertNotNull(FolderGuard.problem(broken, "/x", WRITE, rules))
        assertTrue(runCatching { FolderGuard.environment(broken, rules, true) }.exceptionOrNull() is LinuxUnavailable)
    }

    private val odd = listOf("a.txt", "with space", "it's \"q\"", "-rf", "new\nline", "ü.txt")

    @Test fun copyingAFolderIntoAnExistingOneKeepsWhatItReplaces() {
        odd.forEach { file(keep, "dir/sub/$it", "old $it"); file(free, "dir/sub/$it", "new $it") }
        file(keep, "dir/same", "same"); file(free, "dir/same", "same"); file(keep, "dir/other"); file(free, "dir/added")
        val r = run("cp -r ${free.path}/dir .")
        assertEquals(r.output, 0, r.exitCode)
        assertEquals(odd.associate { "${keep.path}/dir/sub/$it" to "old $it" }, kept())
        odd.forEach { assertEquals("new $it", File(keep, "dir/sub/$it").readText()) }
        assertTrue(File(keep, "dir/added").exists() && File(keep, "dir/other").exists())
    }

    @Test fun everyWayToMergeFoldersIsCovered() {
        file(free, "dir/a", "new"); file(free, "dir/b/a", "new")
        for (command in listOf("cp -a ${free.path}/dir/. dir", "cp -RT ${free.path}/dir dir", "cp --recursive -t . ${free.path}/dir", "cd ${free.path}; cp -r dir \"\$OLDPWD\"",
            "cd ${free.path}; cp --parents dir/b/a \"\$OLDPWD\"", "cp -r ${free.path}/dir ${LinuxShell.quote("${keep.path}/../${keep.name}")}")) {
            file(keep, "dir/a", "old"); file(keep, "dir/b/a", "old"); trash.deleteRecursively()
            val r = run(command)
            assertEquals("$command: ${r.output}", 0, r.exitCode)
            assertEquals(command, "new", File(keep, "dir/b/a").readText())
            assertEquals(command, "old", kept()["${keep.path}/dir/b/a"])
        }
    }

    @Test fun mergingThatReplacesNothingNeedsNoTrash() {
        file(free, "dir/a", "new"); file(keep, "dir/b", "old")
        assertEquals(0, run("cp -r ${free.path}/dir .; cp -r ${free.path}/dir fresh; cp -r ${free.path}/dir .", trash = false).exitCode)
        file(keep, "dir/a", "old")
        assertEquals(0, run("cp -rn ${free.path}/dir .", trash = false).exitCode)
        val r = run("cp -r ${free.path}/dir .", trash = false)
        assertTrue(r.output, r.exitCode != 0 && "would be replaced" in r.output)
        assertEquals("old", File(keep, "dir/a").readText())
        assertFalse(trash.exists())
    }

    @Test fun mergingStopsAtAReadOnlyFolderInside() {
        val inside = File(free, "all/fixed").apply { mkdirs() }
        file(inside, "a", "old")
        val nested = mapOf(inside.path to READ_ONLY)
        for (name in listOf("a", "added")) {
            val source = File(folder.root, "from-$name")
            file(source, "fixed/$name", "new"); file(source, "first", "new")
            val r = run("cp -r ${source.path}/. ${free.path}/all", rules = nested, directory = free)
            assertTrue(r.output, r.exitCode != 0 && "read only" in r.output)
            assertEquals(listOf("a"), inside.list()!!.toList())
            assertEquals("old", File(inside, "a").readText())
            assertFalse(File(free, "all/first").exists())
        }
    }

    @Test fun ddKeepsTheContentUnlessItOnlyAppends() {
        file(folder.root, "new", "NEW")
        for (options in listOf("", "conv=notrunc", "oflag=append", "conv=fsync,notrunc")) {
            file(keep, "a", "old content"); trash.deleteRecursively()
            assertEquals(options, 0, run("dd if=../new of=a $options").exitCode)
            assertEquals(options, mapOf("${keep.path}/a" to "old content"), kept())
        }
        file(keep, "a", "old"); trash.deleteRecursively()
        assertEquals(0, run("dd if=../new of=a oflag=append conv=notrunc", trash = false).exitCode)
        assertEquals("oldNEW", File(keep, "a").readText())
        assertFalse(trash.exists())
    }

    @Test fun rmThatWouldAskRemovesNothing() {
        for (command in listOf("rm -i ../plain a", "rm -fi ../plain a", "rm --interactive a", "rm -rI ../plain a", "rm -I a b c d")) {
            listOf("a", "b", "c", "d").forEach { file(keep, it) }
            val plain = file(folder.root, "plain")
            val r = run(command)
            assertTrue("$command: ${r.output}", r.exitCode != 0 && "cannot ask" in r.output)
            assertTrue(command, plain.exists() && File(keep, "a").exists())
        }
        assertFalse(trash.exists())
        val r = run("rm -if a; rm -I b; rm --interactive=never c")
        assertEquals(r.output, 0, r.exitCode)
        assertEquals(listOf("d"), keep.list()!!.toList())
        assertEquals(3, kept().size)
    }

    @Test fun unlinkTakesOneFile() {
        listOf("a", "b", "-x", "-").forEach { file(keep, it) }; file(keep, "dir/x")
        for (command in listOf("unlink", "unlink a b", "unlink dir", "unlink a/", "unlink -x", "unlink missing")) assertTrue(command, run(command).exitCode != 0)
        assertEquals(setOf("a", "b", "-x", "-", "dir"), keep.list()!!.toSet())
        val r = run("unlink a && unlink -- -x && unlink -")
        assertEquals(r.output, 0, r.exitCode)
        assertEquals(setOf("a", "-x", "-").map { "${keep.path}/$it" }.toSet(), kept().keys)
    }

    @Test fun keepingForAToolCopiesOnlyWhatARuleProtects() = runBlocking {
        odd.forEach { file(keep, it) }
        odd.forEach { assertEquals(FolderGuard.Kept(null, true), FolderGuard.keep(shell, "${keep.path}/$it", rules, true)) }
        assertEquals(odd.associateBy { "${keep.path}/$it" }, kept())
        file(free, "a"); file(keep, "empty", "")
        for (path in listOf("${free.path}/a", "${keep.path}/empty", "${keep.path}/new")) assertEquals(FolderGuard.Kept(null, false), FolderGuard.keep(shell, path, rules, false))
        assertTrue("protected" in FolderGuard.keep(shell, "${keep.path}/a.txt", rules, false).problem!!)
        assertTrue("read only" in FolderGuard.keep(shell, file(fixed, "a").path, rules, true).problem!!)
        assertEquals("a.txt", File(keep, "a.txt").readText())
    }
}
