package io.zer0.muse.automation.localadb

import android.content.Context
import android.database.ContentObserver
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.util.AtomicFile
import android.util.Base64
import io.github.muntashirakon.adb.AbsAdbConnectionManager
import io.github.muntashirakon.adb.BoundedAdbPairing
import io.zer0.common.Logger
import io.zer0.muse.automation.core.DeviceDispatchDenied
import io.zer0.muse.automation.core.beforeDeviceAutomationAction
import io.zer0.muse.automation.core.checkDeviceAutomationDispatch
import io.zer0.muse.data.SecureKeyStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.bouncycastle.asn1.x500.X500Name
import org.bouncycastle.cert.jcajce.JcaX509CertificateConverter
import org.bouncycastle.cert.jcajce.JcaX509v3CertificateBuilder
import org.bouncycastle.operator.jcajce.JcaContentSignerBuilder
import java.io.ByteArrayOutputStream
import java.io.EOFException
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import java.math.BigInteger
import java.net.ConnectException
import java.net.Socket
import java.net.SocketTimeoutException
import java.security.KeyFactory
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.PrivateKey
import java.security.SecureRandom
import java.security.cert.Certificate
import java.security.interfaces.RSAPrivateCrtKey
import java.security.spec.PKCS8EncodedKeySpec
import java.security.spec.RSAPublicKeySpec
import java.util.Date
import java.util.UUID
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLException

