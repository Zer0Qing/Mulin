package io.zer0.muse.workspace

import android.content.Context
import io.zer0.common.Logger
import io.zer0.common.Result
import io.zer0.common.resultOf
import io.zer0.muse.data.AtomicFileStore
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.io.File
import java.util.UUID

/**
 * 会话与挂载的绑定关系。
 *
 * 未登记的会话沿用全工作区。已登记但目录被撤销的会话保留空范围，直到用户明确调整。
 *
 * @param context 应用 Context，用于定位 filesDir
 */
class WorkspaceSessionBindingStore internal constructor(private val storeFile: File) {
    constructor(context: Context) : this(File(context.filesDir, "workspace_session_mounts.json"))

    private val json: Json = Json {
        prettyPrint = true
        encodeDefaults = true
    }

    private val serializer = MapSerializer(String.serializer(), ListSerializer(String.serializer()))

    internal suspend fun assistantDirectory(assistantId: String, createdAt: Long): WorkspaceDefaultDirectory? =
        withContext(Dispatchers.IO) {
            mutex.withLock {
                read().assistantDirectories[assistantId]?.takeIf { it.assistantCreatedAt == createdAt }
            }
        }

    internal suspend fun setAssistantDirectory(
        assistantId: String,
        directory: WorkspaceDefaultDirectory?,
        current: () -> Boolean = { true },
    ): Boolean =
        withContext(Dispatchers.IO) {
            if (assistantId.isBlank()) return@withContext false
            mutex.withLock {
                resultOf {
                    val state = read()
                    val updated = if (directory == null) state.assistantDirectories - assistantId
                    else state.assistantDirectories + (assistantId to directory)
                    if (!current()) return@withLock false
                    write(state.copy(assistantDirectories = updated))
                }.onError { _, error -> Logger.w(TAG, "无法保存助手的默认工作目录", error) }.isSuccess
            }
        }

    internal suspend fun seedAssistantDirectory(
        sessionId: String, assistantId: String, createdAt: Long?, revision: String = UUID.randomUUID().toString(),
    ) =
        withContext(Dispatchers.IO) {
            mutex.withLock {
                val state = read()
                if (sessionId in state.mounts) return@withLock
                val directory = state.assistantDirectories[assistantId]?.takeIf { it.assistantCreatedAt == createdAt }
                    ?: return@withLock
                write(state.copy(
                    mounts = state.mounts + (sessionId to listOf(directory.mountId)),
                    sessionDirectories = state.sessionDirectories + (sessionId to directory),
                    revocations = state.revocations + (sessionId to revision),
                ))
            }
        }

    internal suspend fun prepareFileGrantSession(sessionId: String, revision: String = UUID.randomUUID().toString()): Boolean =
        withContext(Dispatchers.IO) {
            mutex.withLock {
                val state = read()
                if (sessionId.isBlank() || sessionId in state.mounts) return@withLock false
                write(state.copy(
                    mounts = state.mounts + (sessionId to listOf(FILE_GRANT_PENDING)),
                    revocations = state.revocations + (sessionId to revision),
                ))
                true
            }
        }

    internal suspend fun discardUncommittedSeeds(revisions: Map<String, String>) = withContext(Dispatchers.IO) {
        if (revisions.isEmpty()) return@withContext
        mutex.withLock {
            val state = read()
            val ids = revisions.filter { (id, revision) -> state.revocations[id] == revision }.keys
            if (ids.isEmpty()) return@withLock
            write(state.copy(
                mounts = state.mounts - ids,
                sessionDirectories = state.sessionDirectories - ids,
                revocations = state.revocations - ids,
            ))
        }
    }

    internal suspend fun inheritWorkspaceDirectory(
        from: String, to: String, revision: String = UUID.randomUUID().toString(),
    ) = withContext(Dispatchers.IO) {
        mutex.withLock {
            val state = read()
            check(to !in state.mounts)
            val scope = state.mounts[from] ?: return@withLock
            // 单文件授权不能随历史消息转移给新的会话。
            val allowed = scope.filterNot { it.startsWith(WorkspaceFileAccess.SCOPE_PREFIX) }
            val directories = state.sessionDirectories[from]?.let {
                state.sessionDirectories + (to to it)
            } ?: state.sessionDirectories
            write(state.copy(
                mounts = state.mounts + (to to allowed),
                sessionDirectories = directories,
                revocations = state.revocations + (to to revision),
            ))
        }
    }

