package com.eggman.backstage.linux

import com.eggman.backstage.data.Computer
import com.eggman.backstage.testutil.LocalLinuxHost
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.net.ServerSocket
import java.net.Socket

/** The real OpenSSH client against a real OpenSSH server on this machine's loopback, where both are installed. */
class SshServerTest {
    @get:Rule val folder = TemporaryFolder()
    private val client by lazy { SshClient(LocalLinuxHost(folder.root), "c1") }
    private var server: Process? = null
    private val port = ServerSocket(0).use { it.localPort }
    private val passphrase = "open 'sesame' \$x"
    private lateinit var computer: Computer

    private fun keygen(name: String, pass: String): String {
        val file = File(folder.root, name)
        assertEquals(0, ProcessBuilder("ssh-keygen", "-q", "-t", "ed25519", "-N", pass, "-f", file.path).start().waitFor())
        return file.readText()
    }

    private fun serve(hostKey: String) {
        server?.destroy(); server?.waitFor()
        val config = File(folder.root, "sshd_config").apply {
            writeText("ListenAddress 127.0.0.1\nPort $port\nHostKey ${folder.root.path}/$hostKey\nPidFile none\nUsePAM no\nStrictModes no\n" +
                "AuthorizedKeysFile ${folder.root.path}/authorized\nPasswordAuthentication no\n")
        }
        server = ProcessBuilder("/usr/sbin/sshd", "-D", "-e", "-f", config.path).redirectErrorStream(true).redirectOutput(File(folder.root, "sshd.log")).start()
        val up = (1..50).any { runCatching { Socket("127.0.0.1", port).close() }.isSuccess.also { ok -> if (!ok) Thread.sleep(100) } }
        assumeTrue(File(folder.root, "sshd.log").readText(), up)
    }

    @Before fun start() {
        assumeTrue(listOf("/usr/sbin/sshd", "/usr/bin/ssh", "/usr/bin/ssh-keygen", "/usr/bin/ssh-keyscan", "/usr/bin/setsid", "/bin/bash").all { File(it).exists() })
        keygen("host1", ""); keygen("host2", "")
        val key = keygen("user", passphrase)
        File(folder.root, "authorized").writeText(File(folder.root, "user.pub").readText())
        serve("host1")
        computer = Computer("1", "Here", "127.0.0.1", System.getProperty("user.name"), port, privateKey = key, passphrase = passphrase)
        val keys = runBlocking { client.scan(computer) }
        val shown = ProcessBuilder("ssh-keygen", "-lf", "${folder.root.path}/host1.pub").start().inputStream.reader().readText()
        assertTrue(shown, keys.single().fingerprint in shown)
        computer = computer.copy(knownHosts = SshTarget.knownHosts(computer, keys))
    }

    @After fun stop() { server?.destroy() }

    @Test fun commandsAndFilesWorkWithAProtectedKey() = runBlocking {
        val r = client.run(computer, "echo \"it's here\"; echo bad >&2; exit 5", 30)
        assertEquals("it's here\nbad", r.output)
        assertEquals(5, r.exitCode)
        val data = ByteArray(2_000_000) { (it * 13).toByte() }
        client.write(computer, "${folder.root.path}/dir x/ü'.bin", data)
        assertArrayEquals(data, client.read(computer, "${folder.root.path}/dir x/ü'.bin").bytes)
        assertTrue("No such file" in assertThrows(ComputerError::class.java) { runBlocking { client.read(computer, "${folder.root.path}/none") } }.message!!)
    }

    @Test fun aServerWithAnotherKeyIsRefused() {
        serve("host2")
        val e = assertThrows(ComputerError::class.java) { runBlocking { client.run(computer, "touch '${folder.root.path}/ran'", 30) } }
        assertTrue(e.message!!, e.hostKey)
        assertTrue(!File(folder.root, "ran").exists())
    }

    @Test fun wrongSignInsAreRefused() {
        fun message(c: Computer) = assertThrows(ComputerError::class.java) { runBlocking { client.run(c, "id", 30) } }.message!!
        assertTrue("the key and its passphrase" in message(computer.copy(passphrase = "wrong")))
        assertTrue("refused the sign-in" in message(computer.copy(privateKey = keygen("stranger", ""), passphrase = "")))
        server?.destroy(); server?.waitFor()
        assertTrue("cannot be reached" in message(computer))
    }

    @Test fun aServerThatOffersOtherKeysAsWellStillShowsTheConfirmedOne() = runBlocking {
        assertEquals(0, ProcessBuilder("ssh-keygen", "-q", "-t", "rsa", "-N", "", "-f", "${folder.root.path}/host3").start().waitFor())
        serve("host3\nHostKey ${folder.root.path}/host1")
        val keys = client.scan(computer)
        assertEquals(2, keys.size)
        for (key in keys) assertEquals("ok", client.run(computer.copy(knownHosts = SshTarget.knownHosts(computer, listOf(key))), "echo ok", 30).output)
        serve("host3")
        assertTrue(assertThrows(ComputerError::class.java) { runBlocking { client.run(computer, "true", 30) } }.hostKey)
    }
}
