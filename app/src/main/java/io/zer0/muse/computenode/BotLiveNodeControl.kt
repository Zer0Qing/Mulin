package io.zer0.muse.computenode

import android.content.Context
import android.util.AtomicFile
import io.zer0.common.AppJson
import io.zer0.common.Logger
import io.zer0.common.ProcessWriteGate
import io.zer0.muse.data.agentbot.BotLiveBinding
import io.zer0.muse.data.agentbot.BotLiveEnvironment
import io.zer0.muse.data.agentbot.BotLiveFeatures
import io.zer0.muse.data.agentbot.BotLiveLedger
import io.zer0.muse.data.agentbot.BotLivePermit
import io.zer0.muse.data.agentbot.BotLivePhase
import io.zer0.muse.data.agentbot.BotLiveState
import io.zer0.muse.data.computenode.RemoteComputeNodeDao
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import java.util.UUID

internal data class BotLiveNodeChoice(val id: String, val name: String)

internal data class BotLiveNodeView(
    val nodeId: String,
    val origin: String,
    val phase: BotLiveNodePhase?,
    val checkedAt: Long,
    val expiresAt: Long,
    val pageStatus: Int,
    val needsReconciliation: Boolean,
)

internal enum class BotLiveNodeResult { ACKNOWLEDGED, STALE, UNSUPPORTED, UNCERTAIN }

internal object BotLiveNodeControl {
    private const val TAG = "BotLiveNode"
    private val process = UUID.randomUUID().toString()
    private val locks = Array(32) { Mutex() }
    private object JournalLock {}
    private val changes = MutableStateFlow(0L)

    @Volatile private var storage: Dependencies? = null

    fun initialize(context: Context, dao: RemoteComputeNodeDao, client: MuseNodeClient) {
        storage = Dependencies(File(context.noBackupFilesDir, "bot-live-node"), dao, client)
    }

    fun observeNodes(): Flow<List<BotLiveNodeChoice>> =
        storage?.dao?.observeAll()?.map { rows ->
            rows.filter { it.encryptedNodeToken.isNotBlank() }.map { BotLiveNodeChoice(it.nodeId, it.name) }
        } ?: flowOf(emptyList())

    fun observe(binding: BotLiveBinding): Flow<BotLiveNodeView?> =
        changes.map {
            try {
                storage?.read(binding.taskId)?.lease?.takeIf { it.grant.binding.owns(binding) }?.toView(binding)
            } catch (e: IOException) {
                Logger.w(TAG, "Task browser receipt could not be read")
                null
            }
        }.distinctUntilChanged()

    fun observePhone(taskId: String): Flow<Boolean> = changes.map {
        try {
            storage?.read(taskId)?.phone == true
        } catch (e: IOException) {
            Logger.w(TAG, "Task browser routing could not be read")
            true
        }
    }.distinctUntilChanged()

    suspend fun fingerprint(): String = withContext(Dispatchers.IO) { BotLiveNodeIdentity.fingerprint() }

    suspend fun reservesBrowser(taskId: String): Boolean {
        val deps = storage ?: return true
        return try {
            deps.read(taskId)?.lease != null
        } catch (e: IOException) {
            Logger.w(TAG, "Task browser routing could not be read; both execution paths are fenced")
            true
        }
    }