/** The only commands on this connection are the fixed probes and Muse UI actions below. */
internal class LocalWirelessDebugging(
    private val context: Context,
    scope: CoroutineScope,
) {
    enum class Status { DISCONNECTED, CONNECTED }
    enum class ConnectionPhase {
        NEEDS_PAIRING,
        AUTHORIZED,
        DISCOVERING,
        CONNECTING,
        CONNECTED,
        RECONNECTING,
        REQUIRES_INTERVENTION,
    }
    enum class WirelessSetting { ON, OFF, UNKNOWN }
    enum class SetupResult {
        PAIRED,
        CONNECTED,
        INVALID_INPUT,
        DEBUGGING_OFF,
        NO_IDENTITY,
        IDENTITY_ERROR,
        SHELL_UNAVAILABLE,
        PAIR_FAILED,
        PAIR_REJECTED,
        PAIR_TIMED_OUT,
        PAIR_PROTOCOL_ERROR,
        PAIR_TLS_ERROR,
        CONNECT_FAILED,
        CONNECT_TIMED_OUT,
        UNAUTHORIZED,
        PAIRING_EXPIRED,
        FORGET_FAILED,
        FORGOTTEN,
    }

    private val mutex = Mutex()
    private val identityFile = AtomicFile(File(context.noBackupFilesDir, "muse-local-adb-key"))
    private val lastPortFile = AtomicFile(File(context.noBackupFilesDir, "muse-local-adb-port"))
    private val packageName = context.packageName
    private var connection: MuseAdbConnection? = null
    private var observation: Observation? = null
    private val _status = MutableStateFlow(Status.DISCONNECTED)
    val status = _status.asStateFlow()
    private val _phase = MutableStateFlow(ConnectionPhase.NEEDS_PAIRING)
    val phase = _phase.asStateFlow()
    private val _lastPort = MutableStateFlow<Int?>(null)
    val lastPort = _lastPort.asStateFlow()
    private val _wirelessSetting = MutableStateFlow(WirelessSetting.UNKNOWN)
    val wirelessSetting = _wirelessSetting.asStateFlow()

    init {
        _lastPort.value = readLastPort()
        _phase.value = if (hasStoredIdentity()) ConnectionPhase.AUTHORIZED else ConnectionPhase.NEEDS_PAIRING
        if (supported) {
            val observer = object : ContentObserver(Handler(Looper.getMainLooper())) {
                override fun onChange(selfChange: Boolean) {
                    scope.launch {
                        val wasOff = _wirelessSetting.value == WirelessSetting.OFF
                        refresh()
                        if (wasOff && _wirelessSetting.value == WirelessSetting.ON && hasStoredIdentity()) {
                            autoReconnect()
                        }
                    }
                }
            }
            try {
                context.contentResolver.registerContentObserver(Settings.Global.getUriFor(ADB_WIFI_ENABLED), false, observer)
            } catch (e: SecurityException) {
                Logger.w(TAG, "Wireless debugging setting is not observable on this device", e)
            }
        }
    }

    suspend fun pair(port: Int?, code: String): SetupResult = mutex.withLock {
        if (!supported || !validPort(port) || !pairingCode.matches(code)) return@withLock SetupResult.INVALID_INPUT
        closeConnection()
        if (wirelessDebuggingOff()) return@withLock SetupResult.DEBUGGING_OFF
        attempt(
            "pair",
            onTimeout = { SetupResult.PAIR_TIMED_OUT },
            onFailure = ::classifyPairingFailure,
        ) {
            val started = SystemClock.elapsedRealtime()
            val key = identity(create = true) ?: return@attempt SetupResult.PAIR_FAILED
            val client = withContext(Dispatchers.IO) { MuseAdbConnection(key) }
            val remaining = OPERATION_TIMEOUT_MS - (SystemClock.elapsedRealtime() - started)
            if (remaining <= 0) return@attempt SetupResult.PAIR_TIMED_OUT
            withPairingSocket { socket ->
                val secret = code.toByteArray(Charsets.UTF_8)
                try {
                    BoundedAdbPairing.pair(
                        socket, requireNotNull(port), secret, client.getPrivateKey(), client.getCertificate(),
                        client.getDeviceName(), remaining.toInt(),
                    )
                } finally {
                    secret.fill(0)
                }
            }
            if (wirelessDebuggingOff()) SetupResult.DEBUGGING_OFF else SetupResult.PAIRED
        } ?: SetupResult.PAIR_FAILED
    }

    suspend fun connect(port: Int?): SetupResult = mutex.withLock {
        connectLocked(port)
    }

    /**
     * Bounded single-flight reconnection using the previously authorized identity:
     * 1) verifies an existing live connection,
     * 2) retries the last known connect port,
     * 3) discovers the dynamic TLS connect port via mDNS/NSD.
     *
     * Never bypasses Android pairing consent; stops immediately on unauthorized,
     * expired pairing, identity corruption, or disabled wireless debugging.
     */
    suspend fun autoReconnect(
        maxAttempts: Int = AUTO_RECONNECT_MAX_ATTEMPTS,
        backoffMs: List<Long> = AUTO_RECONNECT_BACKOFF_MS,
        discoverPort: suspend () -> LocalAdbDiscovery.Result = {
            LocalAdbDiscovery.find(context, LocalAdbDiscovery.CONNECT_SERVICE_TYPE, preferredPort = _lastPort.value)
        },
        delayFn: suspend (Long) -> Unit = { kotlinx.coroutines.delay(it) },
    ): SetupResult = mutex.withLock {
        if (!supported) return@withLock SetupResult.CONNECT_FAILED
        if (wirelessDebuggingOff()) {
            closeConnection()
            _phase.value = ConnectionPhase.REQUIRES_INTERVENTION
            return@withLock SetupResult.DEBUGGING_OFF
        }
        val active = connection
        if (active != null && active.isConnected && attempt("verify connection") { shell(active, "id -u")?.trim() } == SHELL_UID) {
            _phase.value = ConnectionPhase.CONNECTED
            return@withLock SetupResult.CONNECTED
        }
        if (!hasStoredIdentity()) {
            _phase.value = ConnectionPhase.NEEDS_PAIRING
            return@withLock SetupResult.NO_IDENTITY
        }
        _phase.value = ConnectionPhase.RECONNECTING
        var lastResult = SetupResult.CONNECT_FAILED
        val lastKnown = _lastPort.value
        if (validPort(lastKnown)) {
            lastResult = connectLocked(lastKnown)
            if (lastResult == SetupResult.CONNECTED || shouldAbortReconnect(lastResult)) {
                return@withLock lastResult
            }
        }
        val attempts = maxAttempts.coerceIn(1, 5)
        for (index in 0 until attempts) {
            _phase.value = ConnectionPhase.DISCOVERING
            val candidate = when (val discovered = discoverPort()) {
                is LocalAdbDiscovery.Result.Found -> discovered.port
                LocalAdbDiscovery.Result.NotFound,
                LocalAdbDiscovery.Result.Failed,
                -> null
            }
            if (candidate != null) {
                lastResult = connectLocked(candidate)
                if (lastResult == SetupResult.CONNECTED || shouldAbortReconnect(lastResult)) {
                    return@withLock lastResult
                }
            }
            if (index + 1 < attempts) {
                val wait = backoffMs.getOrElse(index) { backoffMs.lastOrNull() ?: 1_000L }
                if (wait > 0L) delayFn(wait)
            }
        }
        _phase.value = if (lastResult == SetupResult.UNAUTHORIZED || lastResult == SetupResult.IDENTITY_ERROR) {
            ConnectionPhase.REQUIRES_INTERVENTION
        } else {
            ConnectionPhase.AUTHORIZED
        }
        lastResult
    }

    private suspend fun connectLocked(port: Int?): SetupResult {
        if (!supported || !validPort(port)) return SetupResult.INVALID_INPUT
        closeConnection()
        if (wirelessDebuggingOff()) {
            _phase.value = ConnectionPhase.REQUIRES_INTERVENTION
            return SetupResult.DEBUGGING_OFF
        }
        _phase.value = ConnectionPhase.CONNECTING
        val result = attempt(
            "connect",
            onTimeout = { SetupResult.CONNECT_TIMED_OUT },
            onFailure = ::classifyConnectionFailure,
        ) {
            val key = identity(create = false) ?: return@attempt SetupResult.NO_IDENTITY
            val client = withContext(Dispatchers.IO) { MuseAdbConnection(key) }
            try {
                if (!runInterruptible(Dispatchers.IO) { client.connect(LOOPBACK, requireNotNull(port)) }) {
                    return@attempt SetupResult.CONNECT_FAILED
                }
                if (wirelessDebuggingOff()) return@attempt SetupResult.DEBUGGING_OFF
                if (shell(client, "id -u")?.trim() != SHELL_UID) return@attempt SetupResult.SHELL_UNAVAILABLE
                if (wirelessDebuggingOff()) return@attempt SetupResult.DEBUGGING_OFF
                connection = client
                _status.value = Status.CONNECTED
                _phase.value = ConnectionPhase.CONNECTED
                saveLastPort(requireNotNull(port))
                SetupResult.CONNECTED
            } finally {
                if (connection !== client) closeClient(client)
            }
        } ?: SetupResult.CONNECT_FAILED
        if (result != SetupResult.CONNECTED) {
            _phase.value = when (result) {
                SetupResult.NO_IDENTITY -> ConnectionPhase.NEEDS_PAIRING
                SetupResult.UNAUTHORIZED,
                SetupResult.PAIRING_EXPIRED,
                SetupResult.IDENTITY_ERROR,
                SetupResult.DEBUGGING_OFF,
                -> ConnectionPhase.REQUIRES_INTERVENTION
                else -> ConnectionPhase.AUTHORIZED
            }
        }
        return result
    }

    suspend fun refresh() = mutex.withLock {
        val settingOff = wirelessDebuggingOff()
        val client = connection ?: return@withLock
        if (settingOff || !client.isConnected) closeConnection()
    }

    suspend fun checkConnection(): SetupResult = mutex.withLock {
        if (wirelessDebuggingOff()) {
            closeConnection()
            return@withLock SetupResult.DEBUGGING_OFF
        }
        val client = connection ?: return@withLock SetupResult.CONNECT_FAILED
        if (client.isConnected && attempt("verify connection") { shell(client, "id -u")?.trim() } == SHELL_UID) {
            return@withLock SetupResult.CONNECTED
        }
        closeConnection()
        SetupResult.SHELL_UNAVAILABLE
    }

    suspend fun disconnect() = mutex.withLock { closeConnection() }

    suspend fun forget(): SetupResult = mutex.withLock {
        closeConnection()
        withContext(Dispatchers.IO) {
            identityFile.delete()
            lastPortFile.delete()
            _lastPort.value = null
            _phase.value = ConnectionPhase.NEEDS_PAIRING
            val identityPath = identityFile.baseFile.path
            val keyFiles = listOf(identityPath, "$identityPath.bak", "$identityPath.new")
            if (keyFiles.any { File(it).exists() }) SetupResult.FORGET_FAILED else SetupResult.FORGOTTEN
        }
    }

    private fun hasStoredIdentity(): Boolean = identityFile.baseFile.exists()

    private fun readLastPort(): Int? = runCatching {
        lastPortFile.readFully().toString(Charsets.UTF_8).trim().toIntOrNull()
    }.getOrNull()?.takeIf(::validPort)

    private fun saveLastPort(port: Int) {
        if (!validPort(port)) return
        _lastPort.value = port
        runCatching {
            val stream = lastPortFile.startWrite()
            try {
                stream.write(port.toString().toByteArray(Charsets.UTF_8))
                lastPortFile.finishWrite(stream)
            } catch (e: IOException) {
                lastPortFile.failWrite(stream)
                throw e
            }
        }.onFailure { Logger.w(TAG, "Could not persist last local ADB port", it) }
    }

    suspend fun execute(sessionId: String, command: LocalAdbUiCommand): String = mutex.withLock {
        val client = connection ?: return@withLock NOT_CONNECTED
        if (wirelessDebuggingOff() || !client.isConnected) {
            closeConnection()
            return@withLock NOT_CONNECTED
        }
        var dispatched = false
        val onDispatch: () -> Unit = { dispatched = true }
        val result = attempt("screen action") {
            when (command) {
                LocalAdbUiCommand.Read -> read(client, sessionId)
                is LocalAdbUiCommand.Tap -> act(client, sessionId, command.observation, command.node, onDispatch)
                is LocalAdbUiCommand.Back -> act(client, sessionId, command.observation, null, onDispatch)
            }
        }
        if (result == null || !client.isConnected || wirelessDebuggingOff()) {
            closeConnection()
        }
        result ?: if (dispatched) UNCONFIRMED_ACTION else NOT_CONNECTED
    }

    private suspend fun read(client: MuseAdbConnection, sessionId: String): String {
        checkDeviceAutomationDispatch()
        observation = null
        val screen = capture(client) ?: return WRONG_SCREEN
        if (screen.nodes.isEmpty()) return "沐聆当前页面没有可读取的控件。"
        val id = UUID.randomUUID().toString()
        observation = Observation(id, sessionId, SystemClock.elapsedRealtime(), screen)
        return buildString {
            appendLine("沐聆本机界面，observation=$id")
            screen.nodes.forEachIndexed { index, node ->
                appendLine("${index + 1}. ${node.label}${if (node.clickable) " [可点击]" else ""}")
            }
        }.trimEnd()
    }

    private suspend fun act(client: MuseAdbConnection, session: String, id: String, nodeIndex: Int?, onDispatch: () -> Unit): String {
        val prior = observation?.takeIf {
            it.id == id && it.session == session && SystemClock.elapsedRealtime() - it.createdAt <= OBSERVATION_TTL_MS
        } ?: return STALE_SCREEN

        // Consume approvals against one observed screen only, including failed attempts.
        observation = null
        val current = capture(client) ?: return WRONG_SCREEN
        if (current != prior.screen) return STALE_SCREEN
        val input = if (nodeIndex == null) {
            "input -d 0 keyevent 4"
        } else {
            val node = current.nodes.getOrNull(nodeIndex - 1)?.takeIf { it.clickable }
                ?: return "请选择读屏结果里的可点击控件。"
            "input -d 0 tap ${node.bounds.centerX} ${node.bounds.centerY}"
        }
        if (wirelessDebuggingOff() || foreground(client) != current.window) return WRONG_SCREEN
        return if (shell(client, input, onDispatch) != null) {
            "已发送操作。请重新读取沐聆界面，确认结果。"
        } else {
            UNCONFIRMED_ACTION
        }
    }

    private suspend fun capture(client: MuseAdbConnection): LocalAdbScreen? {
        val focus = foreground(client) ?: return null
        val path = "/data/local/tmp/muse-ui-${UUID.randomUUID()}.xml"
        val xml = shell(
            client,
            "trap 'rm -f $path' EXIT; " +
                "timeout 5 uiautomator dump --compressed $path >/dev/null 2>&1 && cat $path",
        ) ?: return null
        if (foreground(client) != focus) return null
        val nodes = parseLocalAdbNodes(xml, packageName) ?: return null
        return LocalAdbScreen(focus, nodes)
    }

    private suspend fun foreground(client: MuseAdbConnection): String? =
        shell(client, "dumpsys window displays")?.let { museFocusedWindow(it, packageName) }

    private suspend fun shell(client: MuseAdbConnection, command: String, onDispatch: (() -> Unit)? = null): String? =
        withTimeout(IO_TIMEOUT_MS) {
            withContext(Dispatchers.IO) {
                if (onDispatch != null) beforeDeviceAutomationAction() else checkDeviceAutomationDispatch()
                runInterruptible {
                    onDispatch?.invoke()
                    val end = "__MUSE_ADB_EXIT_${UUID.randomUUID()}__"
                    client.openStream("shell:$command; printf '\\n$end%s\\n' \$?")
                        .use { stream ->
                            val output = ByteArrayOutputStream()
                            val chunk = ByteArray(8_192)
                            val input = stream.openInputStream()
                            while (true) {
                                val count = input.read(chunk)
                                if (count < 0) break
                                if (output.size() + count > MAX_REPLY_BYTES) throw IOException("ADB reply exceeded the size limit")
                                output.write(chunk, 0, count)
                            }
                            val body = output.toString(Charsets.UTF_8.name()).trimEnd()
                            val status = body.substringAfterLast(end, missingDelimiterValue = "")
                            if (status == "0") body.substringBeforeLast(end).trimEnd() else null
                        }
                }
            }
        }

    private suspend fun identity(create: Boolean): KeyPair? = withContext(Dispatchers.IO) {
        val saved = try {
            identityFile.readFully().toString(Charsets.UTF_8)
        } catch (_: FileNotFoundException) {
            if (identityFile.baseFile.exists()) throw IOException("Cannot access the local debug credential")
            null
        }
        if (saved != null) {
            if (!saved.startsWith("enc_v1:")) throw IOException("Local debug credential is not encrypted")
            val encoded = SecureKeyStore.decryptOrNull(saved) ?: throw IOException("Cannot decrypt local debug credential")
            val factory = KeyFactory.getInstance("RSA")
            val privateKey = factory.generatePrivate(PKCS8EncodedKeySpec(Base64.decode(encoded, Base64.NO_WRAP)))
                as? RSAPrivateCrtKey ?: throw IOException("Unexpected local debug credential")
            val publicKey = factory.generatePublic(RSAPublicKeySpec(privateKey.modulus, privateKey.publicExponent))
            return@withContext KeyPair(publicKey, privateKey)
        }
        if (!create) return@withContext null
        val key = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair()
        val sealed = SecureKeyStore.encrypt(Base64.encodeToString(key.private.encoded, Base64.NO_WRAP))
        if (!sealed.startsWith("enc_v1:")) throw IOException("Cannot encrypt local debug credential")
        val stream = identityFile.startWrite()
        try {
            stream.write(sealed.toByteArray(Charsets.UTF_8))
            identityFile.finishWrite(stream)
        } catch (e: IOException) {
            identityFile.failWrite(stream)
            throw e
        }
        key
    }

    private fun wirelessDebuggingOff(): Boolean {
        val value = try {
            when (Settings.Global.getInt(context.contentResolver, ADB_WIFI_ENABLED, -1)) {
                0 -> WirelessSetting.OFF
                1 -> WirelessSetting.ON
                else -> WirelessSetting.UNKNOWN
            }
        } catch (e: SecurityException) {
            Logger.w(TAG, "Cannot read the wireless debugging switch", e)
            WirelessSetting.UNKNOWN
        }
        _wirelessSetting.value = value
        return value == WirelessSetting.OFF
    }

    private suspend fun closeConnection() {
        val client = connection
        connection = null
        observation = null
        _status.value = Status.DISCONNECTED
        if (client != null) closeClient(client)
    }

    private suspend fun closeClient(client: MuseAdbConnection) = withContext(Dispatchers.IO + kotlinx.coroutines.NonCancellable) {
        try {
            client.close()
        } catch (e: IOException) {
            Logger.w(TAG, "Could not close the local ADB client", e)
        }
    }

    private suspend fun <T> attempt(
        action: String,
        onTimeout: () -> T? = { null },
        onFailure: (Throwable) -> T? = { null },
        block: suspend () -> T,
    ): T? = try {
        withTimeout(OPERATION_TIMEOUT_MS) { block() }
    } catch (e: TimeoutCancellationException) {
        Logger.w(TAG, "Local ADB $action timed out")
        onTimeout()
    } catch (e: CancellationException) {
        throw e
    } catch (e: DeviceDispatchDenied) {
        throw e
    } catch (e: Exception) {
        // The library can attach endpoint or pairing details to exceptions.
        Logger.w(TAG, "Local ADB $action failed (${e.javaClass.simpleName})")
        onFailure(e)
    } catch (e: LinkageError) {
        Logger.w(TAG, "Local ADB support is unavailable (${e.javaClass.simpleName})")
        onFailure(e)
    }

    /** 把 ADB 连接异常收敛成用户能行动的结果；不依赖库的异常类型，消息按关键词分类。 */
    internal fun classifyConnectionFailure(error: Throwable): SetupResult {
        val text = generateSequence(error) { it.cause }
            .mapNotNull { it.message }
            .joinToString(" ")
            .lowercase()
        return when {
            "decrypt" in text || "credential" in text || "not encrypted" in text ||
                "unexpected local debug" in text -> SetupResult.IDENTITY_ERROR
            "unauthor" in text || "not authorized" in text || "authentication" in text ||
                "permission denied" in text -> SetupResult.UNAUTHORIZED
            "pair" in text && ("expire" in text || "invalid" in text || "reject" in text) -> SetupResult.PAIRING_EXPIRED
            else -> SetupResult.CONNECT_FAILED
        }
    }

    private data class Observation(val id: String, val session: String, val createdAt: Long, val screen: LocalAdbScreen)

    companion object {
        val supported: Boolean get() = Build.VERSION.SDK_INT >= Build.VERSION_CODES.R
        internal fun shouldAbortReconnect(result: SetupResult): Boolean = when (result) {
            SetupResult.DEBUGGING_OFF,
            SetupResult.NO_IDENTITY,
            SetupResult.IDENTITY_ERROR,
            SetupResult.UNAUTHORIZED,
            SetupResult.PAIRING_EXPIRED,
            -> true
            else -> false
        }

        internal const val AUTO_RECONNECT_MAX_ATTEMPTS = 3
        internal val AUTO_RECONNECT_BACKOFF_MS: List<Long> = listOf(500L, 1_000L, 2_000L)
        internal fun classifyPairingFailure(error: Throwable): SetupResult {
            val causes = generateSequence(error) { it.cause }.toList()
            val pairingFailure = causes.filterIsInstance<BoundedAdbPairing.Failure>().firstOrNull()
            return when {
                causes.any { it is SocketTimeoutException } -> SetupResult.PAIR_TIMED_OUT
                pairingFailure != null -> when (pairingFailure.reason) {
                    BoundedAdbPairing.Reason.REJECTED -> SetupResult.PAIR_REJECTED
                    BoundedAdbPairing.Reason.INVALID_PROTOCOL -> SetupResult.PAIR_PROTOCOL_ERROR
                    BoundedAdbPairing.Reason.CRYPTO_UNAVAILABLE -> SetupResult.PAIR_TLS_ERROR
                }
                causes.any { it is ConnectException || it is EOFException } -> SetupResult.PAIRING_EXPIRED
                causes.any { it is SSLException } -> SetupResult.PAIR_TLS_ERROR
                else -> SetupResult.PAIR_FAILED
            }
        }

        internal fun validPort(port: Int?): Boolean = port != null && port in 1..65535 && port != 5555

        const val TAG = "LocalWirelessDebug"
        const val LOOPBACK = "127.0.0.1"
        const val ADB_WIFI_ENABLED = "adb_wifi_enabled"
        const val SHELL_UID = "2000"
        const val IO_TIMEOUT_MS = 8_000L
        const val OPERATION_TIMEOUT_MS = 25_000L
        const val OBSERVATION_TTL_MS = 120_000L
        const val MAX_REPLY_BYTES = 512 * 1024
        const val NOT_CONNECTED = "本机无线调试已断开。请在沐聆自动化设置重新连接。"
        private const val UNCONFIRMED_ACTION = "[结果未知] 设备未确认操作，请读屏确认当前状态。"
        const val WRONG_SCREEN = "当前无法确认沐聆是前台界面，请回到沐聆后重新读取。"
        const val STALE_SCREEN = "界面已变动或读屏结果已过期，请重新读取。"
        val pairingCode = Regex("[0-9]{6}")
    }
}

