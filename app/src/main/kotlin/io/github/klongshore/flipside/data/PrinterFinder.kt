package io.github.klongshore.flipside.data

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.net.wifi.WifiManager
import io.github.klongshore.flipside.core.bjnp.BjnpClient
import io.github.klongshore.flipside.core.bjnp.BjnpDevice
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.isActive
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.net.Inet4Address

/** Looks for printers on the network, both the AirPrint way and Canon's own way. */
class PrinterFinder(private val context: Context) {

    /** Emits each printer once, for as long as it's collected. */
    fun find(): Flow<SavedPrinter> = callbackFlow {
        val wifi = context.applicationContext.getSystemService(WifiManager::class.java)
        val lock = wifi?.createMulticastLock("flipside-find")?.apply { setReferenceCounted(false); runCatching { acquire() } }
        val nsd = context.getSystemService(NsdManager::class.java)
        val waiting = ArrayDeque<NsdServiceInfo>()
        var resolving = false

        // Android looks up one service at a time and refuses a second request while it's busy.
        fun resolveNext() {
            synchronized(waiting) {
                if (resolving) return
                val next = waiting.removeFirstOrNull() ?: return
                resolving = true
                @Suppress("DEPRECATION")
                nsd.resolveService(next, object : NsdManager.ResolveListener {
                    override fun onResolveFailed(info: NsdServiceInfo, code: Int) = done()
                    override fun onServiceResolved(info: NsdServiceInfo) {
                        @Suppress("DEPRECATION") val host = info.host
                        if (host is Inet4Address) {
                            val path = info.attributes["rp"]?.let { String(it) }?.ifBlank { null } ?: "ipp/print"
                            val name = info.attributes["ty"]?.let { String(it) }?.ifBlank { null } ?: info.serviceName
                            trySend(SavedPrinter(host.hostAddress.orEmpty(), name, info.port, "/" + path.trimStart('/')))
                        }
                        done()
                    }
                    private fun done() { synchronized(waiting) { resolving = false }; resolveNext() }
                })
            }
        }

        val listener = object : NsdManager.DiscoveryListener {
            override fun onServiceFound(info: NsdServiceInfo) { synchronized(waiting) { waiting.addLast(info) }; resolveNext() }
            override fun onServiceLost(info: NsdServiceInfo) {}
            override fun onDiscoveryStarted(type: String) {}
            override fun onDiscoveryStopped(type: String) {}
            override fun onStartDiscoveryFailed(type: String, code: Int) {}
            override fun onStopDiscoveryFailed(type: String, code: Int) {}
        }
        runCatching { nsd.discoverServices("_ipp._tcp", NsdManager.PROTOCOL_DNS_SD, listener) }

        launch(Dispatchers.IO) {
            while (isActive) {
                for (host in runCatching { BjnpClient.discover() }.getOrDefault(emptyList())) {
                    val model = runCatching { BjnpClient(host).identity(BjnpDevice.PRINTER)["MDL"] }.getOrNull()
                    trySend(SavedPrinter(host, if (model.isNullOrBlank()) "Canon printer" else "Canon $model"))
                }
                delay(4_000)
            }
        }
        awaitClose {
            runCatching { nsd.stopServiceDiscovery(listener) }
            runCatching { lock?.release() }
        }
    }.flowOn(Dispatchers.Default)
}