    internal suspend fun sessionDirectory(sessionId: String?): SessionWorkspaceDirectory {
        if (sessionId.isNullOrBlank()) return SessionWorkspaceDirectory(null, null)
        return withContext(Dispatchers.IO) {
            mutex.withLock {
                val state = readForAuthorization() ?: return@withLock SessionWorkspaceDirectory(emptySet(), null)
                SessionWorkspaceDirectory(state.mounts[sessionId]?.toSet(), state.sessionDirectories[sessionId])
            }
        }
    }

    internal suspend fun exportAuthorization(sessionId: String?): String? {
        if (sessionId.isNullOrBlank()) return ""
        return withContext(Dispatchers.IO) {
            mutex.withLock {
                val state = readForAuthorization() ?: return@withLock null
                val marker = state.mounts[sessionId]?.singleOrNull()
                val file = marker?.takeIf { it.startsWith(WorkspaceFileAccess.SCOPE_PREFIX) }?.let { scope ->
                    state.fileAccess.firstOrNull { WorkspaceFileAccess.SCOPE_PREFIX + it.id == scope }
                        ?.let(state::effectiveAccess)
                }
                if (marker?.startsWith(WorkspaceFileAccess.SCOPE_PREFIX) == true &&
                    file?.stateAt(System.currentTimeMillis()) != WorkspaceFileAccessState.ACTIVE
                ) return@withLock null
                "${sessionId in state.mounts}:${state.revocations[sessionId].orEmpty()}"
            }
        }
    }

    /**
     * 某个会话可用的挂载标识。
     *
     * @param sessionId 会话 id；为空表示没有会话上下文（例如后台定时任务）
     * @return 允许的挂载集合；null 表示不限制
     */
    suspend fun allowedMountIds(sessionId: String?): Set<String>? {
        if (sessionId.isNullOrBlank()) return null
        return withContext(Dispatchers.IO) {
            mutex.withLock {
                when (val result = resultOf { read().mounts[sessionId]?.toSet() }) {
                    is Result.Success -> result.data
                    is Result.Error -> {
                        Logger.w(TAG, "无法核对会话的目录授权", result.throwable)
                        emptySet()
                    }
                }
            }
        }
    }

    /**
     * 设置某个会话可用的挂载。
     *
     * @param ids 为空集合时表示清除绑定，回到不限制
     */
    suspend fun setAllowed(sessionId: String, ids: Set<String>): Boolean = replaceScope(sessionId, ids.takeIf { it.isNotEmpty() })

    internal suspend fun replaceScope(sessionId: String, ids: Set<String>?): Boolean = withContext(Dispatchers.IO) {
        if (sessionId.isBlank()) return@withContext false
        mutex.withLock {
            val saved = resultOf {
                val state = read()
                val updated = if (ids == null) {
                    state.copy(mounts = state.mounts - sessionId)
                } else {
                    state.copy(
                        mounts = state.mounts + (sessionId to ids.sorted()),
                        revocations = state.revocations + (sessionId to UUID.randomUUID().toString()),
                    )
                }
                write(updated.copy(sessionDirectories = updated.sessionDirectories - sessionId))
            }.onError { _, error -> Logger.w(TAG, "无法保存会话的目录授权", error) }.isSuccess
            if (saved && ids != null) {
                val key = storeFile to sessionId
                runningScripts[key]?.forEach { script -> script.revoked.complete(Unit) }
                runningProcesses[key]?.forEach { command ->
                    command.revoked.complete(Unit)
                    stopProcess(command.process)
                }
            }
            saved
        }
    }

    internal suspend fun <T> startUnrestrictedCommand(sessionId: String, launch: () -> T): T? = withContext(Dispatchers.IO) {
        if (sessionId.isBlank()) return@withContext null
        mutex.withLock {
            if (allowsUnrestrictedCommand(sessionId)) launch() else null
        }
    }