internal suspend fun <T> withPairingSocket(block: (Socket) -> T): T = suspendCancellableCoroutine { continuation ->
    val socket = Socket()
    continuation.invokeOnCancellation {
        runCatching { socket.close() }
            .onFailure { Logger.w(LocalWirelessDebugging.TAG, "Failed to close cancelled pairing socket") }
    }
    Dispatchers.IO.dispatch(
        continuation.context,
        Runnable {
            if (continuation.isActive) continuation.resumeWith(runCatching { socket.use(block) })
        },
    )
}

private class MuseAdbConnection(key: KeyPair) : AbsAdbConnectionManager() {
    private val identity = key.private
    private val cert = makeCertificate(key)

    init {
        setApi(Build.VERSION.SDK_INT)
        setTimeout(5, TimeUnit.SECONDS)
        setThrowOnUnauthorised(true)
    }

    public override fun getPrivateKey(): PrivateKey = identity
    public override fun getCertificate(): Certificate = cert
    public override fun getDeviceName(): String = "Mulin Local Debug"

    private fun makeCertificate(key: KeyPair): Certificate {
        val now = System.currentTimeMillis()
        val name = X500Name("CN=Muse Local Debug")
        val builder = JcaX509v3CertificateBuilder(
            name,
            BigInteger(128, SecureRandom()).setBit(127),
            Date(now - TimeUnit.DAYS.toMillis(1)),
            Date(now + TimeUnit.DAYS.toMillis(365)),
            name,
            key.public,
        )
        return JcaX509CertificateConverter().getCertificate(
            builder.build(JcaContentSignerBuilder("SHA256withRSA").build(key.private)),
        )
    }
}
