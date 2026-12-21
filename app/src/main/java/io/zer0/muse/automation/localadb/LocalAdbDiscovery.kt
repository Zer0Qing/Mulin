package io.zer0.muse.automation.localadb

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import io.zer0.common.Logger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.Socket

internal object LocalAdbDiscovery {
    const val CONNECT_SERVICE_TYPE = "_adb-tls-connect._tcp."
    const val PAIRING_SERVICE_TYPE = "_adb-tls-pairing._tcp."
    private const val DISCOVERY_TIMEOUT_MS = 8_000L
    private const val RESOLVE_TIMEOUT_MS = 1_500L
    private const val TCP_FALLBACK_TIMEOUT_MS = 120
    private const val TCP_FALLBACK_CONCURRENCY = 24
    internal val DEFAULT_DYNAMIC_PORT_RANGE: IntRange = 30000..49151

    sealed interface Result {
        data class Found(val port: Int) : Result
        data object NotFound : Result
        data object Failed : Result
    }

    /**
     * Discovers the local wireless debugging connect port via mDNS/NSD.
     * Kept backward compatible with callers and tests expecting [Result].
     */
    suspend fun find(context: Context): Result = find(context, CONNECT_SERVICE_TYPE, preferredPort = null)

    /**
     * Discovers a local wireless debugging service port by DNS-SD [serviceType],
     * ranking [preferredPort] first when multiple local endpoints are advertised.
     */
    @Suppress("DEPRECATION")
    suspend fun find(
        context: Context,
        serviceType: String = CONNECT_SERVICE_TYPE,
        preferredPort: Int? = null,
    ): Result {
        val manager = context.getSystemService(NsdManager::class.java) ?: return Result.Failed
        val candidates = Channel<NsdServiceInfo>(32)
        val listener = object : NsdManager.DiscoveryListener {
            override fun onDiscoveryStarted(type: String) = Unit
            override fun onDiscoveryStopped(type: String) = Unit
            override fun onServiceFound(service: NsdServiceInfo) {
                candidates.trySend(service)
            }
            override fun onServiceLost(service: NsdServiceInfo) = Unit
            override fun onStartDiscoveryFailed(type: String, code: Int) {
                candidates.close(IllegalStateException("Discovery failed ($code)"))
            }
            override fun onStopDiscoveryFailed(type: String, code: Int) {
                Logger.w("LocalAdbDiscovery", "Discovery cleanup failed ($code)")
            }
        }
        return try {
            val localAddresses = NetworkInterface.getNetworkInterfaces().asSequence()
                .flatMap { it.inetAddresses.asSequence() }.toSet()
            manager.discoverServices(serviceType, NsdManager.PROTOCOL_DNS_SD, listener)
            withTimeoutOrNull(DISCOVERY_TIMEOUT_MS) {
                val foundPorts = linkedSetOf<Int>()
                for (candidate in candidates) {
                    val answer = CompletableDeferred<NsdServiceInfo?>()
                    val started = runCatching {
                        manager.resolveService(
                            candidate,
                            object : NsdManager.ResolveListener {
                                override fun onResolveFailed(service: NsdServiceInfo, code: Int) {
                                    answer.complete(null)
                                }
                                override fun onServiceResolved(service: NsdServiceInfo) {
                                    answer.complete(service)
                                }
                            },
                        )
                    }.isSuccess
                    if (!started) continue
                    val service = withTimeoutOrNull(RESOLVE_TIMEOUT_MS) { answer.await() } ?: continue
                    val isLocal = service.host?.isLoopbackAddress == true || service.host in localAddresses
                    if (isLocal && LocalWirelessDebugging.validPort(service.port)) {
                        if (preferredPort == null || service.port == preferredPort) {
                            return@withTimeoutOrNull Result.Found(service.port)
                        }
                        foundPorts.add(service.port)
                    }
                }
                foundPorts.firstOrNull()?.let { Result.Found(it) } ?: Result.NotFound
            } ?: Result.NotFound
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            Logger.w("LocalAdbDiscovery", "Local debugging discovery failed", error)
            Result.Failed
        } finally {
            candidates.close()
            runCatching { manager.stopServiceDiscovery(listener) }
                .onFailure { Logger.w("LocalAdbDiscovery", "Could not stop discovery", it) }
        }
    }

    /**
     * Controlled loopback TCP probe fallback used only when mDNS discovery returns
     * [Result.NotFound] or [Result.Failed] (for example on ROMs where local DNS-SD is
     * throttled or temporarily unavailable).
     *
     * Callers must validate any returned port with an authenticated ADB TLS handshake
     * and `id -u == 2000` before treating it as a live debugging endpoint.
     */
    suspend fun findLoopbackOpenPorts(
        portRange: IntRange = DEFAULT_DYNAMIC_PORT_RANGE,
        preferredPort: Int? = null,
        connectTimeoutMs: Int = TCP_FALLBACK_TIMEOUT_MS,
        maxConcurrency: Int = TCP_FALLBACK_CONCURRENCY,
        probe: (String, Int, Int) -> Boolean = ::tcpConnectProbe,
    ): List<Int> = withContext(Dispatchers.IO) {
        val ordered = buildList {
            if (preferredPort != null && LocalWirelessDebugging.validPort(preferredPort)) {
                add(preferredPort)
            }
            for (port in portRange) {
                if (port != preferredPort && LocalWirelessDebugging.validPort(port)) {
                    add(port)
                }
            }
        }
        val semaphore = Semaphore(maxConcurrency.coerceIn(1, 32))
        coroutineScope {
            ordered.chunked(256).flatMap { batch ->
                batch.map { port ->
                    async {
                        semaphore.withPermit {
                            if (probe(LocalWirelessDebugging.LOOPBACK, port, connectTimeoutMs)) port else null
                        }
                    }
                }.awaitAll().filterNotNull()
            }
        }
    }

    internal fun tcpConnectProbe(host: String, port: Int, timeoutMs: Int): Boolean =
        try {
            Socket().use { socket ->
                socket.connect(InetSocketAddress(host, port), timeoutMs)
                true
            }
        } catch (_: Exception) {
            false
        }
}
