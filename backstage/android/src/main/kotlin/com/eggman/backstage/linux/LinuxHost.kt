package com.eggman.backstage.linux

/**
 * The Linux containers of the app this library is built into. The glue registers the implementation in
 * [LinuxHosts.current]; without one (standalone builds) no Linux tool is offered.
 */
interface LinuxHost {
    data class Container(val id: String, val name: String, val distro: String, val installed: Boolean, val running: Boolean = false)
    /** [exitCode] is -1 when the command ran out of time. [text] is stdout and stderr in one, cut after 64,000 characters. */
    data class Output(val exitCode: Int, val text: String)
    /** A folder of the phone the user picked for a container; [path] is where Linux sees it. */
    data class Folder(val name: String, val path: String, val granted: Boolean)

    /** Linux runs as Android's shell user instead of this app's own user. */
    val privileged: Boolean

    /** Connects to the Linux service when needed. Throws with a readable message when it is unavailable. */
    suspend fun containers(): List<Container>

    /**
     * Runs [script] with the container's /bin/sh as (emulated) root and waits for it, at most [timeoutSeconds] (1..3600).
     * Cancelling the caller stops waiting, not the command: see [LinuxShell].
     */
    suspend fun run(containerId: String, script: String, timeoutSeconds: Int): Output

    /** The picked folders. Empty when Linux reads the phone's storage by path ([storagePath]). */
    fun folders(containerId: String): List<Folder> = emptyList()
    /** Where Linux sees the phone's whole shared storage, or null when it only sees [folders]. */
    fun storagePath(containerId: String): String? = null
    /** Opens Android's folder picker for [containerId]. */
    fun pickFolder(containerId: String) = Unit
    fun removeFolder(containerId: String, name: String) = Unit
}

object LinuxHosts {
    @Volatile var current: LinuxHost? = null
}
