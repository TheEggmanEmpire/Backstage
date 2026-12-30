package com.eggman.backstage.linux

import com.eggman.backstage.data.Computer
import com.eggman.backstage.testutil.FakeSsh
import com.eggman.backstage.testutil.Processes
import com.eggman.backstage.ui.settings.ComputersLogic
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.Base64

class SshClientTest {
    @get:Rule val folder = TemporaryFolder()
    private val fake by lazy { FakeSsh(folder.root) }
    private val client by lazy { SshClient(fake.host, "c1") }
    private val hostKey = blob("ssh-ed25519", 1)
    private val password = "pa'ss \$(id) \"wörd\""
    private val computer = Computer("1", "Mac", "mac.local", "me", password = password, knownHosts = "mac.local ssh-ed25519 $hostKey\n")
    private val kind = listOf("OPENSSH", "PRIVATE", "KEY").joinToString(" ")
    private val withKey = computer.copy(password = "", privateKey = "-----BEGIN $kind-----\r\nKEYBODY\r\n-----END $kind-----", passphrase = "phr ase'")

    @Before fun linuxOnly() = assumeTrue(File("/usr/bin/setsid").exists() && File("/bin/bash").exists())

    private fun blob(type: String, seed: Int): String {
        val name = type.toByteArray()
        return Base64.getEncoder().encodeToString(java.nio.ByteBuffer.allocate(4 + name.size + 36).putInt(name.size).put(name).putInt(32).put(ByteArray(32) { seed.toByte() }).array())
    }
    private fun fails(work: suspend () -> Unit): ComputerError = assertThrows(ComputerError::class.java) { runBlocking { work() } }
    private fun privateFolder() = File(fake.seen("directory").trim())

    @Test fun commandsRunWithTheirOutputAndExitCode() = runBlocking {
        val r = client.run(computer, "pwd; echo \"it's\"; echo 'ü\n-x' >&2; exit 4", 30)
        assertEquals(4, r.exitCode)
        assertEquals("${fake.remoteHome.path}\nit's\nü\n-x", r.output)
        assertEquals("-v", client.run(computer, "echo -v", 30).output)
        assertEquals("-n", client.run(computer, "printf %s -n", 30).output)
    }

    @Test fun secretsAreOnlyInPrivateFilesThatGoAfterwards() = runBlocking {
        client.run(computer, "true", 30)
        assertEquals("$password\n", fake.seen("secret"))
        assertEquals("", fake.seen("key"))
        for (place in listOf("arguments", "environment", "config")) assertFalse(place, "pa'ss" in fake.seen(place) || "wörd" in fake.seen(place))
        assertTrue(fake.local.scripts.none { "wörd" in it || "pa'" in it })
        val rights = fake.seen("rights").lines()
        assertEquals("drwx------", rights[0])
        assertTrue(rights.toString(), rights.drop(2).filter { it.isNotBlank() }.all { it.endsWith("------") })
        assertFalse(privateFolder().exists())

        fake.forget()
        client.run(withKey, "true", 30)
        assertEquals("phr ase'\n", fake.seen("secret"))
        assertEquals("-----BEGIN $kind-----\nKEYBODY\n-----END $kind-----\n", fake.seen("key"))
        assertFalse("KEYBODY" in fake.seen("arguments") + fake.seen("environment"))
        assertTrue(fake.local.scripts.none { "KEYBODY" in it || "phr" in it })
        assertFalse(privateFolder().exists())
    }

    @Test fun theClientIsLimitedToTheConfirmedKeyAndTheGivenSignIn() = runBlocking {
        client.run(computer.copy(host = "[FE80::1]", port = 2222, user = "DOMAIN\\me", knownHosts = "x"), "id", 30)
        val arguments = fake.seen("arguments").lines()
        assertEquals(listOf("-p", "2222", "-l", "DOMAIN\\me", "--", "fe80::1", "id"), arguments.drop(4).dropLast(1))
        val config = fake.seen("config").lines()
        for (line in listOf("StrictHostKeyChecking yes", "GlobalKnownHostsFile /dev/null", "IdentitiesOnly yes", "IdentityAgent none", "ForwardAgent no", "ForwardX11 no",
            "ConnectTimeout 15", "BatchMode no", "PubkeyAuthentication no", "PreferredAuthentications password,keyboard-interactive")) assertTrue(line, line in config)
        assertTrue(config.any { it.startsWith("ServerAliveInterval ") })
        assertTrue("UserKnownHostsFile ${privateFolder().path}/known_hosts" in config)
        client.run(withKey.copy(passphrase = ""), "id", 30)
        assertTrue("BatchMode yes" in fake.seen("config").lines() && "PreferredAuthentications publickey" in fake.seen("config").lines())
    }