    internal suspend fun <T> withUnrestrictedProcess(
        sessionId: String,
        launch: () -> Process,
        collect: suspend (Process, Deferred<Unit>) -> T,
    ): T? = withContext(Dispatchers.IO) {
        if (sessionId.isBlank()) return@withContext null
        val key = storeFile to sessionId
        val script = currentCoroutineContext()[WorkspaceScriptScope]
            ?.takeIf { it.bindingFile == storeFile && it.sessionId == sessionId }
        val command = mutex.withLock {
            val state = readForAuthorization() ?: return@withLock null
            val allowed = if (script == null) {
                sessionId !in state.mounts
            } else {
                !script.revoked.isCompleted && authorizationMatches(state, sessionId, script.authorizationToken)
            }
            if (!allowed) return@withLock null
            RunningProcess(launch()).also { runningProcesses.getOrPut(key) { mutableSetOf() }.add(it) }
        } ?: return@withContext null
        try {
            val result = collect(command.process, command.revoked)
            mutex.withLock {
                removeProcess(key, command)
                result.takeUnless { command.revoked.isCompleted }
            }
        } finally {
            withContext(NonCancellable) {
                mutex.withLock { removeProcess(key, command) }
                stopProcess(command.process)
            }
        }
    }

    internal suspend fun <T> withUnrestrictedScript(sessionId: String, execute: suspend () -> T): T? = withContext(Dispatchers.IO) {
        if (sessionId.isBlank()) return@withContext null
        val key = storeFile to sessionId
        val script = mutex.withLock {
            val state = readForAuthorization() ?: return@withLock null
            if (sessionId in state.mounts) return@withLock null
            WorkspaceScriptScope(storeFile, sessionId, state.revocations[sessionId].orEmpty(), this@WorkspaceSessionBindingStore)
                .also { runningScripts.getOrPut(key) { mutableSetOf() }.add(it) }
        } ?: return@withContext null
        var delivered = false
        try {
            val result = withContext(script) { execute() }
            mutex.withLock {
                removeScript(key, script)
                delivered = !script.revoked.isCompleted && authorizationMatches(readForAuthorization(), sessionId, script.authorizationToken)
            }
            result.takeIf { delivered }
        } finally {
            withContext(NonCancellable) {
                mutex.withLock { removeScript(key, script) }
                if (!delivered) script.discardOutputs()
            }
        }
    }

    private fun removeScript(key: Pair<File, String>, script: WorkspaceScriptScope) {
        val scripts = runningScripts[key] ?: return
        scripts.remove(script)
        if (scripts.isEmpty()) runningScripts.remove(key)
    }

    private fun removeProcess(key: Pair<File, String>, command: RunningProcess) {
        val commands = runningProcesses[key] ?: return
        commands.remove(command)
        if (commands.isEmpty()) runningProcesses.remove(key)
    }

    private fun allowsUnrestrictedCommand(sessionId: String): Boolean = readForAuthorization()?.let { sessionId !in it.mounts } == true

    internal suspend fun <T> withUnrestrictedOutput(
        sessionId: String,
        authorizationToken: String,
        deliver: suspend () -> T,
    ): WorkspaceOutput<T> = withContext(Dispatchers.IO) {
        mutex.withLock {
            val state = readForAuthorization() ?: return@withLock WorkspaceOutput.Unavailable
            if (!authorizationMatches(state, sessionId, authorizationToken)) return@withLock WorkspaceOutput.Revoked
            WorkspaceOutput.Delivered(deliver())
        }
    }

    private fun readForAuthorization(): BindingState? = resultOf { read() }
        .onError { _, error -> Logger.w(TAG, "无法核对命令的会话权限", error) }
        .getOrNull()

    private fun authorizationMatches(state: BindingState?, sessionId: String, token: String): Boolean =
        state != null && sessionId !in state.mounts && state.revocations[sessionId].orEmpty() == token

