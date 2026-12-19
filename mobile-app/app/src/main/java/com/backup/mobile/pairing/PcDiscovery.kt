package com.backup.mobile.pairing

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.net.wifi.WifiManager
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.resume
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull

/** Discovery abstraction so DNS-SD fallback and DHCP reconnect can be unit-tested deterministically. */
fun interface LanDiscovery {
    suspend fun find(pin: String): Pair<String, Int>?
}

/** DNS-SD is only an address hint. Every candidate must still pass the pinned TLS handshake. */
class PcDiscovery(context: Context) : LanDiscovery {
    private val appContext = context.applicationContext
    private val nsd = appContext.getSystemService(NsdManager::class.java)
    private val wifi = appContext.getSystemService(WifiManager::class.java)

    @Suppress("DEPRECATION")
    override suspend fun find(pin: String): Pair<String, Int>? = withTimeoutOrNull(6_000L) {
        suspendCancellableCoroutine { continuation ->
            val pending = ArrayDeque<NsdServiceInfo>()
            var resolving = false
            val closed = AtomicBoolean()
            val multicastLock = runCatching {
                wifi?.createMulticastLock("cloudroid-mdns")?.apply {
                    setReferenceCounted(false)
                    acquire()
                }
            }.getOrNull()
            lateinit var listener: NsdManager.DiscoveryListener
            fun close() {
                if (closed.compareAndSet(false, true)) {
                    runCatching { nsd.stopServiceDiscovery(listener) }
                    runCatching { if (multicastLock?.isHeld == true) multicastLock.release() }
                }
            }
            fun resolveNext() {
                if (resolving || pending.isEmpty() || closed.get()) return
                resolving = true
                val service = pending.removeFirst()
                val callback = object : NsdManager.ResolveListener {
                    override fun onResolveFailed(info: NsdServiceInfo, code: Int) {
                        resolving = false
                        resolveNext()
                    }

                    override fun onServiceResolved(info: NsdServiceInfo) {
                        val host = info.host?.hostAddress
                        val fingerprint = info.attributes["fp"]?.decodeToString()
                        if (fingerprint.equals(pin, ignoreCase = true) && host != null &&
                            PairingQrParser.isLocalNetworkHost(host) &&
                            info.port in 1..65535 && continuation.isActive
                        ) {
                            close()
                            continuation.resume(host to info.port)
                        } else {
                            resolving = false
                            resolveNext()
                        }
                    }
                }
                runCatching { nsd.resolveService(service, callback) }.onFailure {
                    resolving = false
                    resolveNext()
                }
            }
            listener = object : NsdManager.DiscoveryListener {
                override fun onServiceFound(info: NsdServiceInfo) {
                    if (pending.size < 16) pending.addLast(info)
                    resolveNext()
                }

                override fun onStartDiscoveryFailed(type: String, code: Int) {
                    close()
                    if (continuation.isActive) continuation.resume(null)
                }

                override fun onServiceLost(info: NsdServiceInfo) = Unit
                override fun onDiscoveryStarted(type: String) = Unit
                override fun onDiscoveryStopped(type: String) = Unit
                override fun onStopDiscoveryFailed(type: String, code: Int) = Unit
            }
            runCatching { nsd.discoverServices("_mobilebackup._tcp.", NsdManager.PROTOCOL_DNS_SD, listener) }
                .onFailure {
                    close()
                    if (continuation.isActive) continuation.resume(null)
                }
            continuation.invokeOnCancellation { close() }
        }
    }
}
