package com.eggman.backstage.linux

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import kotlinx.coroutines.CancellableContinuation
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.net.Inet4Address
import java.net.InetAddress
import java.net.NetworkInterface
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.coroutines.resume

/** Android devices in the local network that announce debugging, and the addresses that mean this phone itself. */
object AdbDiscovery {
    enum class Kind(val type: String) { READY("_adb-tls-connect._tcp"), PAIRING("_adb-tls-pairing._tcp"), CLASSIC("_adb._tcp") }
    data class Device(val name: String, val kind: Kind, val address: String)

    /** Looks around for [millis]. This phone's own services are left out. */
    @Suppress("DEPRECATION") // The replacement of resolveService needs Android 14.
    suspend fun find(context: Context, millis: Long = 5_000): List<Device> = withContext(Dispatchers.IO) {
        val nsd = context.getSystemService(NsdManager::class.java) ?: return@withContext emptyList()
        val seen = CopyOnWriteArrayList<Pair<Kind, NsdServiceInfo>>()
        val listeners = Kind.entries.map { kind -> kind to Listener { seen += kind to it } }
        val started = listeners.filter { (kind, listener) -> runCatching { nsd.discoverServices(kind.type, NsdManager.PROTOCOL_DNS_SD, listener) }.isSuccess }
        try { delay(millis) } finally { started.forEach { (_, l) -> runCatching { nsd.stopServiceDiscovery(l) } } }
        // Android resolves one service at a time.
        seen.distinctBy { (kind, info) -> kind to info.serviceName }.take(MAX).mapNotNull { (kind, info) ->
            val found = withTimeoutOrNull(3_000) { suspendCancellableCoroutine { c -> nsd.resolveService(info, Resolver(c)) } }
            val host = found?.host ?: return@mapNotNull null
            if (host !is Inet4Address || own(host)) null else Device(info.serviceName, kind, "${host.hostAddress}:${found.port}")
        }
    }

    /** Whether [host] leads back to this phone. */
    suspend fun isThisPhone(host: String): Boolean = withContext(Dispatchers.IO) {
        runCatching { InetAddress.getAllByName(host).any(::own) }.getOrDefault(false)
    }

    private fun own(a: InetAddress): Boolean = a.isLoopbackAddress || a.isAnyLocalAddress || runCatching { NetworkInterface.getByInetAddress(a) != null }.getOrDefault(false)

    private const val MAX = 20

    private class Listener(private val found: (NsdServiceInfo) -> Unit) : NsdManager.DiscoveryListener {
        override fun onServiceFound(info: NsdServiceInfo) = found(info)
        override fun onServiceLost(info: NsdServiceInfo) = Unit
        override fun onDiscoveryStarted(type: String) = Unit
        override fun onDiscoveryStopped(type: String) = Unit
        override fun onStartDiscoveryFailed(type: String, error: Int) = Unit
        override fun onStopDiscoveryFailed(type: String, error: Int) = Unit
    }

    private class Resolver(private val next: CancellableContinuation<NsdServiceInfo?>) : NsdManager.ResolveListener {
        override fun onServiceResolved(info: NsdServiceInfo) { if (next.isActive) next.resume(info) }
        override fun onResolveFailed(info: NsdServiceInfo, error: Int) { if (next.isActive) next.resume(null) }
    }
}