    private fun stopProcess(process: Process) {
        resultOf {
            if (process.isAlive) process.destroyForcibly()
            Unit
        }.onError { _, error ->
            Logger.w(TAG, "无法终止会话前台命令", error)
        }
    }

    internal suspend fun recordFileAccess(access: WorkspaceFileAccess) = withContext(Dispatchers.IO) {
        mutex.withLock {
            val state = read()
            val previousDecision = state.fileAccess.firstOrNull { it.id == access.id }
            if (previousDecision != null) {
                check(previousDecision.sessionId == access.sessionId && previousDecision.file == access.file)
                return@withLock
            }
            val id = access.sessionId
            val marker = WorkspaceFileAccess.SCOPE_PREFIX + access.id
            val scope = if (id == null) state.mounts else {
                val previous = state.mounts[id]
                check(previous == null || previous == listOf(marker) || previous == listOf(FILE_GRANT_PENDING))
                state.mounts + (id to listOf(marker))
            }
            val recent = (listOf(access) + state.fileAccess.filterNot { it.id == access.id })
            val retained = recent.filterIndexed { index, entry ->
                index < 100 || entry.stateAt(access.createdAt) == WorkspaceFileAccessState.ACTIVE
            }
            write(state.copy(
                mounts = scope,
                revocations = if (id == null) state.revocations else state.revocations + (id to UUID.randomUUID().toString()),
                fileAccess = retained,
                sessionDirectories = if (id == null) state.sessionDirectories else state.sessionDirectories - id,
            ))
        }
    }

    internal suspend fun recentFileAccess(): List<WorkspaceFileAccess> = withContext(Dispatchers.IO) {
        mutex.withLock { read().let { state -> state.fileAccess.map { state.effectiveAccess(it) } } }
    }

    internal suspend fun scopedFileAccess(scope: Set<String>): WorkspaceFileAccess? = withContext(Dispatchers.IO) {
        val marker = scope.singleOrNull()?.takeIf { it.startsWith(WorkspaceFileAccess.SCOPE_PREFIX) }
            ?: return@withContext null
        mutex.withLock {
            val state = read()
            state.fileAccess.firstOrNull { WorkspaceFileAccess.SCOPE_PREFIX + it.id == marker }
                ?.let { state.effectiveAccess(it) }
        }
    }

    internal suspend fun revokeFileAccess(id: String, now: Long) = withContext(Dispatchers.IO) {
        mutex.withLock {
            val state = read()
            write(state.copy(fileAccess = state.fileAccess.map {
                if (it.id == id && it.revokedAt == null) it.copy(revokedAt = now) else it
            }))
        }
    }

    internal suspend fun revokeFileTree(mountId: String, path: String, now: Long) = withContext(Dispatchers.IO) {
        mutex.withLock {
            val state = read()
            val updated = state.fileAccess.map {
                if (it.sessionId != null && it.revokedAt == null && it.file.mountId == mountId &&
                    (it.file.path == path || it.file.path.startsWith("$path/"))
                ) it.copy(revokedAt = now) else it
            }
            if (state.fileAccess != updated) write(state.copy(fileAccess = updated))
        }
    }

    /** 清除某个会话的绑定。 */
    suspend fun clear(sessionId: String): Boolean = setAllowed(sessionId, emptySet())

    /** 把挂载从所有会话的绑定里摘掉，避免删挂载后留下悬空 id。 */
    suspend fun forgetMount(mountId: String): Boolean = withContext(Dispatchers.IO) {
        mutex.withLock {
            resultOf {
                val state = read()
                val now = System.currentTimeMillis()
                val updated = state.copy(
                    mounts = state.mounts.mapValues { (_, ids) -> ids - mountId },
                    fileAccess = state.fileAccess.map {
                        if (it.file.mountId == mountId && it.sessionId != null && it.revokedAt == null) {
                            it.copy(revokedAt = now)
                        } else {
                            it
                        }
                    },
                )
                if (updated != state) write(updated)
            }.onError { _, error -> Logger.w(TAG, "无法清理已移除目录的会话引用", error) }.isSuccess
        }
    }

