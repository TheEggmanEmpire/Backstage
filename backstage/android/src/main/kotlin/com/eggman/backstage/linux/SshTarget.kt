package com.eggman.backstage.linux

import com.eggman.backstage.data.Computer
import java.security.MessageDigest
import java.util.Base64

/** A computer could not be reached or refused the work. [hostKey]: it did not show a host key the user confirmed. */
class ComputerError(message: String, val hostKey: Boolean = false, val sshMissing: Boolean = false) : java.io.IOException(message)

/** One public key a computer identifies itself with. */
data class HostKey(val type: String, val key: String) {
    /** The form `ssh-keygen -l` shows. */
    val fingerprint: String get() = "SHA256:" + Base64.getEncoder().withoutPadding().encodeToString(MessageDigest.getInstance("SHA-256").digest(Base64.getDecoder().decode(key)))
    val label: String get() = type.removePrefix("ssh-").removePrefix("ecdsa-sha2-").let { if (it.startsWith("nistp")) "ECDSA" else it.uppercase() }
}

/** Checks a [Computer] before it reaches a command line or a file of the SSH client, and reads and writes host keys. */
object SshTarget {
    private val NAME = Regex("[A-Za-z0-9_]([A-Za-z0-9_-]*[A-Za-z0-9_])?(\\.[A-Za-z0-9_]([A-Za-z0-9_-]*[A-Za-z0-9_])?)*\\.?")
    private val IPV6 = Regex("[0-9A-Fa-f:]{2,39}(\\.[0-9]{1,3}){0,3}")
    private val USER = Regex("[\\p{L}\\p{N}_.][\\p{L}\\p{N}_.@\\\\+-]{0,127}")
    private val KEY_TYPES = setOf("ssh-ed25519", "ssh-rsa", "ecdsa-sha2-nistp256", "ecdsa-sha2-nistp384", "ecdsa-sha2-nistp521",
        "sk-ssh-ed25519@openssh.com", "sk-ecdsa-sha2-nistp256@openssh.com")

    private val ORDER = listOf("ssh-ed25519", "ecdsa-", "ssh-rsa")

    /** [host] as the SSH client compares it: without the brackets of an IPv6 address, in lower case. */
    fun host(host: String): String = host.trim().let { if (it.startsWith("[") && it.endsWith("]")) it.substring(1, it.length - 1) else it }.lowercase(java.util.Locale.ROOT)

    fun hostProblem(host: String): String? {
        val h = host(host)
        return when {
            h.isEmpty() -> "Enter the computer's name or IP address."
            h.length > 253 -> "The address is too long."
            ':' in h -> if (IPV6.matches(h) && h.count { it == ':' } >= 2) null else "This is not a valid IPv6 address. The port has its own field."
            !NAME.matches(h) -> "Only a host name or an IP address, for example 192.168.1.20 or mac.local."
            else -> null
        }
    }

    fun userProblem(user: String): String? = when {
        user.isEmpty() -> "Enter the user name on the computer."
        !USER.matches(user) || user.endsWith("\\") -> "Letters, digits and . _ - @ + \\ only, not starting with a dash."
        else -> null
    }

    /** What is wrong with the stored settings of [c], or null. */
    fun problem(c: Computer): String? = hostProblem(c.host) ?: userProblem(c.user) ?: when {
        c.port !in 1..65535 -> "The port must be between 1 and 65535."
        c.privateKey.isBlank() && c.password.isEmpty() -> "Enter a password or a private key."
        (c.password + c.passphrase).any { it == '\n' || it == '\r' || it == '\u0000' } -> "A password cannot contain line breaks."
        c.privateKey.isNotBlank() && !(c.privateKey.trimStart().startsWith("-----BEGIN ") && '\u0000' !in c.privateKey) ->
            "This is not a private key. It starts with -----BEGIN."
        else -> null
    }

    /** The address as shown to the user. */
    fun address(c: Computer): String = "${c.user}@${host(c.host)}" + if (c.port == 22) "" else " port ${c.port}"

    private fun pattern(c: Computer): String = host(c.host).let { if (c.port == 22) it else "[$it]:${c.port}" }

    /**
     * The one of [keys] the user is asked to compare, and the only one that is stored. The client asks a computer for the
     * kind of key it knows, so the others are not needed.
     */
    fun toConfirm(keys: List<HostKey>): HostKey = keys.minBy { k -> ORDER.indexOfFirst { k.type.startsWith(it) }.let { if (it < 0) ORDER.size else it } }

    fun knownHosts(c: Computer, keys: List<HostKey>): String = keys.joinToString("") { "${pattern(c)} ${it.type} ${it.key}\n" }

    /** The keys in [text] (the output of ssh-keyscan or a known_hosts file) that belong to [c]; everything else is skipped. */
    fun keys(c: Computer, text: String): List<HostKey> = text.lineSequence().mapNotNull { line ->
        val parts = line.trim().split(' ')
        if (parts.size < 3 || parts[0].lowercase(java.util.Locale.ROOT) != pattern(c) || parts[1] !in KEY_TYPES) return@mapNotNull null
        val blob = runCatching { Base64.getDecoder().decode(parts[2]) }.getOrNull() ?: return@mapNotNull null
        // The key names its own type once more: length, then the name.
        val name = parts[1].toByteArray()
        val valid = blob.size > 4 + name.size && java.nio.ByteBuffer.wrap(blob).int == name.size && blob.copyOfRange(4, 4 + name.size).contentEquals(name)
        if (valid) HostKey(parts[1], parts[2]) else null
    }.distinct().toList()
}