    suspend fun approve(expected: BotLiveState, nodeId: String, site: String): BotLiveNodeResult = attempt {
        val deps = storage ?: return@attempt BotLiveNodeResult.UNSUPPORTED
        val binding = expected.binding
        val origin = botLiveNodeOrigin(site) ?: return@attempt BotLiveNodeResult.STALE
        mutex(binding.taskId).withLock {
            val previous = deps.read(binding.taskId)
            val old = previous?.lease
            if (previous?.phone == true || (old != null && (
                    !old.grant.binding.owns(binding) || old.grant.nodeId != nodeId || old.pending != null ||
                        old.receipt?.phase?.closed != true
                    ))) return@withLock BotLiveNodeResult.STALE
            if (!current(expected, allowNewAction = true)) return@withLock BotLiveNodeResult.STALE
            val node = deps.dao.getById(nodeId) ?: return@withLock BotLiveNodeResult.UNSUPPORTED
            val epoch = deps.client.botLiveEpoch(node) ?: return@withLock BotLiveNodeResult.UNSUPPORTED
            if (!current(expected, allowNewAction = true)) return@withLock BotLiveNodeResult.STALE
            val lease = Lease(
                grant = BotLiveNodeGrant(
                    newId(), newId(), nodeId, origin, System.currentTimeMillis() + BOT_LIVE_NODE_LEASE_MS,
                    expected.stateVersion, expected.controlSequence, BotLiveNodeBinding(binding),
                ),
                epoch = epoch,
                ownerProcess = process,
            )
            val probe = lease.request(BotLiveNodeCommand.PREPARE)
            val eligibility = try {
                exchange(deps, probe) { current(expected, allowNewAction = true) }
            } catch (e: MuseNodeException) {
                if (e.serverCode !in admissionErrors) throw e
                return@withLock BotLiveNodeResult.UNSUPPORTED
            }
            if (!eligibility.acknowledges(probe)) return@withLock BotLiveNodeResult.UNSUPPORTED
            send(deps, lease, BotLiveNodeCommand.OPEN) { current(expected, allowNewAction = true) }
                ?: return@withLock BotLiveNodeResult.UNCERTAIN
            BotLiveNodeResult.ACKNOWLEDGED
        }
    }

    suspend fun control(
        expected: BotLiveState,
        command: BotLiveNodeCommand,
    ): BotLiveNodeResult = attempt {
        val deps = storage ?: return@attempt BotLiveNodeResult.UNSUPPORTED
        if (command !in uiCommands) return@attempt BotLiveNodeResult.STALE
        val binding = expected.binding
        mutex(binding.taskId).withLock {
            var lease = deps.read(binding.taskId)?.lease?.takeIf { it.grant.binding.owns(binding) }
                ?: return@withLock BotLiveNodeResult.STALE
            if (!current(expected, allowNewAction = false)) return@withLock BotLiveNodeResult.STALE
            if (command == BotLiveNodeCommand.STATUS) {
                return@withLock if (reconcile(deps, lease) != null) BotLiveNodeResult.ACKNOWLEDGED
                else BotLiveNodeResult.UNCERTAIN
            }

            val startsHumanOrAgent = command == BotLiveNodeCommand.TAKEOVER || command == BotLiveNodeCommand.RETURN
            if (startsHumanOrAgent && (!lease.validFor(expected) || !current(expected, allowNewAction = true))) {
                return@withLock BotLiveNodeResult.STALE
            }
            if (!startsHumanOrAgent && lease.pending != null) {
                lease = reconcile(deps, lease) ?: return@withLock BotLiveNodeResult.UNCERTAIN
            }
            val result = send(deps, lease, command) { current(expected, allowNewAction = startsHumanOrAgent) }
            if (result?.receipt?.phase == command.expectedPhase()) BotLiveNodeResult.ACKNOWLEDGED
            else BotLiveNodeResult.UNCERTAIN
        }
    }

    suspend fun keepDesktop(binding: BotLiveBinding): Boolean = attempt {
        val deps = storage ?: return@attempt BotLiveNodeResult.UNCERTAIN
        mutex(binding.taskId).withLock {
            val lease = deps.read(binding.taskId)?.lease ?: return@withLock BotLiveNodeResult.STALE
            val state = BotLiveEnvironment.repository.liveLedger?.get(binding.taskId)
                ?: return@withLock BotLiveNodeResult.STALE
            if (state.binding != binding || !lease.validFor(state) || lease.receipt?.phase != BotLiveNodePhase.HUMAN ||
                !current(state, allowNewAction = true)) return@withLock BotLiveNodeResult.STALE
            val request = lease.request(BotLiveNodeCommand.ALIVE)
            val receipt = exchange(deps, request) { current(state, allowNewAction = true) }
            if (receipt.phase != BotLiveNodePhase.HUMAN || receipt.sequence != request.sequence) {
                deps.write(binding.taskId, Route(lease = lease.copy(receipt = receipt, frozen = true)))
                return@withLock BotLiveNodeResult.STALE
            }
            BotLiveNodeResult.ACKNOWLEDGED
        }
    } == BotLiveNodeResult.ACKNOWLEDGED