    @Test fun addressesAndNamesThatCouldBecomeOptionsAreRefused() {
        for (bad in listOf("", "-oProxyCommand=x", "a b", "a\nb", "a;b", "a\u0000", "\$(id)", "a/b", "user@host", "host:22", "%h", "a..b", "ü.de", "fe80::1%eth0", "x".repeat(254)))
            assertNotNull(bad, SshTarget.hostProblem(bad))
        for (good in listOf("192.168.1.2", "mac.local", "my_pc", "::1", "[2001:DB8::2]", "::ffff:1.2.3.4", "a-b.c-d.example.")) assertNull(good, SshTarget.hostProblem(good))
        for (bad in listOf("", "-l", "a b", "a\n", "a'b", "a\"b", "a;b", "\$x", "a%h", "x\\")) assertNotNull(bad, SshTarget.userProblem(bad))
        for (good in listOf("me", "john.doe", "DOMAIN\\me", "me@corp.example", "jürgen", "_www")) assertNull(good, SshTarget.userProblem(good))
        assertNotNull(SshTarget.problem(computer.copy(port = 0)))
        assertNotNull(SshTarget.problem(computer.copy(password = "")))
        assertNotNull(SshTarget.problem(computer.copy(password = "a\nb")))
        assertNotNull(SshTarget.problem(computer.copy(privateKey = "ssh-ed25519 AAAA")))
        fails { client.run(computer.copy(host = "-oProxyCommand=touch"), "id", 30) }
        fails { client.scan(computer.copy(host = "-f/etc/passwd")) }
        assertTrue(fake.local.scripts.isEmpty())
    }

    @Test fun anUnconfirmedOrChangedHostKeyIsRefused() {
        assertTrue(fails { client.run(computer.copy(knownHosts = " "), "id", 30) }.hostKey)
        assertTrue(fake.local.scripts.isEmpty())
        fake.failWith("@@@@\n@ WARNING: REMOTE HOST IDENTIFICATION HAS CHANGED! @\nHost key verification failed.")
        val e = fails { client.run(computer, "id", 30) }
        assertTrue(e.hostKey)
        assertTrue(e.message!!, "did not show the host key" in e.message!!)
        assertTrue(fails { client.write(computer, "x", ByteArray(500_000)) }.hostKey)
        assertFalse(privateFolder().exists())
    }

    @Test fun failuresOfTheConnectionSayWhatToDo() = runBlocking {
        fun message(log: String): String { fake.failWith(log); return fails { client.run(computer, "id", 30) }.message!! }
        assertTrue("check the user name" in message("me@mac.local: Permission denied (publickey,password)."))
        assertTrue("cannot be reached" in message("ssh: connect to host mac.local port 22: Connection refused"))
        assertTrue("passphrase" in message("Load key \"/x\": incorrect passphrase supplied to decrypt private key\nPermission denied"))
        assertTrue("may still have an effect" in message("Connection to mac.local closed by remote host."))
        // A command may end with the same code as a failed client.
        fake.failWith(null)
        assertEquals(255, client.run(computer, "echo Permission denied; exit 255", 30).exitCode)
    }

    @Test fun cancellingAndTimeoutEndTheClientAndRemoveTheSecrets() = runBlocking {
        val job = launch { client.run(computer, "echo begin; exec sleep 577.21", 60) }
        withTimeout(10_000) { while (!Processes.running("sleep 577.21") || fake.seen("directory").isBlank()) delay(50) }
        assertTrue(privateFolder().exists())
        withTimeout(6_000) { job.cancelAndJoin() }
        withTimeout(10_000) { while (Processes.running("sleep 577.21") || privateFolder().exists()) delay(50) }

        val r = client.run(computer, "echo begin; exec sleep 466.92", 1)
        assertTrue(r.timedOut)
        assertEquals("begin", r.output)
        withTimeout(10_000) { while (Processes.running("sleep 466.92") || privateFolder().exists()) delay(50) }
    }

    @Test fun longOutputKeepsItsStartAndEnd() = runBlocking {
        val r = client.run(computer, "seq 1 300000", 60, maxOutput = 2_000)
        assertTrue(r.truncated)
        assertTrue(r.output.startsWith("1\n2\n") && r.output.endsWith("299999\n300000"))
        assertTrue(r.output.length < 2_100)
        val exact = KeptOutput(1_000)
        exact.add(ByteArray(1_000) { 'a'.code.toByte() }, 1_000)
        assertFalse(exact.truncated)
        assertEquals(1_000, exact.text().length)
    }

