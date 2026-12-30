package moe.n4tsu.dextop.linux

import android.content.Context
import com.eggman.backstage.linux.LinuxHost
import com.eggman.backstage.linux.LinuxUnavailable
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject
import kotlin.coroutines.resume

/**
 * Dextop's Linux containers for the agent library. Commands go straight to the service on threads of their own:
 * [LinuxContainerClient.call] shares one thread with the Linux page, which a long command would block.
 */
internal class BackstageLinuxHost(private val context: Context) : LinuxHost {
    override val privileged: Boolean get() = !LinuxExecutionMode.android(context)

    private suspend fun service(): ILinuxContainerService {
        LinuxContainerClient.service()?.let { return it }
        LinuxContainerClient.connect(context)
        return withTimeoutOrNull(CONNECT_MS) {
            var service = LinuxContainerClient.service()
            while (service == null) { delay(100); service = LinuxContainerClient.service() }
            service
        } ?: throw LinuxUnavailable(if (privileged) "The Linux service did not start. Check Shizuku or Stellar, or switch Linux to app permissions on the Linux page."
            else "The Linux service did not start. Open the Linux page once and try again.")
    }

    private suspend fun <T> remote(name: String, action: (ILinuxContainerService) -> T): T {
        val service = service()
        val result = suspendCancellableCoroutine<Result<T>> { waiting ->
            Thread({
                val answer = runCatching { action(service) }
                if (waiting.isActive) waiting.resume(answer)
            }, "BackstageLinux-$name").apply { isDaemon = true }.start()
        }
        return result.getOrThrow()
    }

    override suspend fun containers(): List<LinuxHost.Container> {
        val list = JSONArray(remote("list") { it.listContainers() })
        return (0 until list.length()).mapNotNull(list::optJSONObject).map {
            LinuxHost.Container(it.optString("id"), it.optString("name"), it.optString("distro"),
                it.optString("state") == "installed", it.optBoolean("running") || it.optBoolean("appsRunning"))
        }
    }

    override suspend fun run(containerId: String, script: String, timeoutSeconds: Int): LinuxHost.Output {
        val answer = JSONObject(remote("run") { it.runCommand(containerId, script, timeoutSeconds) })
        return LinuxHost.Output(answer.getInt("exitCode"), answer.optString("output"))
    }

    override fun folders(containerId: String): List<LinuxHost.Folder> =
        if (!LinuxFolders.active(context)) emptyList()
        else LinuxFolders.list(LinuxFolders.scope(context, containerId)).map {
            LinuxHost.Folder(it["name"] as String, it["path"] as String, it["granted"] as Boolean)
        }

    /** Sharing the storage is a choice per container. Without a container or a running service only Android's permission decides. */
    override fun storagePath(containerId: String): String? {
        if (!privileged && !android.os.Environment.isExternalStorageManager()) return null
        val sharing = if (containerId.isEmpty()) JSONObject() else LinuxSharing.remote(containerId)
        return STORAGE.takeIf { !sharing.has("wholeStorage") || LinuxSharing.wholeStorageEnabled(context, sharing) }
    }

    override fun pickFolder(containerId: String) {
        if (LinuxFolders.active(context)) LinuxFolders.pick(LinuxFolders.scope(context, containerId))
    }

    override fun removeFolder(containerId: String, name: String) =
        LinuxFolders.remove(LinuxFolders.scope(context, containerId), name)

    private companion object {
        const val CONNECT_MS = 20_000L
        const val STORAGE = "/media/storage/emulated/0"
    }
}