    private fun read(): BindingState {
        if (!storeFile.exists()) return BindingState()
        val data = storeFile.readText(Charsets.UTF_8)
        val root = json.parseToJsonElement(data) as? JsonObject ?: error("Invalid workspace binding record")
        if (root["version"] == JsonPrimitive(1)) return json.decodeFromString(BindingState.serializer(), data)
        val legacyMounts = json.decodeFromString(serializer, data)
        return BindingState(mounts = legacyMounts, revocations = legacyMounts.keys.associateWith { "legacy-restricted" })
    }

    /**
     * 原子写入：同目录临时文件 + 替换。
     *
     * 与挂载表同一理由：AtomicFile 的 finishWrite 在替换失败时不抛错，会把「授权已保存」
     * 变成一句谎话 —— 撤权实际没落盘，重开应用后又恢复。
     */
    private fun write(state: BindingState) {
        AtomicFileStore.writeText(storeFile, json.encodeToString(BindingState.serializer(), state))
        notifyScopeChanged()
    }

    suspend fun backupSnapshot(): String = withContext(Dispatchers.IO) {
        mutex.withLock { json.encodeToString(BindingState.serializer(), read()) }
    }

    suspend fun restoreSnapshot(raw: String?, sessionIds: Set<String>) = withContext(Dispatchers.IO) {
        mutex.withLock {
            val restored = if (raw == null) {
                BindingState(mounts = sessionIds.associateWith { emptyList() })
            } else {
                val root = json.parseToJsonElement(raw) as? JsonObject ?: error("Invalid workspace scope backup")
                if (root["version"] == JsonPrimitive(1)) {
                    json.decodeFromString(BindingState.serializer(), raw)
                } else {
                    BindingState(mounts = json.decodeFromString(serializer, raw))
                }
            }
            write(
                restored.copy(
                    mounts = restored.mounts.filterKeys { it in sessionIds }.mapValues { (_, ids) ->
                        ids.filterNot { it.startsWith(WorkspaceFileAccess.SCOPE_PREFIX) }
                    },
                    revocations = sessionIds.associateWith { UUID.randomUUID().toString() },
                    sessionDirectories = restored.sessionDirectories.filterKeys { it in sessionIds },
                    fileAccess = emptyList(),
                ),
            )
        }
    }

    companion object {
        // 同一份授权表可能由不同会话实例写入。
        private val revision = MutableStateFlow(0L)
        internal val scopeChanges = revision.asStateFlow()
        internal fun notifyScopeChanged() = revision.update { it + 1 }
        private const val TAG = "WorkspaceSessionBindingStore"
        private const val FILE_GRANT_PENDING = "@file/pending"
        private val mutex = Mutex()
        private val runningProcesses = mutableMapOf<Pair<File, String>, MutableSet<RunningProcess>>()
        private val runningScripts = mutableMapOf<Pair<File, String>, MutableSet<WorkspaceScriptScope>>()
    }

    private class RunningProcess(val process: Process) {
        val revoked = CompletableDeferred<Unit>()
    }

    @Serializable
    private data class BindingState(
        val version: Int = 1,
        val mounts: Map<String, List<String>> = emptyMap(),
        val revocations: Map<String, String> = emptyMap(),
        val fileAccess: List<WorkspaceFileAccess> = emptyList(),
        val assistantDirectories: Map<String, WorkspaceDefaultDirectory> = emptyMap(),
        val sessionDirectories: Map<String, WorkspaceDefaultDirectory> = emptyMap(),
    ) {
        fun effectiveAccess(access: WorkspaceFileAccess): WorkspaceFileAccess {
            val session = access.sessionId ?: return access
            val marker = WorkspaceFileAccess.SCOPE_PREFIX + access.id
            return if (access.revokedAt == null && mounts[session] != listOf(marker)) {
                access.copy(revokedAt = access.createdAt)
            } else {
                access
            }
        }
    }
}

internal sealed interface WorkspaceOutput<out T> {
    data class Delivered<T>(val value: T) : WorkspaceOutput<T>
    data object Revoked : WorkspaceOutput<Nothing>
    data object Unavailable : WorkspaceOutput<Nothing>
}