    @Test fun filesArriveByteForByte() = runBlocking {
        val data = ByteArray(700_000) { (it * 7).toByte() }
        for (path in listOf("${fake.remoteHome.path}/new folder/a.bin", "~/it's \"\$HOME\" `x`.bin", "-n", "tö dir/\\057 %s ;x*", "~/.x")) {
            client.write(computer, path, data)
            val file = client.read(computer, path)
            assertArrayEquals(path, data, file.bytes)
            assertEquals(data.size.toLong(), file.size)
        }
        assertTrue(File(fake.remoteHome, "it's \"\$HOME\" `x`.bin").exists())
        assertTrue(File(fake.remoteHome, "tö dir/\\057 %s ;x*").exists())
        assertArrayEquals(data.copyOfRange(1_000, 1_010), client.read(computer, "-n", 1_000, 10).bytes)
        assertEquals(0, client.read(computer, "-n", 800_000, 10).bytes.size)
        client.write(computer, "empty", ByteArray(0))
        assertEquals(0L, client.read(computer, "empty").size)
        // Nothing half-written stays behind.
        assertTrue(fake.remoteHome.walk().none { it.name.startsWith(".backstage-") })
    }

    @Test fun replacingAFileKeepsItsPermissionsAndLinks() = runBlocking {
        val real = File(fake.remoteHome, "real.sh").apply { writeText("old and longer"); setExecutable(true) }
        java.nio.file.Files.createSymbolicLink(File(fake.remoteHome, "link").toPath(), real.toPath())
        client.write(computer, "link", "new".toByteArray())
        assertEquals("new", real.readText())
        assertTrue(real.canExecute() && java.nio.file.Files.isSymbolicLink(File(fake.remoteHome, "link").toPath()))
    }

    @Test fun missingFilesAndFoldersAreReported() {
        assertTrue("No such file" in fails { client.read(computer, "nothing") }.message!!)
        assertTrue("Not a regular file" in fails { client.read(computer, "/") }.message!!)
        assertTrue("Is a directory" in fails { client.write(computer, "~/", ByteArray(3)) }.message!!)
        assertThrows(IllegalArgumentException::class.java) { runBlocking { client.write(computer, "big", ByteArray(LinuxShell.MAX_FILE + 1)) } }
    }

    @Test fun windowsGetsPowerShellWithinItsLineLimit() = runBlocking {
        val windows = computer.copy(windows = true)
        fun script(line: String): String {
            assertTrue(line.startsWith("powershell.exe ") && line.length <= 8_000)
            return String(Base64.getDecoder().decode(line.substringAfter("-EncodedCommand ")), Charsets.UTF_16LE)
        }
        client.run(windows, "Get-ChildItem 'C:\\Ünï' | % { \"\$_\" }", 30)
        assertTrue("Get-ChildItem 'C:\\Ünï' | % { \"\$_\" }\n" in script(fake.seen("arguments").lines().first { it.startsWith("powershell") }))
        val path = "C:\\it's \$x\\ü.txt"
        val encoded = Base64.getEncoder().encodeToString(path.toByteArray())
        for (line in listOf(SshRemote.windowsRead(path, 0, 10, "m"), SshRemote.windowsWrite(path, 10, "m"))) {
            val text = script(SshRemote.powershell(line))
            assertTrue("'$encoded'" in text && "it's" !in text)
        }
        script(SshRemote.powershell(SshRemote.windowsWrite("C:\\" + "x".repeat(SshRemote.MAX_PATH - 3), LinuxShell.MAX_FILE, LinuxShell.newId())))
        script(SshRemote.powershell(SshRemote.windowsRead("C:\\" + "x".repeat(SshRemote.MAX_PATH - 3), 0, LinuxShell.MAX_FILE, LinuxShell.newId())))
        fails { client.run(windows, "x".repeat(4_000), 30) }
        val error = "before\r\n#< CLIXML\r\n<Objs Version=\"1.1.0.1\" xmlns=\"http://schemas.microsoft.com/powershell/2004/04\"><S S=\"Error\">Get-Item : 'C:\\a &amp; \$b' does not exist._x000D__x000A_</S><S S=\"Error\">+ Get-Item_x000D__x000A_</S></Objs>"
        assertEquals("before\nGet-Item : 'C:\\a & \$b' does not exist.\n+ Get-Item", SshRemote.windowsOutput(error))
        Unit
    }

