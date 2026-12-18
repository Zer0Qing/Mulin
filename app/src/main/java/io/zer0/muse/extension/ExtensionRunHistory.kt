package io.zer0.muse.extension

import android.content.Context
import android.util.AtomicFile
import io.zer0.common.Logger
import io.zer0.muse.data.AtomicFileStore
import io.zer0.muse.tools.ToolExecutionContext
import io.zer0.muse.util.GlobalCoroutineExceptionHandler
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import java.nio.ByteBuffer
import java.security.MessageDigest
import java.util.UUID
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

@Serializable
internal enum class ExtensionOperation { CONNECTION, TOOLS, RESOURCE_LIST, RESOURCE_READ, PROMPT_LIST, PROMPT_READ, MCP_CALL, PLUGIN_CALL, SKILL_CALL }

@Serializable
internal enum class ExtensionStage { CONFIGURATION, CONNECTION, DISCOVERY, ACCESS, DISPATCH, RESPONSE }

@Serializable
internal enum class ExtensionFailure {
    CONFIGURATION, ADDRESS_BLOCKED, DNS, RUNTIME, HANDSHAKE, PROTOCOL, AUTHORIZATION, TIMEOUT, DISCOVERY,
    DISCONNECTED, UNSUPPORTED, DENIED, COOLDOWN, NOT_CLAIMED, REMOTE_ERROR, EXECUTION, CANCELLED,
}

@Serializable
internal data class ExtensionRun(
    val id: String,
    val owner: String,
    val version: String,
    val operation: ExtensionOperation,
    val startedAt: Long,
    val finishedAt: Long,
    val steps: List<ExtensionStage>,
    val failure: ExtensionFailure?,
    val scope: String,
    val target: String,
)

