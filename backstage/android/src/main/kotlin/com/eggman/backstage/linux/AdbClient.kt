package com.eggman.backstage.linux

class AdbError(message: String, val adbMissing: Boolean = false) : java.io.IOException(message)

/**
 * Reaches other Android devices with the adb program of the Linux container.
 *
 * Every call runs its own adb server for as long as the call takes. The server listens on an abstract socket with a random
 * name instead of adb's usual TCP port, so no other app on the phone can use the connections. The key that the other
 * devices trust stays in the Linux user's home folder.
 */
class AdbClient(private val shell: LinuxShell) {
    /** Connects to [address] and runs [script] there; in it `adb` already means this device. */
    suspend fun run(address: String, script: String, timeoutSeconds: Int, maxOutput: Int = 30_000): LinuxShell.Result {
        val device = LinuxShell.quote(address)
        return finish(shell.run(server("out=\$(timeout 40 adb connect $device 2>&1)\n" +
            // Classic debugging asks on the other device whether this key may connect.
            "case \"\$out\" in *authenticate*) timeout 30 adb -s $device wait-for-device >/dev/null 2>&1 && out='connected' ;; esac\n" +
            "case \"\$out\" in connected*|already*) ;; *) printf '%s%s\\n' '$FAILED' \"\$out\"; exit 98 ;; esac\n" +
            "export ANDROID_SERIAL=$device\n$script"), timeoutSeconds = timeoutSeconds + CONNECT_SECONDS, maxOutput = maxOutput))
    }

    /** Pairs with the device that shows [code]. The code is in no process arguments, neither adb's nor those of the script. */
    suspend fun pair(address: String, code: String) {
        val script = server("printf '%s\\n' ${LinuxShell.quote(code)} | timeout 40 adb pair ${LinuxShell.quote(address)} 2>&1")
        val r = finish(try { shell.runPrivately(script, timeoutSeconds = 90) } catch (e: LinuxProcessError) { throw AdbError(e.message.orEmpty()) })
        if ("uccessfully paired" !in r.output) throw AdbError("Pairing failed. The pairing dialog must stay open on the other device while pairing, and its address and code change every time it opens. " +
            r.output.substringAfter("pairing code:").trim().takeLast(300))
    }

    /** Installs adb with the package manager of the container. */
    suspend fun install(): LinuxShell.Result = shell.run(INSTALL, timeoutSeconds = 900, maxOutput = 4_000)

    private fun server(script: String) = "command -v adb >/dev/null || { echo $NO_ADB; exit 97; }\n" +
        "d=\$(mktemp -d) && mkfifo \"\$d/ready\" || exit 1\n" +
        "trap 'kill \$server 2>/dev/null; rm -rf \"\$d\"' EXIT\n" +
        "exec 3<>\"\$d/ready\"\n" +
        "export ADB_SERVER_SOCKET=localabstract:backstage-${LinuxShell.newId()} ADB_MDNS_AUTO_CONNECT=0\n" +
        "adb server nodaemon --reply-fd 3 >/dev/null 2>\"\$d/log\" &\nserver=\$!\n" +
        "read -r -t 20 ok <&3 && [ \"\$ok\" = OK ] || { printf '%s%s\\n' '$FAILED' \"adb did not start: \$(tail -c 300 \"\$d/log\")\"; exit 98; }\nexec 3>&-\n" + script

    private fun finish(r: LinuxShell.Result): LinuxShell.Result {
        if (r.exitCode == 97 && NO_ADB in r.output) throw AdbError("adb is not installed in Linux.", adbMissing = true)
        if (r.exitCode == 98 && FAILED in r.output) throw failure(r.output.substringAfterLast(FAILED).trim().take(400))
        return r
    }

    private fun failure(text: String) = AdbError(when {
        "authenticate" in text -> "The device answered but does not trust this phone yet. With Wireless debugging: pair it first (adb_device_pair). With classic debugging on port 5555: allow the connection on its screen and try again."
        "refused" in text || "timed out" in text || "No route" in text || "unreachable" in text ->
            "The device cannot be reached at this address. Both devices must be in the same network with debugging on. The port of Wireless debugging changes whenever it is switched on: adb_devices shows the current one. ($text)"
        else -> "The connection failed: $text"
    })

    companion object {
        private const val NO_ADB = "@backstage-no-adb"
        private const val FAILED = "@backstage-adb-failed "
        private const val CONNECT_SECONDS = 100

        const val INSTALL = "export DEBIAN_FRONTEND=noninteractive\n" +
            "if command -v apt-get >/dev/null; then apt-get update && apt-get install -y --no-install-recommends adb\n" +
            "elif command -v pacman >/dev/null; then pacman -S --noconfirm --needed android-tools || pacman -Sy --noconfirm --needed android-tools\n" +
            "elif command -v dnf >/dev/null; then dnf install -y android-tools\n" +
            "elif command -v apk >/dev/null; then apk add android-tools\n" +
            "elif command -v zypper >/dev/null; then zypper --non-interactive install android-tools\n" +
            "else echo 'No known package manager in this Linux. Install adb by hand.'; exit 1; fi || exit 1\n" +
            "command -v adb >/dev/null"
    }
}