    @Test fun onlyTheKeysOfThisComputerAreOffered() = runBlocking {
        val rsa = blob("ssh-rsa", 2)
        fake.scanAnswer("# mac.local:22 SSH-2.0\nmac.local ssh-ed25519 $hostKey\nother.host ssh-rsa $rsa\nmac.local ssh-rsa $hostKey\nmac.local ssh-rsa !!!\nmac.local ssh-rsa $rsa\n* ssh-rsa $rsa\n@cert-authority mac.local ssh-rsa $rsa\n")
        val keys = client.scan(computer)
        assertEquals(listOf("ssh-ed25519", "ssh-rsa"), keys.map { it.type })
        assertEquals(listOf("-T", "10", "-p", "22", "--", "mac.local"), fake.seen("scan").trim().lines())
        assertEquals("mac.local ssh-ed25519 $hostKey\nmac.local ssh-rsa $rsa\n", SshTarget.knownHosts(computer, keys))
        assertEquals("[mac.local]:2200 ssh-rsa $rsa\n", SshTarget.knownHosts(computer.copy(port = 2200), keys.takeLast(1)))
        fake.scanAnswer("mac.local: Connection refused\n")
        assertTrue("did not answer on port 22" in fails { client.scan(computer) }.message!!)
    }

    @Test fun anotherKeyOrAddressNeedsANewConfirmation() {
        val same = HostKey("ssh-ed25519", hostKey)
        val other = HostKey("ssh-ed25519", blob("ssh-ed25519", 9))
        assertNull(ComputersLogic.question(computer, listOf(same, HostKey("ssh-rsa", blob("ssh-rsa", 2)))))
        assertTrue("NOT the key" in ComputersLogic.question(computer, listOf(other))!!)
        assertTrue("Compare" in ComputersLogic.question(computer.copy(knownHosts = ""), listOf(same))!!)
        val list = listOf(computer)
        assertEquals(computer.knownHosts, ComputersLogic.upsert(list, computer.copy(name = "New", host = " MAC.local ")).single().knownHosts)
        assertEquals("", ComputersLogic.upsert(list, computer.copy(host = "other")).single().knownHosts)
        assertEquals("", ComputersLogic.upsert(list, computer.copy(port = 23)).single().knownHosts)
        assertEquals("", ComputersLogic.upsert(list, computer.copy(id = "")).last().knownHosts)
    }

    @Test fun aMissingClientIsRecognised() {
        fake.installed = false
        assertTrue(fails { client.run(computer, "id", 30) }.sshMissing)
        assertTrue(fails { client.scan(computer) }.sshMissing)
    }

    @Test fun aFailedReplacementLeavesTheOldContent() = runBlocking {
        val file = File(fake.remoteHome, "notes").apply { writeText("old\n".repeat(1_000)) }
        val work = SshRemote.posixWrite("notes", 200_000, "mark")
        fun write(limit: String): Pair<Int, String> {
            // The new content arrives completely; the limit starts with the replacement.
            val script = work.replace("same() {", "trap \"\" XFSZ; $limit same() {")
            val p = ProcessBuilder("/bin/sh", "-c", script).directory(fake.remoteHome).redirectErrorStream(true).start()
            p.outputStream.use { it.write(ByteArray(200_000) { 7 }) }
            return p.inputStream.reader().readText().let { p.waitFor() to it }
        }
        val (code, text) = write("ulimit -f 64;")
        assertEquals(text, 44, code)
        assertTrue(text, "has its old content" in text && "mark\n" !in text)
        assertEquals("old\n".repeat(1_000), file.readText())
        val (blocked, reason) = write("ulimit -f 2;")
        assertEquals(44, blocked)
        assertTrue(reason, "was not changed" in reason)
        assertEquals("old\n".repeat(1_000), file.readText())
        assertEquals(0, write("").first)
        assertEquals(200_000L, file.length())
        assertEquals(listOf("notes"), fake.remoteHome.list()!!.toList())
    }

    @Test fun oneKeyIsShownWithTheCommandThatShowsItOnTheComputer() {
        val ed = HostKey("ssh-ed25519", hostKey)
        val rsa = HostKey("ssh-rsa", blob("ssh-rsa", 2))
        val ec = HostKey("ecdsa-sha2-nistp256", blob("ecdsa-sha2-nistp256", 3))
        assertEquals(ed, SshTarget.toConfirm(listOf(rsa, ec, ed)))
        assertEquals(ec, SshTarget.toConfirm(listOf(rsa, ec)))
        assertEquals("ssh-keygen -lf /etc/ssh/ssh_host_ecdsa_key.pub", ComputersLogic.fingerprintCommand(ec, windows = false))
    }
}
