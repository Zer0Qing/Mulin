package io.zer0.muse.data.plugin

import io.zer0.common.Logger
import io.zer0.muse.util.GlobalCoroutineExceptionHandler
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import java.io.IOException
import java.util.UUID
import java.util.concurrent.locks.ReentrantLock
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.coroutineContext

internal enum class ToolPkgBluetoothProblem(val detail: String) {
    FOREGROUND_REQUIRED("Use a control on the open plugin page."),
    REVOKED("Bluetooth access for this plugin page ended."),
    NOT_SUPPORTED("Bluetooth is unavailable on this device."),
    PERMISSION_REQUIRED("Allow nearby device access in Android."),
    DISABLED("Turn on Bluetooth to continue."),
    UNSUPPORTED_OPERATION("This Bluetooth operation is unavailable."),
    INVALID_ARGUMENT("Invalid Bluetooth argument."),
    CHOICE_REQUIRED("Choose a paired device on the plugin page."),
    NOT_BONDED("This device is no longer paired."),
    BUSY("A Bluetooth request is already in progress."),
    CANCELLED("The Bluetooth request was cancelled."),
    TIMEOUT("The Bluetooth operation timed out."),
    INVALID_SESSION("Bluetooth session is unavailable on this plugin page."),
    DISCONNECTED("The Bluetooth connection ended."),
    TRANSPORT("The Bluetooth operation failed."),
}

internal class ToolPkgBluetoothException(val problem: ToolPkgBluetoothProblem) : IOException(problem.detail)

internal fun bluetoothRequire(value: Boolean, problem: ToolPkgBluetoothProblem) {
    if (!value) throw ToolPkgBluetoothException(problem)
}

internal enum class ToolPkgBluetoothState(val wire: String) {
    UNSUPPORTED("unsupported"),
    OFF("off"),
    TURNING_ON("turning_on"),
    ON("on"),
    TURNING_OFF("turning_off"),
    UNKNOWN("unknown"),
}

internal enum class ToolPkgBluetoothMode(val wire: String) { CLASSIC("classic"), BLE("ble") }
internal enum class ToolPkgBluetoothDeviceType(val wire: String) { CLASSIC("classic"), LE("le"), DUAL("dual"), UNKNOWN("unknown") }

internal data class ToolPkgBluetoothDevice(val key: String, val name: String?, val type: ToolPkgBluetoothDeviceType)
internal data class ToolPkgBluetoothCharacteristic(val service: UUID, val characteristic: UUID)
internal data class ToolPkgBluetoothService(val uuid: UUID, val characteristics: Map<UUID, List<String>>)
internal data class ToolPkgBluetoothNotice(val characteristic: UUID, val bytes: ByteArray, val timestamp: Long)

internal interface ToolPkgBluetoothAdapter {
    fun supported(): Boolean
    fun permitted(): Boolean
    fun state(): ToolPkgBluetoothState
    fun bonded(): List<ToolPkgBluetoothDevice>
    fun stillBonded(device: ToolPkgBluetoothDevice): Boolean
    fun link(device: ToolPkgBluetoothDevice, mode: ToolPkgBluetoothMode, uuid: UUID?): ToolPkgBluetoothLink
}

internal interface ToolPkgBluetoothLink : AutoCloseable {
    val disconnected: Deferred<Unit>
    suspend fun connect()
}

internal interface ToolPkgClassicLink : ToolPkgBluetoothLink {
    suspend fun send(bytes: ByteArray)
    suspend fun read(maxBytes: Int): ByteArray
}

internal interface ToolPkgBleLink : ToolPkgBluetoothLink {
    suspend fun services(): List<ToolPkgBluetoothService>
    suspend fun read(target: ToolPkgBluetoothCharacteristic): ByteArray
    suspend fun write(target: ToolPkgBluetoothCharacteristic, bytes: ByteArray)
    suspend fun subscribe(target: ToolPkgBluetoothCharacteristic, enable: Boolean)
    fun notifications(limit: Int): List<ToolPkgBluetoothNotice>
}