    suspend fun pause(taskId: String, cancel: Boolean): Boolean {
        val deps = storage ?: return false
        return attempt {
            mutex(taskId).withLock {
                var lease = deps.read(taskId)?.lease ?: return@withLock BotLiveNodeResult.ACKNOWLEDGED
                if (lease.pending != null) {
                    lease = reconcile(deps, lease) ?: return@withLock BotLiveNodeResult.UNCERTAIN
                }
                val phase = lease.receipt?.phase
                if (phase == BotLiveNodePhase.CANCELLED || (!cancel && phase in stoppedPhases)) {
                    return@withLock BotLiveNodeResult.ACKNOWLEDGED
                }
                val command = if (cancel) BotLiveNodeCommand.CANCEL else BotLiveNodeCommand.PAUSE
                val result = send(deps, lease, command) { true }
                if (result?.receipt?.phase == command.expectedPhase()) BotLiveNodeResult.ACKNOWLEDGED
                else BotLiveNodeResult.UNCERTAIN
            }
        } == BotLiveNodeResult.ACKNOWLEDGED
    }

    suspend fun routeBrowser(
        ledger: BotLiveLedger,
        permit: BotLivePermit,
        name: String,
        callId: String,
        arguments: String,
        local: suspend () -> String,
    ): String {
        val deps = storage ?: return blockedResult()
        val taskId = permit.binding.taskId
        // Claim the phone path before its first browser call so selection cannot race local browser startup.
        val phone = try {
            mutex(taskId).withLock {
                if (!ledger.canExecute(permit)) return blockedResult()
                val route = deps.read(taskId)
                if (route?.lease != null) return@withLock false
                if (route?.phone != true) deps.write(taskId, Route(phone = true))
                true
            }
        } catch (e: IOException) {
            Logger.w(TAG, "Task browser routing could not be recorded; execution stopped")
            return blockedResult()
        }
        if (phone) return local()

        var result = blockedResult()
        attempt {
            mutex(taskId).withLock {
                val lease = deps.read(taskId)?.lease ?: return@withLock BotLiveNodeResult.STALE
                val state = ledger.get(taskId) ?: return@withLock BotLiveNodeResult.STALE
                val existing = lease.receipt ?: return@withLock BotLiveNodeResult.STALE
                if (state.binding != permit.binding || !lease.validFor(state) ||
                    existing.phase != BotLiveNodePhase.AGENT || !current(state, allowNewAction = true) ||
                    !ledger.canExecute(permit) || !allowedRead(name, arguments, lease.grant.origin, callId)) {
                    return@withLock BotLiveNodeResult.STALE
                }
                val updated = if (name == "browser_navigate" && existing.pageStatus == 0) {
                    send(deps, lease, BotLiveNodeCommand.READ) {
                        current(state, allowNewAction = true) && ledger.canExecute(permit)
                    }
                } else lease
                val receipt = updated?.receipt ?: return@withLock BotLiveNodeResult.UNCERTAIN
                if (receipt.phase != BotLiveNodePhase.AGENT || !ledger.canExecute(permit) ||
                    !current(state, allowNewAction = true)) {
                    return@withLock BotLiveNodeResult.STALE
                }
                result = buildJsonObject {
                    put("origin", lease.grant.origin)
                    put("status", receipt.pageStatus)
                    put("pageChecked", receipt.pageStatus != 0)
                    put("contentAvailable", false)
                }.toString()
                BotLiveNodeResult.ACKNOWLEDGED
            }
        }
        return result
    }