internal class ExtensionRunHistory(file: File) {
    private val storage = AtomicFile(file.absoluteFile)
    private val legacyBackup = File("${storage.baseFile.path}.bak")
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO + GlobalCoroutineExceptionHandler)
    private val pending = Channel<Change>(Channel.UNLIMITED)
    private val generationLock = Any()
    private val generations = mutableMapOf<String, String>()
    private val _state = MutableStateFlow(Snapshot(loading = true))
    val state = _state.asStateFlow()

    data class Snapshot(
        val runs: List<ExtensionRun> = emptyList(),
        val loading: Boolean = false,
        val unavailable: Boolean = false,
    ) {
        fun forOwner(owner: String, version: String = "", target: String? = null): List<ExtensionRun> =
            runs.filter { it.owner == owner && it.version == version && (target == null || it.target == target) }

        fun forScope(owner: String, version: String, scope: String): List<ExtensionRun> =
            forOwner(owner, version).filter { it.scope == scope }

        fun recentMcpIssue(owner: String): ExtensionFailure? {
            val cleared = mutableSetOf<Pair<ExtensionOperation, String>>()
            for (run in forOwner(owner)) {
                if (run.failure == null && run.operation == ExtensionOperation.CONNECTION) break
                val target = run.operation to run.target
                if (run.failure == null) cleared += target
                else if (target !in cleared && run.failure != ExtensionFailure.CANCELLED &&
                    run.failure != ExtensionFailure.DENIED && run.failure != ExtensionFailure.AUTHORIZATION
                ) return run.failure
            }
            return null
        }
    }

    internal enum class Domain { MCP, PLUGIN, SKILL }

    private sealed interface Change {
        data class Record(val run: ExtensionRun) : Change
        data class Forget(val owner: String) : Change
    }

    init {
        scope.launch {
            var runs = read()
            for (change in pending) {
                runs = when (change) {
                    is Change.Record -> (listOf(change.run) + runs)
                        .groupBy(ExtensionRun::owner).values.flatMap { it.take(MAX_PER_EXTENSION) }
                        .sortedByDescending(ExtensionRun::finishedAt).take(MAX_ENTRIES)
                    is Change.Forget -> runs.filterNot { it.owner == change.owner }
                }
                val saved = write(runs)
                _state.value = Snapshot(runs, unavailable = !saved)
            }
        }
    }

    fun start(
        owner: String,
        operation: ExtensionOperation,
        version: String = "",
        execution: ToolExecutionContext? = null,
        sessionId: String? = execution?.sessionId,
        target: String = "",
    ): Recording = synchronized(generationLock) {
        Recording(
            owner, version, operation, scopeKey(execution, sessionId), target,
            generations.getOrPut(owner) { UUID.randomUUID().toString() },
        )
    }

    fun forget(owner: String) = synchronized(generationLock) {
        generations.remove(owner)
        pending.trySend(Change.Forget(owner)).getOrThrow()
    }

    inner class Recording internal constructor(
        private val owner: String,
        private val version: String,
        private val operation: ExtensionOperation,
        private val scope: String,
        private val target: String,
        private val generation: String,
    ) {
        private val startedAt = System.currentTimeMillis()
        private val id = UUID.randomUUID().toString()
        private val steps = mutableListOf<ExtensionStage>()
        private var finished = false

        fun step(stage: ExtensionStage) {
            steps += stage
        }

        fun finish(failure: ExtensionFailure? = null) = synchronized(generationLock) {
            if (finished || generations[owner] != generation) return@synchronized
            finished = true
            pending.trySend(
                Change.Record(ExtensionRun(id, owner, version, operation, startedAt, System.currentTimeMillis(),
                    steps.toList(), failure, scope, target)),
            ).getOrThrow()
        }

        suspend fun <T> track(block: suspend Recording.() -> T): T {
            try {
                return block()
            } catch (cancelled: CancellationException) {
                finish(ExtensionFailure.CANCELLED)
                throw cancelled
            } catch (error: Exception) {
                finish(ExtensionFailure.EXECUTION)
                throw error
            }
        }
    }

    private fun read(): List<ExtensionRun> {
        return try {
            val restored = try {
                restoreLegacyBackup()
                true
            } catch (error: IOException) {
                Logger.w(TAG, "Extension run history backup could not be put back in place")
                false
            }
            val text = if (restored) storage.readFully().decodeToString() else legacyBackup.readText()
            val runs = Json.decodeFromString<List<ExtensionRun>>(text)
            _state.value = Snapshot(runs, unavailable = !restored)
            runs
        } catch (_: FileNotFoundException) {
            _state.value = Snapshot()
            emptyList()
        } catch (error: IOException) {
            failedRead()
        } catch (error: SerializationException) {
            failedRead()
        }
    }

    private fun failedRead(): List<ExtensionRun> {
        Logger.w(TAG, "Extension run history could not be read")
        _state.value = Snapshot(unavailable = true)
        return emptyList()
    }

    private fun restoreLegacyBackup() {
        if (legacyBackup.exists()) {
            AtomicFileStore.moveIntoPlace(legacyBackup, storage.baseFile)
        }
    }

    private fun write(runs: List<ExtensionRun>): Boolean = try {
        // Settle the old backup first so a later read cannot recover over a newer update.
        restoreLegacyBackup()
        AtomicFileStore.writeText(storage.baseFile, Json.encodeToString(runs))
        true
    } catch (error: IOException) {
        Logger.w(TAG, "Extension run history could not be saved")
        false
    } catch (error: IllegalStateException) {
        Logger.w(TAG, "Extension run history directory could not be prepared")
        false
    }

    companion object {
        private const val TAG = "ExtensionRunHistory"
        private const val MAX_PER_EXTENSION = 24
        private const val MAX_ENTRIES = 384
        private val instances = mutableMapOf<String, ExtensionRunHistory>()

        fun get(context: Context, domain: Domain): ExtensionRunHistory {
            val file = File(context.applicationContext.noBackupFilesDir, "extension-runs-${domain.name}.json")
            return synchronized(instances) { instances.getOrPut(file.absolutePath) { ExtensionRunHistory(file) } }
        }

        fun key(vararg parts: String): String {
            val digest = MessageDigest.getInstance("SHA-256")
            parts.forEach { part ->
                val bytes = part.encodeToByteArray()
                digest.update(ByteBuffer.allocate(Int.SIZE_BYTES).putInt(bytes.size).array())
                digest.update(bytes)
            }
            return digest.digest().joinToString("") { "%02x".format(it) }
        }

        fun scopeKey(execution: ToolExecutionContext?, sessionId: String? = execution?.sessionId): String =
            if (execution == null && (sessionId == null || sessionId == "default")) "" else
                key(execution?.scope.orEmpty(), execution?.assistantId.orEmpty(), execution?.spaceId.orEmpty(),
                    sessionId.orEmpty(), execution?.requestUserMessageId.orEmpty())
    }
}