/** The source is attached by host UI and never serialized into a guest request. */
internal class ToolPkgBluetoothSource(
    val owner: ToolPkgIdentity,
    val label: String,
    private val adapter: ToolPkgBluetoothAdapter,
    private val authorized: suspend () -> Boolean,
) : AutoCloseable {
    class Action(val source: ToolPkgBluetoothSource) : AbstractCoroutineContextElement(Key) {
        companion object Key : CoroutineContext.Key<Action>
    }

    enum class PromptKind { PERMISSION, ENABLE, CHOOSE }

    class Prompt(val kind: PromptKind, val devices: List<ToolPkgBluetoothDevice>) {
        val response = CompletableDeferred<Choice>()
    }

    sealed interface Choice {
        data object Confirmed : Choice
        data object Dismissed : Choice
        data class Device(val index: Int) : Choice
        data object Unavailable : Choice
    }

    data class Selected(val token: String, val device: ToolPkgBluetoothDevice)

    class Session(val id: String, val mode: ToolPkgBluetoothMode, val selection: Selected, val transport: ToolPkgBluetoothLink) {
        val operations = Mutex()
    }

    private val lock = ReentrantLock()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO + GlobalCoroutineExceptionHandler)
    private val foreground = MutableStateFlow(false)
    private val pending = MutableStateFlow<Prompt?>(null)
    val prompts = pending.asStateFlow()
    private val sessions = mutableMapOf<String, Session>()
    private var selected: Selected? = null
    private var selectionWatch: Job? = null
    private var closed = false
    private var epoch = 0L

    fun setForeground(resumed: Boolean) {
        val disposed = synchronized(lock) {
            if (closed || foreground.value == resumed) return
            foreground.value = resumed
            if (resumed) return
            epoch++
            pending.value?.takeIf { it.kind == PromptKind.CHOOSE }?.response?.complete(Choice.Dismissed)
            clearSelectionLocked()
        }
        disposed.forEach { it.transport.close() }
    }

    suspend fun canConfirm(prompt: Prompt): Boolean =
        authorized() && pending.value === prompt && !prompt.response.isCompleted && foreground.value

    suspend fun allow() {
        coroutineContext.ensureActive()
        bluetoothRequire(foreground.value, ToolPkgBluetoothProblem.FOREGROUND_REQUIRED)
        bluetoothRequire(authorized(), ToolPkgBluetoothProblem.REVOKED)
        bluetoothRequire(foreground.value, ToolPkgBluetoothProblem.FOREGROUND_REQUIRED)
    }

    suspend fun state(): ToolPkgBluetoothState {
        allow()
        if (!adapter.supported()) return ToolPkgBluetoothState.UNSUPPORTED
        requirePermission()
        return adapter.state()
    }

    suspend fun requestPermission(): String {
        allow()
        bluetoothRequire(adapter.supported(), ToolPkgBluetoothProblem.NOT_SUPPORTED)
        if (!adapter.permitted()) {
            prompt(PromptKind.PERMISSION)
            requirePermission()
        }
        return "Bluetooth permission granted"
    }

    suspend fun requestEnable(): String {
        if (state() == ToolPkgBluetoothState.ON) return "Bluetooth is already enabled"
        bluetoothRequire(adapter.supported(), ToolPkgBluetoothProblem.NOT_SUPPORTED)
        prompt(PromptKind.ENABLE)
        return "Bluetooth enable request opened"
    }

    suspend fun choose(): Selected? {
        allow()
        requireReady()
        val generation = synchronized(lock) { epoch }
        val devices = adapter.bonded()
        val choice = prompt(PromptKind.CHOOSE, devices)
        if (devices.isEmpty()) return null
        val device = (choice as? Choice.Device)?.let { devices.getOrNull(it.index) }
            ?: throw ToolPkgBluetoothException(ToolPkgBluetoothProblem.CANCELLED)
        bluetoothRequire(adapter.stillBonded(device), ToolPkgBluetoothProblem.NOT_BONDED)
        val next = Selected(UUID.randomUUID().toString(), device)
        val disposed = synchronized(lock) {
            bluetoothRequire(foreground.value && epoch == generation, ToolPkgBluetoothProblem.REVOKED)
            clearSelectionLocked().also {
                selected = next
                selectionWatch = scope.launch { watchSelection(next) }
            }
        }
        disposed.forEach { it.transport.close() }
        return next
    }

    private suspend fun prompt(kind: PromptKind, devices: List<ToolPkgBluetoothDevice> = emptyList()): Choice {
        allow()
        val task = Prompt(kind, devices)
        bluetoothRequire(pending.compareAndSet(null, task), ToolPkgBluetoothProblem.BUSY)
        return try {
            val choice = coroutineScope {
                val watch = launch {
                    while (!task.response.isCompleted) {
                        if (!authorized()) task.response.completeExceptionally(ToolPkgBluetoothException(ToolPkgBluetoothProblem.REVOKED))
                        delay(LEASE_CHECK_MS)
                    }
                }
                try {
                    withTimeoutOrNull(PROMPT_TIMEOUT_MS) {
                        task.response.await().also {
                            if (it == Choice.Confirmed && kind != PromptKind.CHOOSE) foreground.first { resumed -> resumed }
                        }
                    } ?: throw ToolPkgBluetoothException(ToolPkgBluetoothProblem.TIMEOUT)
                } finally {
                    watch.cancel()
                }
            }
            when (choice) {
                Choice.Unavailable -> throw ToolPkgBluetoothException(ToolPkgBluetoothProblem.NOT_SUPPORTED)
                Choice.Dismissed -> {
                    if (kind != PromptKind.CHOOSE || devices.isNotEmpty()) {
                        throw ToolPkgBluetoothException(ToolPkgBluetoothProblem.CANCELLED)
                    }
                    allow()
                }
                Choice.Confirmed, is Choice.Device -> allow()
            }
            choice
        } finally {
            pending.compareAndSet(task, null)
            task.response.cancel()
        }
    }

    suspend fun connect(address: String, mode: ToolPkgBluetoothMode, uuid: UUID?): Session {
        allow()
        requireReady()
        val selection = synchronized(lock) {
            selected?.takeIf { it.token == address } ?: throw ToolPkgBluetoothException(ToolPkgBluetoothProblem.CHOICE_REQUIRED)
        }
        bluetoothRequire(adapter.stillBonded(selection.device), ToolPkgBluetoothProblem.NOT_BONDED)
        val transport = adapter.link(selection.device, mode, uuid)
        val session = Session(UUID.randomUUID().toString(), mode, selection, transport)
        var admitted = false
        var retained = false
        try {
            synchronized(lock) {
                bluetoothRequire(foreground.value && selected === selection, ToolPkgBluetoothProblem.REVOKED)
                bluetoothRequire(sessions.size < 2 && sessions.values.none { it.mode == mode }, ToolPkgBluetoothProblem.BUSY)
                sessions[session.id] = session
                admitted = true
            }
            scope.launch {
                transport.disconnected.await()
                dispose(session)
            }
            checkSession(session)
            runTimed(CONNECT_TIMEOUT_MS) { transport.connect() }
            checkSession(session)
            retained = true
            return session
        } finally {
            if (!retained) {
                if (admitted) dispose(session) else transport.close()
            }
        }
    }

    suspend fun closeSession(id: String) {
        allow()
        dispose(find(id))
    }

    suspend fun <T> use(id: String, operation: suspend (ToolPkgBluetoothLink) -> T): T {
        val session = find(id)
        return session.operations.withLock {
            try {
                checkSession(session)
                operation(session.transport).also { checkSession(session) }
            } catch (cancelled: CancellationException) {
                dispose(session)
                throw cancelled
            } catch (failure: ToolPkgBluetoothException) {
                if (failure.problem in closingProblems) dispose(session)
                throw failure
            } catch (failure: IOException) {
                dispose(session)
                throw ToolPkgBluetoothException(ToolPkgBluetoothProblem.TRANSPORT)
            } catch (failure: SecurityException) {
                dispose(session)
                throw ToolPkgBluetoothException(ToolPkgBluetoothProblem.PERMISSION_REQUIRED)
            }
        }
    }

    private fun find(id: String): Session = synchronized(lock) {
        sessions[id] ?: throw ToolPkgBluetoothException(ToolPkgBluetoothProblem.INVALID_SESSION)
    }

    private suspend fun checkSession(session: Session) {
        allow()
        requireReady()
        bluetoothRequire(adapter.stillBonded(session.selection.device), ToolPkgBluetoothProblem.NOT_BONDED)
        bluetoothRequire(!session.transport.disconnected.isCompleted, ToolPkgBluetoothProblem.DISCONNECTED)
        bluetoothRequire(synchronized(lock) { sessions[session.id] === session }, ToolPkgBluetoothProblem.INVALID_SESSION)
    }

    private suspend fun watchSelection(selection: Selected) {
        try {
            while (authorized() && adapter.permitted() && adapter.state() == ToolPkgBluetoothState.ON &&
                adapter.stillBonded(selection.device)
            ) {
                delay(LEASE_CHECK_MS)
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            Logger.w("ToolPkgBluetooth", "Could not renew the Bluetooth lease. The device and its links will be released")
        } finally {
            val disposed = synchronized(lock) {
                if (selected === selection) clearSelectionLocked() else emptyList()
            }
            disposed.forEach { it.transport.close() }
        }
    }

    private fun clearSelectionLocked(): List<Session> {
        selectionWatch?.cancel()
        selectionWatch = null
        selected = null
        return sessions.values.toList().also { sessions.clear() }
    }

    fun cancelAction() {
        val disposed = synchronized(lock) {
            epoch++
            pending.value?.response?.complete(Choice.Dismissed)
            clearSelectionLocked()
        }
        disposed.forEach { it.transport.close() }
    }

    override fun close() {
        synchronized(lock) {
            closed = true
            foreground.value = false
        }
        cancelAction()
        scope.cancel()
    }

    private fun dispose(session: Session) {
        if (synchronized(lock) { sessions.remove(session.id, session) }) session.transport.close()
    }

    private fun requirePermission() = bluetoothRequire(adapter.permitted(), ToolPkgBluetoothProblem.PERMISSION_REQUIRED)

    private fun requireReady() {
        bluetoothRequire(adapter.supported(), ToolPkgBluetoothProblem.NOT_SUPPORTED)
        requirePermission()
        bluetoothRequire(adapter.state() == ToolPkgBluetoothState.ON, ToolPkgBluetoothProblem.DISABLED)
    }

    companion object {
        private const val LEASE_CHECK_MS = 200L
        private const val CONNECT_TIMEOUT_MS = 10_000L
        private const val PROMPT_TIMEOUT_MS = 60_000L
        private val closingProblems = setOf(
            // A GATT callback may still arrive after a timeout. The closed link cannot satisfy a subsequent operation.
            ToolPkgBluetoothProblem.REVOKED,
            ToolPkgBluetoothProblem.DISCONNECTED,
            ToolPkgBluetoothProblem.TIMEOUT,
            ToolPkgBluetoothProblem.TRANSPORT,
            ToolPkgBluetoothProblem.PERMISSION_REQUIRED,
            ToolPkgBluetoothProblem.NOT_BONDED,
            ToolPkgBluetoothProblem.FOREGROUND_REQUIRED,
            ToolPkgBluetoothProblem.DISABLED,
        )

        suspend fun <T : kotlin.Any> runTimed(timeoutMs: Long, block: suspend () -> T): T =
            withTimeoutOrNull(timeoutMs) { block() } ?: throw ToolPkgBluetoothException(ToolPkgBluetoothProblem.TIMEOUT)
    }
}