    private suspend fun current(expected: BotLiveState, allowNewAction: Boolean): Boolean {
        val binding = expected.binding
        if (ProcessWriteGate.restoring || ProcessWriteGate.generation != binding.generation ||
            !BotLiveEnvironment.isCurrent(binding)) return false
        val state = BotLiveEnvironment.repository.liveLedger?.get(binding.taskId) ?: return false
        if (expected.binding != state.binding || expected.stateVersion != state.stateVersion ||
            expected.controlSequence != state.controlSequence) return false
        return !allowNewAction || (binding.runId.isNotBlank() && state.phase == BotLivePhase.RUNNING &&
            !state.revoked && !state.hasPendingControl && state.unresolvedActions == 0 &&
            BotLiveFeatures.enabled(binding.botId) && BotLiveFeatures.web(binding.botId))
    }

    private suspend fun send(
        deps: Dependencies,
        lease: Lease,
        command: BotLiveNodeCommand,
        allowed: suspend () -> Boolean,
    ): Lease? {
        if (!allowed() || lease.pending != null) return null
        val taskId = lease.grant.binding.taskId
        val request = lease.request(command)
        deps.write(taskId, Route(lease = lease.copy(pending = request)))
        val receipt = exchange(deps, request, allowed)
        if (!receipt.acknowledges(request)) return null
        return lease.copy(receipt = receipt).also { deps.write(taskId, Route(lease = it)) }
    }

    private suspend fun reconcile(deps: Dependencies, lease: Lease): Lease? {
        val request = lease.request(BotLiveNodeCommand.STATUS)
        val receipt = exchange(deps, request) { true }
        val pending = lease.pending
        val accepted = pending == null || receipt.acknowledges(pending) ||
            receipt.phase in stoppedPhases
        if (!accepted) return null
        val updated = lease.copy(receipt = receipt, pending = null, frozen = lease.frozen || pending != null)
        deps.write(lease.grant.binding.taskId, Route(lease = updated))
        return updated
    }

    private suspend fun exchange(
        deps: Dependencies,
        request: BotLiveNodeRequest,
        allowed: suspend () -> Boolean,
    ): BotLiveNodeReceipt {
        val node = deps.dao.getById(request.grant.nodeId) ?: throw IOException("Task node was removed")
        val envelope = withContext(Dispatchers.IO) { BotLiveNodeIdentity.sign(request) }
        if (!allowed()) throw IOException("Task browser command is no longer current")
        return deps.client.botLiveCommand(node, request, envelope, allowed)
    }

    private fun Lease.validFor(state: BotLiveState): Boolean =
        !frozen && pending == null && ownerProcess == process && grant.expiresAt > System.currentTimeMillis() &&
            grant.binding == BotLiveNodeBinding(state.binding) && grant.planVersion == state.stateVersion &&
            grant.planControlSequence == state.controlSequence

    private fun Lease.toView(binding: BotLiveBinding): BotLiveNodeView = BotLiveNodeView(
        nodeId = grant.nodeId,
        origin = grant.origin,
        phase = receipt?.phase,
        checkedAt = receipt?.checkedAt ?: 0,
        expiresAt = grant.expiresAt,
        pageStatus = receipt?.pageStatus ?: 0,
        needsReconciliation = pending != null || frozen || ownerProcess != process ||
            grant.binding != BotLiveNodeBinding(binding) || receipt?.phase in uncertainPhases,
    )

    private fun BotLiveNodeCommand.expectedPhase(): BotLiveNodePhase? = when (this) {
        BotLiveNodeCommand.PREPARE, BotLiveNodeCommand.OPEN, BotLiveNodeCommand.READ,
        BotLiveNodeCommand.RETURN -> BotLiveNodePhase.AGENT
        BotLiveNodeCommand.TAKEOVER, BotLiveNodeCommand.ALIVE -> BotLiveNodePhase.HUMAN
        BotLiveNodeCommand.PAUSE -> BotLiveNodePhase.PAUSED
        BotLiveNodeCommand.CANCEL -> BotLiveNodePhase.CANCELLED
        BotLiveNodeCommand.STATUS -> null
    }

    private fun mutex(taskId: String): Mutex = locks[Math.floorMod(taskId.hashCode(), locks.size)]
    private fun newId(): String = UUID.randomUUID().toString()

