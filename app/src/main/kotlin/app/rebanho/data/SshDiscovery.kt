package app.rebanho.data

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.util.Log
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** A computer on the local network that takes SSH logins (macOS Remote Login announces itself). */
data class FoundComputer(val name: String, val host: String, val port: Int)

/**
 * Looks for `_ssh._tcp` services with mDNS while started. Resolves them one at a time, since
 * older Androids refuse a second resolve while one is running.
 */
class SshDiscovery(context: Context) {
    private val nsd = context.getSystemService(Context.NSD_SERVICE) as NsdManager
    private val _found = MutableStateFlow<List<FoundComputer>>(emptyList())
    val found: StateFlow<List<FoundComputer>> = _found.asStateFlow()

    private val queue = ArrayDeque<NsdServiceInfo>()
    private var resolving = false
    private var listener: NsdManager.DiscoveryListener? = null

    fun start() {
        if (listener != null) return
        val l = object : NsdManager.DiscoveryListener {
            override fun onDiscoveryStarted(serviceType: String) {}
            override fun onDiscoveryStopped(serviceType: String) {}
            override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) { Log.i(TAG, "discovery failed: $errorCode"); listener = null }
            override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) {}
            override fun onServiceFound(info: NsdServiceInfo) = synchronized(this@SshDiscovery) {
                queue.addLast(info); next()
            }
            override fun onServiceLost(info: NsdServiceInfo) {
                _found.value = _found.value.filterNot { it.name == info.serviceName }
            }
        }
        listener = l
        runCatching { nsd.discoverServices("_ssh._tcp.", NsdManager.PROTOCOL_DNS_SD, l) }
            .onFailure { Log.i(TAG, "discovery", it); listener = null }
    }

    fun stop() {
        listener?.let { runCatching { nsd.stopServiceDiscovery(it) } }
        listener = null
        synchronized(this) { queue.clear() }
    }

    private fun next() {
        if (resolving) return
        val info = queue.removeFirstOrNull() ?: return
        resolving = true
        @Suppress("DEPRECATION")
        nsd.resolveService(info, object : NsdManager.ResolveListener {
            override fun onResolveFailed(serviceInfo: NsdServiceInfo, errorCode: Int) = done(null)
            override fun onServiceResolved(serviceInfo: NsdServiceInfo) {
                val address = serviceInfo.host
                // IPv4 reads best and works everywhere; an IPv6 link-local address needs its zone.
                val host = address?.hostAddress?.takeIf { address is java.net.Inet4Address } ?: address?.hostAddress?.substringBefore('%')
                done(host?.let { FoundComputer(serviceInfo.serviceName, it, serviceInfo.port) })
            }
        })
    }

    private fun done(found: FoundComputer?) = synchronized(this) {
        if (found != null) _found.value = (_found.value.filterNot { it.name == found.name } + found).sortedBy { it.name.lowercase() }
        resolving = false
        next()
    }

    private companion object { const val TAG = "SshDiscovery" }
}