    private suspend fun attempt(action: suspend () -> BotLiveNodeResult): BotLiveNodeResult = try {
        action()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Logger.w(TAG, "Task browser needs reconciliation: " + e.javaClass.simpleName)
        BotLiveNodeResult.UNCERTAIN
    }

    private fun blockedResult(): String = """{"error":"Task browser cannot proceed. Check the paired computer in task details."}"""

    private val uiCommands = setOf(
        BotLiveNodeCommand.STATUS, BotLiveNodeCommand.PAUSE, BotLiveNodeCommand.TAKEOVER,
        BotLiveNodeCommand.RETURN, BotLiveNodeCommand.CANCEL,
    )
    private val stoppedPhases = setOf(BotLiveNodePhase.PAUSED, BotLiveNodePhase.EXPIRED, BotLiveNodePhase.CANCELLED)
    private val uncertainPhases = setOf(BotLiveNodePhase.UNKNOWN, BotLiveNodePhase.STOPPING)
    private val admissionErrors = setOf("TASK_BROWSER_IDENTITY", "TASK_BROWSER_UNAVAILABLE", "TASK_BROWSER_DENIED")

    @Serializable
    private data class Lease(
        val grant: BotLiveNodeGrant,
        val epoch: String,
        val ownerProcess: String,
        val receipt: BotLiveNodeReceipt? = null,
        val pending: BotLiveNodeRequest? = null,
        val frozen: Boolean = false,
    ) {
        fun request(command: BotLiveNodeCommand) = BotLiveNodeRequest(
            BOT_LIVE_NODE_PROTOCOL, epoch, newId(), command, grant, receipt?.sequence ?: 0, System.currentTimeMillis(),
        )
    }

    @Serializable
    private data class Route(val phone: Boolean = false, val lease: Lease? = null)

    private class Dependencies(val dir: File, val dao: RemoteComputeNodeDao, val client: MuseNodeClient) {
        suspend fun read(taskId: String): Route? = withContext(Dispatchers.IO) {
            synchronized(JournalLock) {
                val file = file(taskId)
                try {
                    AppJson.decodeFromString(Route.serializer(), file.openRead().bufferedReader().use { it.readText() })
                } catch (e: FileNotFoundException) {
                    if (file.baseFile.exists()) throw e
                    null
                } catch (e: IllegalArgumentException) {
                    throw IOException("Task browser journal could not be decoded", e)
                }
            }
        }

        suspend fun write(taskId: String, route: Route) = withContext(Dispatchers.IO) {
            synchronized(JournalLock) {
                val file = file(taskId)
                val encoded = AppJson.encodeToString(Route.serializer(), route)
                val output = file.startWrite()
                try {
                    output.write(encoded.toByteArray(Charsets.UTF_8))
                    file.finishWrite(output)
                } catch (e: Exception) {
                    file.failWrite(output)
                    throw e
                }
                if (file.openRead().bufferedReader().use { it.readText() } != encoded) {
                    throw IOException("Task browser journal was not committed")
                }
                changes.value++
            }
        }

        private fun file(taskId: String): AtomicFile {
            val fileName = UUID.nameUUIDFromBytes(taskId.toByteArray(Charsets.UTF_8)).toString()
            return AtomicFile(File(dir, "$fileName.json"))
        }
    }
}

internal fun allowedRead(name: String, arguments: String, origin: String, callId: String): Boolean {
    if (callId.isBlank() || arguments.length > 1024) return false
    val fields = try {
        AppJson.parseToJsonElement(arguments) as? JsonObject ?: return false
    } catch (e: IllegalArgumentException) {
        Logger.w("BotLiveNode", "Malformed task browser arguments were rejected")
        return false
    }
    return when (name) {
        "browser_navigate" -> fields.keys == setOf("url") &&
            (fields["url"] as? JsonPrimitive)?.takeIf { it.isString }?.content?.let(::botLiveNodeOrigin) == origin
        "browser_snapshot" -> fields.isEmpty()
        else -> false
    }
}
