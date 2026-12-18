package io.zer0.muse.workspace

import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.ParcelFileDescriptor
import android.provider.DocumentsContract
import android.system.Os
import android.system.OsConstants
import android.system.StructStat
import io.zer0.common.Hashing
import io.zer0.common.Logger
import io.zer0.common.ProcessWriteGate
import io.zer0.common.Result
import io.zer0.common.resultOf
import io.zer0.muse.data.artifact.ArtifactEntity
import io.zer0.muse.data.artifact.ArtifactRepository
import io.zer0.muse.data.artifact.WORKSPACE_FILE_ARTIFACT_TYPE
import io.zer0.muse.data.artifact.WorkspaceArtifactMove
import io.zer0.muse.data.artifact.WorkspaceArtifactReferenceUpdate
import io.zer0.muse.data.artifact.WorkspaceFileArtifact
import io.zer0.muse.terminal.TerminalJobRegistry
import io.zer0.muse.data.session.SessionRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import java.io.File
import java.io.InputStream
import java.nio.channels.Channels
import java.nio.file.StandardOpenOption
import java.nio.file.Files
import java.nio.file.attribute.BasicFileAttributes
import java.security.MessageDigest
import java.util.Locale
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/**
 * 工作区管理器。
 *
 * 工作区由若干条「挂载」组成，每条挂载是一块单独授权的目录，自带能力位
 * （能否列目录、能否读、能否写）。默认挂载 [WorkspaceMount.MAIN_ID] 指向应用沙盒内的
 * 固定目录，路径不写前缀时一律落到它上面——老数据、老工具调用、老模型习惯全部照常。
 *
 * 路径语法：`挂载标识:/相对路径`。前缀只认已注册的标识，`a/b.jpg` 这种普通相对路径
 * 不会被误判成挂载。
 *
 * 安全边界：每条挂载的 [WorkspaceFs] 自己负责把相对路径钉在自己的根目录里；
 * 本类额外做三道校验——能力位、`..` 段、会话可见范围。
 *
 * @param context 应用 Context（用于定位 filesDir）
 */
class WorkspaceManager internal constructor(
    private val context: Context,
    private val treeGrants: WorkspaceTreeGrants,
    private val artifacts: ArtifactRepository? = null,
    private val historySessions: SessionRepository? = null,
    private val legacyAppend: LegacyExportAppend = NativeExportAppend,
) {
    constructor(context: Context) : this(context, AndroidWorkspaceTreeGrants(context.contentResolver))

    internal constructor(context: Context, artifacts: ArtifactRepository, historySessions: SessionRepository? = null) :
        this(context, AndroidWorkspaceTreeGrants(context.contentResolver), artifacts, historySessions)

    /**
     * 默认挂载的根目录。
     *
     * 位置由 [WorkspaceLocation] 决定：默认仍是私有目录（历史路径不变），
     * 用户在界面上主动选了「放到下载目录」并且拿到「所有文件访问」之后才换成 `Download/Muse`。
     */
    val rootDir: File = WorkspaceLocation.resolve(context)

    private val mountStore = WorkspaceMountStore(context)
    private val textHistory = WorkspaceFileHistory(File(context.noBackupFilesDir, "workspace-text-history.json"))

    private val bindingStore = WorkspaceSessionBindingStore(context)
    private val localStages by lazy { LocalWorkspaceStages(privateStageRecords(context.noBackupFilesDir)) }
    private val safStages = SafWorkspaceStages(File(context.noBackupFilesDir, "workspace-saf-stages"))

    /**
     * 按路径分配的写锁。同一文件的读—改—写串行，不同文件并行。
     *
     * 约定：`受锁方法内部不要再调用会加锁的公开方法` —— 这里用的是不可重入的
     * [kotlinx.coroutines.sync.Mutex]，重入会等到超时。
     */
    private val pathLocks = WorkspacePathLock()
    private val fileReferences = Mutex()

    internal suspend fun <T> withFileReferences(block: suspend () -> T): T = fileReferences.withLock { block() }

    // ── 挂载管理 ──────────────────────────────────────────────────────────────

    /** 全部挂载，默认挂载排第一。 */
    suspend fun mounts(): List<WorkspaceMount> = withContext(Dispatchers.IO) {
        mountStore.mounts().map(::withCurrentGrant)
    }

    /** 按标识查一条挂载。 */
    suspend fun findMount(id: String): WorkspaceMount? = withContext(Dispatchers.IO) {
        mountStore.find(id)?.let(::withCurrentGrant)
    }

    /**
     * 新增或更新一条挂载。
     *
     * 只登记授权，不动磁盘上的文件。
     */
    suspend fun upsertMount(mount: WorkspaceMount): WorkspaceMountStore.MountStoreResult = mutateMounts {
        val previous = mountStore.find(mount.id)
        if (previous != null && (previous.provider != mount.provider ||
                previous.rootPath != mount.rootPath || previous.treeUri != mount.treeUri)
        ) {
            return@mutateMounts WorkspaceMountStore.MountStoreResult.Error("目录位置已变化，请重新添加目录")
        }
        if (mount.provider == MountProvider.SAF && !withCurrentGrant(mount).canRead) {
            return@mutateMounts WorkspaceMountStore.MountStoreResult.Error("目录授权不可用，请重新选择目录")
        }
        mountStore.upsert(mount).also { result ->
            if (result is WorkspaceMountStore.MountStoreResult.Success &&
                (previous == null || previous.canRead != mount.canRead ||
                    previous.artifactMoveIdentity() != mount.artifactMoveIdentity())
            ) exportMountRevisions.remove(context.filesDir to mount.id)
        }
    }

    suspend fun registerSafDirectory(uri: Uri, id: String, label: String): WorkspaceMountStore.MountStoreResult = mutateMounts {
        if (!DocumentsContract.isTreeUri(uri)) {
            return@mutateMounts WorkspaceMountStore.MountStoreResult.Error("请选择一个目录")
        }
        val existing = mountStore.mounts().firstOrNull { it.provider == MountProvider.SAF && it.treeUri == uri.toString() }
        if (existing?.removalPending == true) {
            return@mutateMounts WorkspaceMountStore.MountStoreResult.Error("请先完成移除，再添加目录")
        }
        if (existing == null && (!WorkspaceMount.isValidId(id) || mountStore.find(id) != null)) {
            return@mutateMounts WorkspaceMountStore.MountStoreResult.Error("目录标识已存在，请重新添加")
        }
        val before = currentGrantModes(uri)
            ?: return@mutateMounts WorkspaceMountStore.MountStoreResult.Error("无法核对系统目录授权")
        val confirmedModes = when {
            acquireTreeGrant(uri, TREE_READ or TREE_WRITE) -> TREE_READ or TREE_WRITE
            acquireTreeGrant(uri, TREE_READ) -> TREE_READ
            else -> return@mutateMounts WorkspaceMountStore.MountStoreResult.Error("无法保存目录授权，请重新选择目录")
        }
        suspend fun rollback(added: Int) {
            if (releaseTreeGrant(uri, added)) return
            // 新挂载只登记待清理权限，已有挂载继续使用原能力范围。
            val cleanup = if (existing == null) {
                mountStore.recordGrantCleanup(WorkspaceMount(
                    id = id, label = label, provider = MountProvider.SAF, treeUri = uri.toString(),
                    createdAt = System.currentTimeMillis(), ownedGrantModes = added,
                ))
            } else {
                mountStore.upsert(existing.copy(ownedGrantModes = (existing.ownedGrantModes ?: before) or added))
            }
            if (cleanup is WorkspaceMountStore.MountStoreResult.Error) {
                Logger.w(TAG, "无法记录待撤销的目录授权")
            }
        }
        val after = currentGrantModes(uri) ?: run {
            rollback(confirmedModes and before.inv())
            return@mutateMounts WorkspaceMountStore.MountStoreResult.Error("无法核对系统目录授权")
        }
        val added = after and confirmedModes and before.inv()
        if ((after and TREE_READ) == 0) {
            rollback(added)
            return@mutateMounts WorkspaceMountStore.MountStoreResult.Error("无法保存目录授权，请重新选择目录")
        }
        val mount = (existing ?: WorkspaceMount(
            id = id,
            label = label,
            provider = MountProvider.SAF,
            treeUri = uri.toString(),
            createdAt = System.currentTimeMillis(),
        )).copy(
            capabilities = if ((after and confirmedModes and TREE_WRITE) != 0) WorkspaceMount.DEFAULT_CAPABILITIES
                else WorkspaceMount.READ_ONLY_CAPABILITIES,
            ownedGrantModes = (existing?.let { it.ownedGrantModes ?: before } ?: 0) or added,
        )
        val result = mountStore.upsert(mount)
        if (result is WorkspaceMountStore.MountStoreResult.Error) {
            rollback(added)
        } else if (existing == null || before and TREE_READ == 0) {
            exportMountRevisions.remove(context.filesDir to mount.id)
        }
        result
    }

    /**
     * 移除一条挂载。
     *
     * 同时清掉各会话里对它的引用，避免留下悬空标识。
     *
     * @return 是否真的删掉了一条
     */
    suspend fun removeMount(id: String): Boolean = mutateMounts {
        val mount = mountStore.beginRemoval(id) ?: return@mutateMounts false
        exportMountRevisions.remove(context.filesDir to id)
        if (!bindingStore.forgetMount(id)) return@mutateMounts false
        if (mount.provider == MountProvider.SAF) {
            val uri = mount.treeUri?.takeIf(String::isNotBlank)?.let(Uri::parse)
            if (uri != null && !releaseTreeGrant(uri, mount.ownedGrantModes ?: (TREE_READ or TREE_WRITE))) {
                return@mutateMounts false
            }
        }
        mountStore.finishRemoval(id)
    }

    private suspend fun <T> mutateMounts(block: suspend () -> T): T = withContext(Dispatchers.IO) {
        mountMutationLock.withLock { withContext(NonCancellable) { block() } }
    }

    private fun acquireTreeGrant(uri: Uri, modes: Int): Boolean = resultOf { treeGrants.persist(uri, modes) }
        .onError { _, error -> Logger.w(TAG, "无法保存系统目录授权", error) }.isSuccess

    private fun releaseTreeGrant(uri: Uri, modes: Int): Boolean {
        if (modes == 0) return true
        val heldModes = resultOf { treeGrants.modes(uri) and modes }
            .onError { _, error -> Logger.w(TAG, "无法核对待撤销的目录授权", error) }
            .getOrNull() ?: return false
        if (heldModes == 0) return true
        return resultOf { treeGrants.release(uri, heldModes) }
            .onError { _, error -> Logger.w(TAG, "无法撤销系统目录授权", error) }
            .isSuccess
    }

    private fun currentGrantModes(uri: Uri): Int? = resultOf { treeGrants.modes(uri) }
        .onError { _, error -> Logger.w(TAG, "无法核对系统目录授权", error) }
        .getOrNull()

    private fun withCurrentGrant(mount: WorkspaceMount): WorkspaceMount {
        if (mount.removalPending) return mount.copy(capabilities = emptySet())
        if (mount.provider != MountProvider.SAF) return mount
        val uri = mount.treeUri?.takeIf(String::isNotBlank)?.let(Uri::parse)
        val modes = uri?.let(::currentGrantModes) ?: 0
        if ((modes and TREE_READ) == 0) return mount.copy(capabilities = emptySet())
        if ((modes and TREE_WRITE) == 0) return mount.copy(capabilities = mount.capabilities - MountCapability.WRITE)
        return mount
    }

    /** 记录一次使用时间，供界面排序。 */
    suspend fun touchMount(id: String) {
        mountStore.touch(id)
    }

    /** 某个会话可用的挂载标识；null 表示不限制。 */
    suspend fun sessionMountIds(sessionId: String?): Set<String>? {
        val access = bindingStore.sessionDirectory(sessionId)
        return access.currentScope(access.directory?.let { findMount(it.mountId) })
    }

    /**
     * 只读查询会话对某个文件的读取授权：不读取文件内容，供交付复核区分「授权撤回」与「原件不存在」。
     *
     * 会话限定为单文件临时授权时返回 [WorkspaceFileGrantState.ACTIVE] 或 [WorkspaceFileGrantState.REVOKED]；
     * 其余情况返回 [WorkspaceFileGrantState.UNRESTRICTED]。
     */
    internal suspend fun workspaceFileGrantState(sessionId: String?, path: String): WorkspaceFileGrantState {
        val scope = sessionMountIds(sessionId) ?: return WorkspaceFileGrantState.UNRESTRICTED
        if (scope.none { it.startsWith(WorkspaceFileAccess.SCOPE_PREFIX) }) return WorkspaceFileGrantState.UNRESTRICTED
        val grant = bindingStore.scopedFileAccess(scope) ?: return WorkspaceFileGrantState.REVOKED
        val active = grant.stateAt(System.currentTimeMillis()) == WorkspaceFileAccessState.ACTIVE
        return if (active && grant.file.path == path) WorkspaceFileGrantState.ACTIVE else WorkspaceFileGrantState.REVOKED
    }

    internal suspend fun sessionWorkspaceToolPath(sessionId: String?, path: String): String =
        bindingStore.sessionDirectory(sessionId).toolPath(path)

    internal suspend fun assistantDefaultDirectory(assistantId: String, createdAt: Long): AssistantWorkspaceDirectoryOptions =
        AssistantWorkspaceDirectoryOptions(bindingStore.assistantDirectory(assistantId, createdAt), mounts())

    internal suspend fun setAssistantDefaultDirectory(
        assistantId: String,
        createdAt: Long,
        selected: WorkspaceMount?,
        current: () -> Boolean,
    ): Boolean = mutateMounts {
        if (!current()) return@mutateMounts false
        val directory = selected?.let { expected ->
            val saved = WorkspaceDefaultDirectory(createdAt, expected.id, expected.artifactMoveIdentity(), expected.label)
            val actual = mountStore.find(expected.id)?.let(::withCurrentGrant) ?: return@mutateMounts false
            if (actual.system || !saved.isAvailable(actual)) return@mutateMounts false
            saved
        }
        bindingStore.setAssistantDirectory(assistantId, directory, current)
    }

    /** 设置某个会话可用的挂载；传空集合表示取消限制。 */
    suspend fun setSessionMounts(sessionId: String, ids: Set<String>): Boolean =
        replaceSessionMountScope(sessionId, ids.takeIf { it.isNotEmpty() })

    internal suspend fun replaceSessionMountScope(sessionId: String, ids: Set<String>?): Boolean = mutateMounts {
        val activeIds = mountStore.mounts().filterNot { it.removalPending }.mapTo(mutableSetOf()) { it.id }
        if (!activeIds.containsAll(ids.orEmpty()) || !bindingStore.replaceScope(sessionId, ids)) {
            return@mutateMounts false
        }
        if (ids != null) TerminalJobRegistry.workspaceJobs.stopSession(sessionId)
        true
    }

    // ── 内部：解析目标 ────────────────────────────────────────────────────────

    /** 一次解析的结果：落在哪条挂载、相对路径、用哪个文件系统。 */
    private class Target(
        val mount: WorkspaceMount,
        val relative: String,
        val fs: WorkspaceFs,
        val display: String,
    )

    /**
     * 把一条用户路径解析成可执行的目标。
     *
     * 三段校验：挂载是否存在、本会话是否可见、能力位是否满足；再拒绝 `..` 段。
     *
     * @param path 原始路径，可带 `mount:/` 前缀
     * @param need 本次操作需要的能力，null 表示不校验
     * @param scope 本会话可用的挂载集合，null 表示不限制
     * @param allowRoot 是否允许直接指向挂载根目录
     */
    private suspend fun target(path: String, need: MountCapability?, scope: Set<String>?, allowRoot: Boolean): Target {
        val available = mountStore.mounts()
        val ids = available.mapTo(mutableSetOf()) { it.id }
        val trimmed = path.trim()
        val explicitId = when {
            trimmed.endsWith(':') -> trimmed.dropLast(1)
            else -> trimmed.substringBefore(WorkspacePathParser.PREFIX_SEPARATOR, "")
        }
        if (WorkspaceMount.isValidId(explicitId) && explicitId !in ids) {
            throw WorkspaceIoException("挂载不存在: $explicitId")
        }
        val parsed = WorkspacePathParser.parse(path, ids)
        val mountId = parsed.mountId ?: WorkspacePathParser.DEFAULT_MOUNT_ID
        val configured = available.firstOrNull { it.id == mountId } ?: throw WorkspaceIoException("挂载不存在: $mountId")
        val limitedFile = if (scope != null && mountId !in scope) {
            val access = bindingStore.scopedFileAccess(scope)
            if (need != MountCapability.READ || access == null ||
                access.stateAt(System.currentTimeMillis()) != WorkspaceFileAccessState.ACTIVE ||
                access.file.path != displayOf(configured, parsed.relative) || access.file.mountId != mountId
            ) {
                throw WorkspaceIoException("「${configured.label}」不在本会话可用范围")
            }
            access
        } else {
            null
        }
        if (configured.removalPending) throw WorkspaceIoException("请在挂载管理中完成移除")
        val mount = withCurrentGrant(configured)
        if (configured.provider == MountProvider.SAF && mount.capabilities.isEmpty()) {
            throw WorkspaceIoException("「${configured.label}」的目录授权不可用，请重新选择该目录")
        }
        checkCapability(mount, need)
        checkPath(parsed, allowRoot)
        val resolved = Target(mount, parsed.relative, fsFor(mount), displayOf(mount, parsed.relative))
        if (limitedFile != null) {
            val current = resultOf {
                processingSource(resolved) {
                    check(bindingStore.scopedFileAccess(requireNotNull(scope))
                        ?.permits(limitedFile.file, System.currentTimeMillis()) == true)
                }
            }.onError { _, error -> Logger.w(TAG, "Could not verify the authorized workspace file", error) }.getOrNull()
            val active = bindingStore.scopedFileAccess(requireNotNull(scope))
            if (current == null || active?.permits(current.version, System.currentTimeMillis()) != true) {
                throw WorkspaceIoException(context.getString(io.zer0.muse.R.string.ui107_workspace_unavailable))
            }
        }
        return resolved
    }

    internal data class ProcessingSource(val version: WorkspaceFileVersion, val uri: Uri)

    internal suspend fun processingSource(entry: WorkspaceEntry): ProcessingSource? = withContext(Dispatchers.IO) {
        if (entry.isDirectory) return@withContext null
        resultOf {
            val target = target(selectedEntryPath(entry), MountCapability.READ, scope = null, allowRoot = false)
            lockedBy(target) {
                if (entry.identity != null) {
                    val selected = target.fs.list(target.relative.substringBeforeLast('/', "")).firstOrNull {
                        it.relativePath == target.relative
                    }
                    if (selected?.identity != entry.identity) return@lockedBy null
                }
                processingSource(target)
            }
        }.onError { _, error -> Logger.w(TAG, "Could not resolve the workspace file version", error) }.getOrNull()
    }

    internal suspend fun isProcessingSourceCurrent(file: WorkspaceFileVersion): Boolean = withContext(Dispatchers.IO) {
        resultOf {
            val target = target(file.path, MountCapability.READ, scope = null, allowRoot = false)
            lockedBy(target) { processingSource(target)?.version == file }
        }.onError { _, error -> Logger.w(TAG, "Could not revalidate the workspace file version", error) }.getOrNull() == true
    }

    internal suspend fun isProcessingSourceVisible(file: WorkspaceFileVersion): Boolean = withContext(Dispatchers.IO) {
        resultOf {
            val target = target(file.path, MountCapability.READ, scope = null, allowRoot = false)
            val uri = target.fs.contentUri(target.relative) ?: return@resultOf false
            target.mount.id == file.mountId && target.mount.createdAt == file.mountCreatedAt &&
                target.processingIdentity(uri) == file.identity &&
                target.fs.lastModified(target.relative) == file.modifiedAt
        }.onError { _, error -> Logger.w(TAG, "Could not verify whether the granted file is still present", error) }
            .getOrNull() == true
    }

    internal suspend fun recordFileAccess(file: WorkspaceFileVersion, decisionId: String, sessionId: String?): Boolean {
        val generation = ProcessWriteGate.generation
        if (sessionId != null && !isProcessingSourceCurrent(file)) return false
        return mutateMounts {
            if (ProcessWriteGate.restoring || generation != ProcessWriteGate.generation ||
                (sessionId != null && !isProcessingSourceVisible(file))
            ) return@mutateMounts false
            val now = System.currentTimeMillis()
            bindingStore.recordFileAccess(
                WorkspaceFileAccess(decisionId, file, now, sessionId?.let { now + WorkspaceFileAccess.HOUR_MS }, sessionId),
            )
            true
        }
    }

    internal suspend fun recentFileAccess(): List<WorkspaceFileAccess> = bindingStore.recentFileAccess()

    internal suspend fun revokeFileAccess(id: String) = bindingStore.revokeFileAccess(id, System.currentTimeMillis())

    private suspend fun processingSource(target: Target, beforeRead: suspend () -> Unit = {}): ProcessingSource? {
        val uri = target.fs.contentUri(target.relative) ?: return null
        val before = target.processingIdentity(uri)
        val modifiedAt = target.fs.lastModified(target.relative)
        val digest = MessageDigest.getInstance("SHA-256")
        var size = 0L
        val stream = context.contentResolver.openInputStream(uri) ?: return null
        val operation = currentCoroutineContext()
        stream.use { input ->
            val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
            while (true) {
                beforeRead()
                operation.ensureActive()
                val read = input.read(buffer)
                if (read < 0) break
                digest.update(buffer, 0, read)
                size += read
            }
        }
        val reportedSize = target.fs.size(target.relative)
        if (target.fs.contentUri(target.relative) != uri || target.processingIdentity(uri) != before ||
            target.fs.lastModified(target.relative) != modifiedAt ||
            (reportedSize != size && (uri.scheme == "file" || reportedSize > 0L))
        ) return null
        val name = target.relative.substringAfterLast('/')
        val mime = if (uri.scheme == "content") context.contentResolver.getType(uri) else null
        val version = WorkspaceFileVersion(
            target.mount.id, target.mount.createdAt, target.display, name,
            mime?.takeIf(String::isNotBlank) ?: WorkspaceFileSniffer.guessMime(name), size, modifiedAt,
            before, digest.digest().joinToString("") { String.format(Locale.ROOT, "%02x", it) },
        )
        return ProcessingSource(version, uri)
    }

    private fun Target.processingIdentity(uri: Uri): String {
        val attributes = if (uri.scheme == "file") {
            Files.readAttributes(File(requireNotNull(uri.path)).toPath(), BasicFileAttributes::class.java)
        } else {
            null
        }
        return Hashing.sha256Hex(
            listOf(uri.toString(), attributes?.fileKey()?.toString(), attributes?.creationTime()?.toString())
                .joinToString("\n").encodeToByteArray(),
        )
    }

    /** 能力位校验。 */
    private fun checkCapability(mount: WorkspaceMount, need: MountCapability?) {
        if (need != null && need !in mount.capabilities) {
            throw WorkspaceIoException(deniedMessage(mount, need))
        }
    }

    /** 路径段校验：拒绝 `..`；按需拒绝挂载根目录本身。 */
    private fun checkPath(parsed: WorkspacePath, allowRoot: Boolean) {
        if (WorkspacePathParser.hasParentSegment(parsed.relative)) {
            throw WorkspaceIoException("路径不能包含 ..")
        }
        if (!allowRoot && parsed.isMountRoot) {
            throw WorkspaceIoException("该操作不能直接作用于挂载根目录")
        }
    }

    /** 能力不足时的提示语。 */
    private fun deniedMessage(mount: WorkspaceMount, need: MountCapability): String = when (need) {
        MountCapability.WRITE -> "「${mount.label}」是只读挂载，不能写入、删除或移动"
        MountCapability.READ -> "「${mount.label}」没有读取权限"
        MountCapability.LIST -> "「${mount.label}」不能列目录"
    }

    private fun fsFor(mount: WorkspaceMount): WorkspaceFs = when (mount.provider) {
        MountProvider.LOCAL -> {
            val root = mount.rootPath?.takeIf { it.isNotBlank() }
                ?: throw WorkspaceIoException("挂载「${mount.label}」缺少目录路径")
            LocalWorkspaceFs(File(root), localStages.takeIf { mount.canWrite })
        }
        MountProvider.SAF -> {
            val uri = mount.treeUri?.takeIf { it.isNotBlank() }
                ?: throw WorkspaceIoException("挂载「${mount.label}」缺少目录授权")
            SafWorkspaceFs(context, Uri.parse(uri), safStages.takeIf { mount.canWrite })
        }
    }

    /** 默认挂载用相对路径，其他挂载加回前缀，便于调用方原样回传。 */
    private fun displayOf(mount: WorkspaceMount, relative: String): String =
        if (mount.id == WorkspaceMount.MAIN_ID) relative else WorkspacePathParser.format(mount.id, relative)

    // ── 内部：路径锁 ──────────────────────────────────────────────────────────

    /** 在 [t] 这条路径的锁内执行 [block]。 */
    private suspend fun <T> lockedBy(t: Target, block: suspend () -> T): T = pathLocks.withLock(t.mount.id, t.relative, t.display, block)

    /**
     * 同时在两条路径的锁内执行 [block]（移动、复制这类要改两头的操作）。
     *
     * 按键排序获取，`A→B` 与 `B→A` 并发时两边都从同一个键开始，不会互等。
     */
    private suspend fun <T> lockedByBoth(first: Target, second: Target, block: suspend () -> T): T =
        lockedByPaths(first, second, block = block)

    private suspend fun <T> lockedByPaths(vararg targets: Target, block: suspend () -> T): T {
        val ordered = targets.associateBy { pathLocks.keyOf(it.mount.id, it.relative) }.toSortedMap().values.toList()
        suspend fun lockNext(index: Int): T = if (index == ordered.size) block() else {
            lockedBy(ordered[index]) { lockNext(index + 1) }
        }
        return lockNext(0)
    }

    // ── 目录与文件 ────────────────────────────────────────────────────────────

    /**
     * 列目录。
     *
     * 默认挂载的根目录额外带上其余挂载：根目录是所有入口的起点，
     * 只列一个盘的内容会让别的挂载在默认视图里隐身。
     *
     * @param relativePath 相对路径，可带挂载前缀，空串表示默认挂载根目录
     * @param scope 本会话可用的挂载集合，null 表示不限制
     */
    suspend fun listDir(relativePath: String, scope: Set<String>? = null): ListResult = withContext(Dispatchers.IO) {
        try {
            if ((relativePath.isEmpty() || relativePath == "/") &&
                scope != null && WorkspaceMount.MAIN_ID !in scope
            ) return@withContext ListResult.Success(otherMountEntries(scope))
            val t = target(relativePath, MountCapability.LIST, scope, allowRoot = true)
            val entries = t.fs.list(t.relative).map { entry ->
                WorkspaceEntry(
                    name = entry.name,
                    relativePath = displayOf(t.mount, entry.relativePath),
                    isDirectory = entry.isDirectory,
                    size = entry.size,
                    lastModified = entry.lastModified,
                    mountId = t.mount.id,
                    mountLabel = t.mount.label,
                    mountSystem = t.mount.system,
                    identity = entry.identity,
                    mountRelativePath = entry.relativePath,
                )
            }
            val atDefaultRoot = t.mount.id == WorkspaceMount.MAIN_ID && t.relative.isEmpty()
            ListResult.Success(if (atDefaultRoot) otherMountEntries(scope) + entries else entries)
        } catch (e: WorkspaceIoException) {
            ListResult.Error(e.message ?: "列目录失败")
        }
    }

    /** 根视图里的其余挂载入口：一条挂载一行，回传路径写成 `挂载标识:/` 即落在该挂载。 */
    private suspend fun otherMountEntries(scope: Set<String>?): List<WorkspaceEntry> = mountStore.mounts()
        .filter { it.id != WorkspaceMount.MAIN_ID }
        .filter { scope == null || it.id in scope }
        .map(::withCurrentGrant)
        .filter { it.canList }
        .map { mount ->
            WorkspaceEntry(
                name = mount.id,
                relativePath = WorkspacePathParser.format(mount.id, ""),
                isDirectory = true,
                size = 0L,
                lastModified = mount.lastUsedAt,
                mountId = mount.id,
                mountLabel = mount.label,
                mountSystem = mount.system,
            )
        }

    /**
     * 读之前的统一类型判定（工作区媒体修复的核心）。
     *
     * 返回 null 表示可以当文本读；非 null 是要拦下的结果。
     * 只读文件头 [WorkspaceFileSniffer.HEAD_BYTES]，**不整读文件**：工作区允许导入到
     * [MAX_IMPORT_BYTES]，为了判类型先把视频读进内存等于把一个 bug 换成另一个。
     */
    private suspend fun notTextResult(t: Target): ReadResult.NotText? {
        val head = t.fs.readHead(t.relative, WorkspaceFileSniffer.HEAD_BYTES) ?: return null
        val size = runCatching { t.fs.size(t.relative) }.getOrDefault(head.size.toLong())
        val sniffed = WorkspaceFileSniffer.sniff(head, size)
        if (sniffed.kind == WorkspaceFileKind.TEXT) return null
        val mime = sniffed.mimeType.ifBlank {
            WorkspaceFileSniffer.guessMime(t.display.substringAfterLast('/'))
        }
        return ReadResult.NotText(
            display = t.display,
            kind = sniffed.kind,
            mimeType = mime,
            sizeBytes = size,
            note = sniffed.note,
        )
    }

    /** 媒体读取需要的宿主 Context（OCR 与转写要过 ContentResolver）。 */
    internal val mediaContext: Context get() = context

    /**
     * 工作区里一个**非文本**文件的读取所需信息。
     *
     * 路径校验、能力位、会话可见范围全部沿用 [target]，不在外面再拼一次路径——
     * 「助手直接读工作区图片」不能变成第二条绕过边界的通道。
     */
    data class MediaTarget(
        val display: String,
        val kind: WorkspaceFileKind,
        val mimeType: String,
        val sizeBytes: Long,
        val uri: android.net.Uri?,
        val lastModified: Long? = null,
    )

    /**
     * 解析媒体目标。
     *
     * @return 文本文件、不存在或无权读取时返回 null，调用方按普通（文本）路径处理即可。
     */
    suspend fun resolveMedia(relativePath: String, scope: Set<String>? = null): MediaTarget? = withContext(Dispatchers.IO) {
        try {
            val t = target(relativePath, MountCapability.READ, scope, allowRoot = false)
            val notText = notTextResult(t) ?: return@withContext null
            MediaTarget(
                display = t.display,
                kind = notText.kind,
                mimeType = notText.mimeType,
                sizeBytes = notText.sizeBytes,
                uri = runCatching { t.fs.contentUri(t.relative) }.getOrNull(),
                lastModified = if (notText.kind == WorkspaceFileKind.AUDIO) t.fs.lastModified(t.relative) else null,
            )
        } catch (e: WorkspaceIoException) {
            Logger.d(TAG, "resolveMedia 读不到: ${e.message}")
            null
        }
    }

    /**
     * 读文本文件（上限 [MAX_READ_BYTES]）。
     *
     * 整份读要过路径锁：同一份文件正在被写时，读到的必须是写完之后的内容，
     * 不能是截断到一半的中间态。`workspace_edit` 的读—判—写另见 [editFile]。
     */
    suspend fun readFile(relativePath: String, scope: Set<String>? = null): ReadResult = withContext(Dispatchers.IO) {
        try {
            val t = target(relativePath, MountCapability.READ, scope, allowRoot = false)
            lockedBy(t) {
                if (!t.fs.exists(t.relative) || t.fs.isDirectory(t.relative)) {
                    return@lockedBy ReadResult.Error("文件不存在: ${t.display}")
                }
                // 类型判定先于大小判定：一张 3MB 的 PNG 不该回「文件过大」，
                // 它本来就不是给文本读接口用的。
                notTextResult(t)?.let { return@lockedBy it }
                val size = t.fs.size(t.relative)
                if (size > MAX_READ_BYTES) {
                    return@lockedBy ReadResult.Error("文件过大($size 字节),读取上限为 $MAX_READ_BYTES 字节")
                }
                ReadResult.Success(t.fs.readText(t.relative))
            }
        } catch (e: WorkspaceIoException) {
            ReadResult.Error(e.message ?: "读取失败")
        }
    }

    /** Read the prior text state for a staged workspace update without changing the target. */
    suspend fun readSnapshotForWrite(relativePath: String, scope: Set<String>? = null): WriteSnapshot = withContext(Dispatchers.IO) {
        try {
            val target = target(relativePath, MountCapability.WRITE, scope, allowRoot = false)
            lockedBy(target) {
                if (!target.fs.exists(target.relative)) return@lockedBy WriteSnapshot.Missing
                if (target.fs.isDirectory(target.relative)) {
                    return@lockedBy WriteSnapshot.Refused("目标是目录: ${target.display}")
                }
                notTextResult(target)?.let {
                    return@lockedBy WriteSnapshot.Refused("目标不是文本文件(${it.kind}): ${target.display}")
                }
                val size = target.fs.size(target.relative)
                if (size > MAX_READ_BYTES) {
                    return@lockedBy WriteSnapshot.Refused("目标过大($size 字节)，无法安全暂存")
                }
                when (val preview = textSaveCoordinator(target, MAX_READ_BYTES.toInt()).capturePreviewSnapshot(
                    target.saveResourceId(), target.display, ownerAssistantId = null, sourceDevice = "local",
                )) {
                    is PreviewSnapshotResult.Captured -> preview.contentBytes?.let {
                        WriteSnapshot.Existing(it.toString(Charsets.UTF_8), preview.snapshot)
                    } ?: WriteSnapshot.Missing
                    is PreviewSnapshotResult.PermissionRevoked -> WriteSnapshot.Refused(preview.reason)
                    is PreviewSnapshotResult.Unknown -> WriteSnapshot.Refused(preview.reason)
                }
            }
        } catch (e: WorkspaceIoException) {
            WriteSnapshot.Refused(e.message ?: "无法读取写入基线")
        }
    }

    /** 读文本文件；大文件按字符区间分页。 */
    suspend fun readFilePage(
        relativePath: String,
        offsetChars: Int? = null,
        lengthChars: Int? = null,
        scope: Set<String>? = null,
    ): ReadResult = withContext(Dispatchers.IO) {
        try {
            val t = target(relativePath, MountCapability.READ, scope, allowRoot = false)
            lockedBy(t) {
                if (!t.fs.exists(t.relative) || t.fs.isDirectory(t.relative)) {
                    return@lockedBy ReadResult.Error("文件不存在: ${t.display}")
                }
                notTextResult(t)?.let { notText ->
                    val access = scope?.let { bindingStore.scopedFileAccess(it) } ?: return@lockedBy notText
                    val uri = t.fs.contentUri(t.relative) ?: return@lockedBy notText
                    val sessionId = access.sessionId ?: return@lockedBy notText
                    val owner = historyOwner(sessionId) ?: return@lockedBy notText
                    val text = WorkspaceAuthorizedDocument.text(context, uri, access.file, sessionId, owner.assistantId) {
                        historyOwner(sessionId, owner.assistantId) == owner &&
                            bindingStore.scopedFileAccess(scope)?.let {
                                it.id == access.id && it.file == access.file &&
                                    it.stateAt(System.currentTimeMillis()) == WorkspaceFileAccessState.ACTIVE
                            } == true
                    } ?: return@lockedBy notText
                    target(relativePath, MountCapability.READ, scope, allowRoot = false)
                    val operation = currentCoroutineContext()
                    val page = text.reader().use { reader ->
                        io.zer0.muse.tools.ToolTextFilePager.readTextPage(
                            reader, offsetChars ?: 0, lengthChars ?: io.zer0.muse.tools.TOOL_OUTPUT_READ_PAGE_CHARS,
                        ) { operation.ensureActive() }
                    }
                    return@lockedBy ReadResult.Success(page.content, page.offsetChars, text.length, access.file.sha256, page.nextOffsetChars)
                }
                val size = t.fs.size(t.relative)
                val modifiedAt = t.fs.lastModified(t.relative)
                val page = t.fs.readTextRange(
                    relative = t.relative,
                    offsetChars = offsetChars ?: 0,
                    lengthChars = lengthChars ?: io.zer0.muse.tools.TOOL_OUTPUT_READ_PAGE_CHARS,
                )
                val current = target(relativePath, MountCapability.READ, scope, allowRoot = false)
                if (current.mount.id != t.mount.id || current.mount.rootPath != t.mount.rootPath ||
                    current.mount.treeUri != t.mount.treeUri || current.relative != t.relative ||
                    !current.fs.exists(current.relative) || current.fs.isDirectory(current.relative) ||
                    current.fs.size(current.relative) != size || current.fs.lastModified(current.relative) != modifiedAt
                ) {
                    return@lockedBy ReadResult.Error("文件已更改，请从头读取")
                }
                ReadResult.Success(
                    content = page.content,
                    offsetChars = page.offsetChars,
                    totalChars = if (page.nextOffsetChars == null) page.offsetChars + page.content.length else -1,
                    revision = "$size:$modifiedAt",
                    nextOffsetChars = page.nextOffsetChars,
                )
            }
        } catch (e: WorkspaceIoException) {
            ReadResult.Error(e.message ?: "读取失败")
        }
    }

    internal suspend fun readTextSnapshot(relativePath: String, maxChars: Int, scope: Set<String>?): String? = withContext(Dispatchers.IO) {
        require(maxChars in 1..(MAX_READ_BYTES / 4).toInt())
        try {
            val target = target(relativePath, MountCapability.READ, scope, allowRoot = false)
            lockedBy(target) {
                if (notTextResult(target) != null) return@lockedBy null
                val maxBytes = maxChars * 4
                val bytes = target.fs.readHead(target.relative, maxBytes + 1) ?: return@lockedBy null
                if (bytes.size > maxBytes) return@lockedBy null
                Charsets.UTF_8.newDecoder().decode(java.nio.ByteBuffer.wrap(bytes)).toString()
                    .takeIf { it.length <= maxChars }
            }
        } catch (error: WorkspaceIoException) {
            io.zer0.common.Logger.w("WorkspaceManager", "Unable to read text snapshot: ${error.javaClass.simpleName}")
            null
        } catch (error: java.nio.charset.CharacterCodingException) {
            io.zer0.common.Logger.w("WorkspaceManager", "Snapshot contains invalid UTF-8: ${error.javaClass.simpleName}")
            null
        }
    }

    /** 只读确认工作区里已有该相对路径，供附件复用受控副本时避免重复复制。 */
    suspend fun resolveExisting(relativePath: String, scope: Set<String>? = null): String? = withContext(Dispatchers.IO) {
        runCatching {
            val t = target(relativePath, MountCapability.READ, scope, allowRoot = false)
            t.relative.takeIf { t.fs.exists(it) }
        }.getOrNull()
    }

    /** 读原始字节（文档预览等二进制场景）。 */
    suspend fun readBytes(relativePath: String, scope: Set<String>? = null): ByteArray? = withContext(Dispatchers.IO) {
        runCatching {
            val t = target(relativePath, MountCapability.READ, scope, allowRoot = false)
            lockedBy(t) {
                val bytes = t.fs.readBytes(t.relative)
                if (scope?.any { it.startsWith(WorkspaceFileAccess.SCOPE_PREFIX) } == true) {
                    val active = bindingStore.scopedFileAccess(scope)
                    checkNotNull(active)
                    if (bytes == null || Hashing.sha256Hex(bytes) != active.file.sha256) {
                        throw WorkspaceIoException(context.getString(io.zer0.muse.R.string.ui107_workspace_unavailable))
                    }
                    target(relativePath, MountCapability.READ, scope, allowRoot = false)
                }
                bytes
            }
        }.getOrNull()
    }

    internal suspend fun readPdfPreview(entry: WorkspaceEntry): kotlin.Result<ByteArray> = withContext(Dispatchers.IO) {
        try {
            val file = target(selectedEntryPath(entry), MountCapability.READ, null, allowRoot = false)
            val bytes = lockedBy(file) { file.fs.readPreview(file.relative, PDF_PREVIEW_MAX_BYTES, entry.identity) }
            if (bytes.isEmpty()) throw WorkspaceIoException("PDF 文件为空")
            kotlin.Result.success(bytes)
        } catch (error: WorkspaceIoException) {
            kotlin.Result.failure(error)
        } catch (error: SecurityException) {
            kotlin.Result.failure(WorkspaceIoException("文件读取权限已失效，请重新授权", error))
        }
    }

    internal suspend fun readPreviewBytes(relativePath: String, maxBytes: Int, scope: Set<String>? = null): ByteArray? = withContext(Dispatchers.IO) {
        try {
            val file = target(relativePath, MountCapability.READ, scope, allowRoot = false)
            lockedBy(file) {
                file.fs.readHead(file.relative, maxBytes + 1)?.takeIf { it.size <= maxBytes }
            }
        } catch (error: WorkspaceIoException) {
            Logger.w(TAG, "无法读取文件预览", error)
            null
        }
    }

    internal suspend fun generatedFileState(relativePath: String, sessionId: String): GeneratedFileState = withContext(Dispatchers.IO) {
        try {
            val file = target(relativePath, MountCapability.WRITE, sessionMountIds(sessionId), allowRoot = false)
            lockedBy(file) {
                if (!file.fs.exists(file.relative)) return@lockedBy GeneratedFileState.Missing(file.display)
                checkCapability(file.mount, MountCapability.READ)
                val bytes = readGeneratedFileBytes(file)
                if (bytes == null) GeneratedFileState.Unavailable
                else GeneratedFileState.Existing(io.zer0.common.Hashing.sha256Hex(bytes))
            }
        } catch (error: WorkspaceIoException) {
            Logger.w(TAG, "Unable to inspect generated file target: ${error.javaClass.simpleName}")
            GeneratedFileState.Unavailable
        }
    }

    internal suspend fun readGeneratedFile(relativePath: String, scope: Set<String>?): ByteArray? = withContext(Dispatchers.IO) {
        try {
            val file = target(relativePath, MountCapability.READ, scope, allowRoot = false)
            lockedBy(file) { readGeneratedFileBytes(file) }
        } catch (error: WorkspaceIoException) {
            Logger.w(TAG, "Unable to read reviewed generated file: ${error.javaClass.simpleName}")
            null
        }
    }

    private suspend fun readGeneratedFileBytes(file: Target): ByteArray? {
        val size = file.fs.size(file.relative)
        if (size !in 1L..MAX_WRITE_BYTES) return null
        return file.fs.readHead(file.relative, size.toInt() + 1)?.takeIf { it.size.toLong() == size }
    }

    internal sealed interface GeneratedFileState {
        data class Missing(val path: String) : GeneratedFileState
        data class Existing(val sha256: String) : GeneratedFileState
        data object Unavailable : GeneratedFileState
    }

    /** 同一路径的检查和写入串行，已有目标保留原件。 */
    internal suspend fun createGeneratedFile(
        relativePath: String,
        bytes: ByteArray,
        sessionId: String,
        readbackSha256: String? = null,
        expectedRestoreGeneration: Long? = null,
        beforeWrite: (suspend () -> Boolean)? = null,
    ): GeneratedFileResult = withContext(Dispatchers.IO) {
        if (bytes.isEmpty() || bytes.size.toLong() > MAX_WRITE_BYTES) {
            return@withContext GeneratedFileResult.Failed("产物为空或超过工作区写入上限")
        }
        if (readbackSha256 == null) {
            createGeneratedFileLocked(relativePath, bytes, sessionId, null, null, beforeWrite)
        } else {
            mountMutationLock.withLock {
                createGeneratedFileLocked(relativePath, bytes, sessionId, readbackSha256, expectedRestoreGeneration, beforeWrite)
            }
        }
    }

    private suspend fun createGeneratedFileLocked(
        relativePath: String,
        bytes: ByteArray,
        sessionId: String,
        readbackSha256: String?,
        expectedRestoreGeneration: Long?,
        beforeWrite: (suspend () -> Boolean)?,
    ): GeneratedFileResult = try {
        val scope = sessionMountIds(sessionId)
        val file = target(relativePath, MountCapability.WRITE, scope, allowRoot = false)
        if (readbackSha256 != null) checkCapability(file.mount, MountCapability.READ)
        lockedBy(file) {
            if (file.fs.exists(file.relative)) return@lockedBy GeneratedFileResult.Failed("目标已存在")
            if (beforeWrite?.invoke() == false || expectedRestoreGeneration != null &&
                (ProcessWriteGate.restoring || ProcessWriteGate.generation != expectedRestoreGeneration)
            ) {
                return@lockedBy GeneratedFileResult.Failed("工作区状态已变更")
            }
            bytes.inputStream().use {
                file.fs.writeStream(file.relative, it, MAX_WRITE_BYTES, replaceExisting = false)
            }
            if (readbackSha256 != null) {
                val actualHash = readGeneratedFileBytes(file)?.let(io.zer0.common.Hashing::sha256Hex)
                if (actualHash != readbackSha256) return@lockedBy GeneratedFileResult.Failed("产物回读不一致")
            }
            GeneratedFileResult.Created(file.display)
        }
    } catch (error: WorkspaceIoException) {
        GeneratedFileResult.Failed(error.message ?: "无法写入工作区产物")
    }

    internal sealed interface GeneratedFileResult {
        data class Created(val path: String) : GeneratedFileResult
        data class Failed(val reason: String) : GeneratedFileResult
    }

    suspend fun writeFile(relativePath: String, content: String, scope: Set<String>? = null): OpResult = withContext(Dispatchers.IO) {
        if (content.toByteArray(Charsets.UTF_8).size.toLong() > MAX_WRITE_BYTES) {
            return@withContext OpResult.Error("内容过大,写入上限为 $MAX_WRITE_BYTES 字节")
        }
        try {
            val t = target(relativePath, MountCapability.WRITE, scope, allowRoot = false)
            lockedBy(t) { t.fs.writeText(t.relative, content, append = false) }
            OpResult.Success
        } catch (e: WorkspaceIoException) {
            OpResult.Error(e.message ?: "写入失败")
        }
    }

    internal suspend fun writeExistingToolText(
        path: String, content: String, append: Boolean, scope: Set<String>?, sessionId: String?,
    ): OpResult {
        val owner = historyOwner(sessionId)
        val liveScope = if (sessionId == null) scope else sessionMountIds(sessionId)
        val readable = owner != null && try {
            target(path, MountCapability.WRITE, liveScope, allowRoot = false).mount.canRead
        } catch (_: WorkspaceIoException) {
            false
        }
        val recorded = if (!readable) null else withConfirmedTextTarget<OpResult?>(
            path, scope, sessionId, { OpResult.Error(it) },
        ) { target ->
            if (target.fs !is LocalWorkspaceFs || !target.fs.exists(target.relative) ||
                target.fs.isDirectory(target.relative) || target.fs.size(target.relative) > MAX_WORKSPACE_HISTORY_TEXT ||
                notTextResult(target) != null
            ) return@withConfirmedTextTarget null
            val coordinator = textSaveCoordinator(target, MAX_WORKSPACE_HISTORY_TEXT)
            val current = when (val probe = coordinator.capturePreviewSnapshot(
                target.saveResourceId(), target.display, owner.assistantId, "local",
            )) {
                is PreviewSnapshotResult.Captured -> probe
                is PreviewSnapshotResult.PermissionRevoked -> return@withConfirmedTextTarget OpResult.Error(probe.reason)
                is PreviewSnapshotResult.Unknown -> return@withConfirmedTextTarget OpResult.Error(probe.reason)
            }
            val bytes = current.contentBytes ?: return@withConfirmedTextTarget OpResult.Error("文件已变化，请重新读取")
            val original = try {
                Charsets.UTF_8.newDecoder().decode(java.nio.ByteBuffer.wrap(bytes)).toString()
            } catch (_: java.nio.charset.CharacterCodingException) {
                return@withConfirmedTextTarget null
            }
            val updated = if (append) original + content else content
            if (updated == original) return@withConfirmedTextTarget OpResult.Success
            if (updated.toByteArray(Charsets.UTF_8).size > MAX_WORKSPACE_HISTORY_TEXT) return@withConfirmedTextTarget null
            val authorizedOwner = historyOwner(sessionId, owner.assistantId)
                ?: return@withConfirmedTextTarget OpResult.Error("所属会话已变化")
            when (val outcome = saveConfirmedText(target, coordinator, current.snapshot, updated, authorizedOwner)) {
                is SaveCommitOutcome.Saved -> OpResult.Success
                is SaveCommitOutcome.Conflict -> OpResult.Error("文件已变化，请重新读取")
                is SaveCommitOutcome.Cancelled -> OpResult.Error(outcome.reason)
                is SaveCommitOutcome.PermissionRevoked -> OpResult.Error(outcome.reason)
                is SaveCommitOutcome.Refused -> OpResult.Error(outcome.reason)
                is SaveCommitOutcome.UnknownStatus -> OpResult.Error(outcome.reason)
            }
        }
        return recorded ?: if (append) appendFile(path, content, liveScope) else writeFile(path, content, liveScope)
    }

    suspend fun writeFileIfSnapshot(
        relativePath: String, expected: WriteSnapshot, content: String, scope: Set<String>? = null, sessionId: String? = null,
    ): OpResult {
        if (expected is WriteSnapshot.Refused) return OpResult.Error(expected.reason)
        val outcome = withConfirmedTextTarget(relativePath, scope, sessionId, ::saveTargetFailure) { target ->
            val resourceId = target.saveResourceId()
            val coordinator = textSaveCoordinator(target, MAX_WRITE_BYTES.toInt())
            val baseline = when (expected) {
                is WriteSnapshot.Existing -> expected.version ?: when (
                    val current = coordinator.capturePreviewSnapshot(resourceId, target.display, null, "local")
                ) {
                    is PreviewSnapshotResult.Captured -> {
                        val bytes = expected.content.toByteArray(Charsets.UTF_8)
                        current.snapshot.copy(
                            contentSha256 = computeWorkspaceSha256Hex(bytes), sizeBytes = bytes.size.toLong(), exists = true,
                        )
                    }
                    is PreviewSnapshotResult.PermissionRevoked -> return@withConfirmedTextTarget SaveCommitOutcome.PermissionRevoked(current.reason)
                    is PreviewSnapshotResult.Unknown -> return@withConfirmedTextTarget SaveCommitOutcome.UnknownStatus(current.reason)
                }
                WriteSnapshot.Missing -> WorkspaceFileSnapshot.missing(resourceId, target.display, null, "local")
                is WriteSnapshot.Refused -> return@withConfirmedTextTarget SaveCommitOutcome.Refused(expected.reason)
            }
            saveConfirmedText(target, coordinator, baseline, content, historyOwner(sessionId, baseline.ownerAssistantId))
        }
        return when (outcome) {
            is SaveCommitOutcome.Saved -> OpResult.Success
            is SaveCommitOutcome.Conflict -> OpResult.Error("文件已变化，候选未写入")
            is SaveCommitOutcome.UnknownStatus -> OpResult.Error("保存状态待核对，请查看当前文件")
            is SaveCommitOutcome.PermissionRevoked -> OpResult.Error(outcome.reason)
            is SaveCommitOutcome.Refused -> OpResult.Error(outcome.reason)
            is SaveCommitOutcome.Cancelled -> OpResult.Error(outcome.reason)
        }
    }

    suspend fun previewTextSave(relativePath: String, sessionId: String?, ownerAssistantId: String?): PreviewSnapshotResult =
        withConfirmedTextTarget(relativePath, null, sessionId, { PreviewSnapshotResult.PermissionRevoked(it) }) { target ->
            if (target.fs.exists(target.relative) && notTextResult(target) != null) {
                return@withConfirmedTextTarget PreviewSnapshotResult.Unknown("目标不是文本文件")
            }
            textSaveCoordinator(target, MAX_READ_BYTES.toInt()).capturePreviewSnapshot(
                target.saveResourceId(), target.display, ownerAssistantId, "local",
            )
        }

    suspend fun confirmTextSave(expected: WorkspaceFileSnapshot, content: String, sessionId: String?): SaveCommitOutcome =
        withConfirmedTextTarget(expected.path, null, sessionId, ::saveTargetFailure) { target ->
            saveConfirmedText(
                target, textSaveCoordinator(target, MAX_WRITE_BYTES.toInt()), expected, content,
                historyOwner(sessionId, expected.ownerAssistantId),
            )
        }

    suspend fun saveTextConflictCopy(
        expected: WorkspaceFileSnapshot, copyPath: String, content: String, sessionId: String?,
        stillCurrent: () -> Boolean = { true },
    ): SaveCommitOutcome = saveTextConflictCopyChecked(expected, copyPath, content, sessionId, null, stillCurrent)

    private suspend fun saveTextConflictCopyChecked(
        expected: WorkspaceFileSnapshot, copyPath: String, content: String, sessionId: String?,
        historyRoot: String?, stillCurrent: () -> Boolean,
    ): SaveCommitOutcome = withConfirmedTextTarget(copyPath, null, sessionId, ::saveTargetFailure) { target ->
        if (target.saveResourceId() != expected.resourceId || target.display == expected.path ||
            target.display.substringBeforeLast('/', "") != expected.path.substringBeforeLast('/', "")
        ) {
            return@withConfirmedTextTarget SaveCommitOutcome.Refused("请选择原目录中的新文件名")
        }
        val bytes = content.toByteArray(Charsets.UTF_8)
        if (bytes.size.toLong() > MAX_WRITE_BYTES) return@withConfirmedTextTarget SaveCommitOutcome.Refused("文件超过保存上限")
        val source = this@WorkspaceManager.target(expected.path, MountCapability.WRITE, sessionMountIds(sessionId), allowRoot = false)
        checkCapability(source.mount, MountCapability.READ)
        if (source.saveResourceId() != expected.resourceId || source.display != expected.path) {
            return@withConfirmedTextTarget SaveCommitOutcome.PermissionRevoked("文件位置已变化")
        }
        val original = textSaveCoordinator(source, MAX_WRITE_BYTES.toInt())
        val recheck: () -> Unit = {
            if (!stillCurrent() || (historyRoot != null && source.historyRootIdentity() != historyRoot)) {
                throw WorkspaceSaveRefused("当前工作区或任务已变化")
            }
            val latest = original.capturePreviewSnapshot(source.saveResourceId(), source.display, expected.ownerAssistantId, "local")
            when (latest) {
                is PreviewSnapshotResult.Captured -> if (!expected.matchesExpectedState(latest.snapshot)) {
                    throw WorkspaceSaveRefused("文件已变化")
                }
                is PreviewSnapshotResult.PermissionRevoked -> throw SecurityException(latest.reason)
                is PreviewSnapshotResult.Unknown -> throw WorkspaceSaveRefused("无法核对当前文件")
            }
            if (!stillCurrent()) throw WorkspaceSaveRefused("当前任务已变化")
        }
        textSaveCoordinator(target, MAX_WRITE_BYTES.toInt(), beforePublication = recheck).saveConflictCopy(
            target.saveResourceId(), target.display, bytes, expected.ownerAssistantId, "local",
        )
    }

    suspend fun checkUnknownTextSave(expected: WorkspaceFileSnapshot, content: String, sessionId: String?): PostUnknownCheckResult =
        withConfirmedTextTarget(expected.path, null, sessionId, { PostUnknownCheckResult.PermissionRevoked(it) }) { target ->
            if (target.saveResourceId() != expected.resourceId || target.display != expected.path) {
                return@withConfirmedTextTarget PostUnknownCheckResult.PermissionRevoked("文件位置已变化")
            }
            textSaveCoordinator(target, MAX_WRITE_BYTES.toInt()).checkOnlyAfterUnknown(
                expected, content.toByteArray(Charsets.UTF_8),
            )
        }

    private suspend fun <T> withConfirmedTextTarget(
        relativePath: String,
        scope: Set<String>?,
        sessionId: String?,
        onUnavailable: (String) -> T,
        readOnly: Boolean = false,
        block: suspend (Target) -> T,
    ): T = withContext(Dispatchers.IO) {
        mountMutationLock.withLock {
            try {
                val currentScope = if (sessionId == null) scope else sessionMountIds(sessionId)
                val capability = if (readOnly) MountCapability.READ else MountCapability.WRITE
                val target = target(relativePath, capability, currentScope, allowRoot = false)
                checkCapability(target.mount, MountCapability.READ)
                lockedBy(target) { block(target) }
            } catch (error: WorkspaceIoException) {
                onUnavailable(error.message ?: "无法访问文件")
            }
        }
    }

    private fun saveTargetFailure(reason: String): SaveCommitOutcome = SaveCommitOutcome.PermissionRevoked(reason)

    private fun Target.saveResourceId(): String = Hashing.sha256Hex(
        listOf(mount.id, mount.createdAt, mount.provider, mount.rootPath, mount.treeUri).joinToString("\n").encodeToByteArray(),
    )

    private suspend fun textSaveCoordinator(
        target: Target, limit: Int, readOnly: Boolean = false, beforePublication: () -> Unit = {},
    ): WorkspaceSaveConflictCoordinator {
        val operation = currentCoroutineContext()
        val generation = ProcessWriteGate.generation
        val fs = target.fs
        val missing = WorkspaceFileSnapshot.missing(target.saveResourceId(), target.display, null, "local")
        return WorkspaceSaveConflictCoordinator(
            WorkspaceTextSaveStorage(
                target = missing,
                read = {
                    when (fs) {
                        is LocalWorkspaceFs -> fs.readConfirmedText(target.relative, limit, operation::ensureActive)
                        is SafWorkspaceFs -> fs.readConfirmedText(target.relative, limit, operation::ensureActive)
                        else -> throw WorkspaceSaveRefused("此位置暂不支持安全保存")
                    }
                },
                write = { bytes, replaceExisting, beforePublish ->
                    check(!readOnly)
                    val guardedPublication = {
                        beforePublication()
                        beforePublish()
                    }
                    when (fs) {
                        is LocalWorkspaceFs -> fs.writeConfirmedText(target.relative, bytes, replaceExisting, operation::ensureActive, guardedPublication)
                        is SafWorkspaceFs -> fs.writeConfirmedText(target.relative, bytes, replaceExisting, operation::ensureActive, guardedPublication)
                        else -> throw WorkspaceSaveRefused("此位置暂不支持安全保存")
                    }
                },
                checkPermission = {
                    operation.ensureActive()
                    val mount = withCurrentGrant(target.mount)
                    if (!mount.canRead || (!readOnly && !mount.canWrite) || ProcessWriteGate.restoring ||
                        ProcessWriteGate.generation != generation
                    ) {
                        throw SecurityException("文件访问权限已失效")
                    }
                },
            ),
        )
    }

    private fun saveConfirmedText(
        target: Target,
        coordinator: WorkspaceSaveConflictCoordinator,
        expected: WorkspaceFileSnapshot,
        content: String,
        owner: WorkspaceHistoryOwner? = null,
        restoredFrom: String? = null,
    ): SaveCommitOutcome {
        if (target.saveResourceId() != expected.resourceId || target.display != expected.path) {
            return SaveCommitOutcome.PermissionRevoked("文件位置已变化")
        }
        val bytes = content.toByteArray(Charsets.UTF_8)
        if (bytes.size.toLong() > MAX_WRITE_BYTES) return SaveCommitOutcome.Refused("文件超过保存上限")
        val rootIdentity = owner?.let { target.historyRootIdentity() }
        return coordinator.commitSave(
            expected.copy(ownerAssistantId = owner?.assistantId ?: expected.ownerAssistantId),
            bytes, restoredFromRevisionId = restoredFrom,
            onVerified = if (owner == null || rootIdentity == null) null else { revision, snapshot ->
                if (target.historyRootIdentity() == rootIdentity) textHistory.record(revision, snapshot, owner, rootIdentity)
            },
        )
    }

    private suspend fun historyOwner(sessionId: String?, assistantId: String? = null): WorkspaceHistoryOwner? {
        if (sessionId.isNullOrBlank()) return null
        val session = try {
            historySessions?.getSessionById(sessionId)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            Logger.w("WorkspaceFileHistory", "无法核对文件版本所属会话", error)
            null
        } ?: return null
        if (session.deletedAt != null || session.archived || (assistantId != null && assistantId != session.assistantId)) return null
        return WorkspaceHistoryOwner(sessionId, session.assistantId, session.createdAt)
    }

    private fun Target.historyRootIdentity(): String? {
        if (fs !is LocalWorkspaceFs || ProcessWriteGate.restoring || WorkspaceLocation.pendingChange(context) != null) return null
        return try {
            val root = mount.rootPath?.let { File(it).canonicalFile.toPath() } ?: return null
            val privateRoot = context.filesDir.canonicalFile.toPath().parent
            if ((privateRoot == null || !root.startsWith(privateRoot)) && !WorkspaceLocation.hasBroadStorageAccess(context)) return null
            val attrs = Files.readAttributes(root, BasicFileAttributes::class.java, java.nio.file.LinkOption.NOFOLLOW_LINKS)
            if (!attrs.isDirectory) return null
            Hashing.sha256Hex(listOf(root, attrs.fileKey(), attrs.creationTime()).joinToString("\n").encodeToByteArray())
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            Logger.w("WorkspaceFileHistory", "无法核对文件版本所属目录", error)
            null
        }
    }

    private suspend fun canReadHistory(target: Target, owner: WorkspaceHistoryOwner): Boolean {
        if (historyOwner(owner.sessionId, owner.assistantId) != owner) return false
        val scope = sessionMountIds(owner.sessionId)
        // 文件级临时读授权仅限当前文件内容，不扩展到历史。
        return scope == null || target.mount.id in scope
    }

    internal suspend fun workspaceTextHistory(path: String): List<WorkspaceTextRevision> = withContext(Dispatchers.IO) {
        if (ProcessWriteGate.restoring) return@withContext emptyList()
        val current = try {
            target(path, MountCapability.READ, null, allowRoot = false)
        } catch (_: WorkspaceIoException) {
            return@withContext emptyList()
        }
        val workspace = current.historyRootIdentity() ?: return@withContext emptyList()
        textHistory.list(current.saveResourceId(), current.display, workspace).filter { canReadHistory(current, it.owner) }
    }

    internal suspend fun missingTextHistoryEntry(path: String): WorkspaceEntry? = withContext(Dispatchers.IO) {
        val row = workspaceTextHistory(path).firstOrNull() ?: return@withContext null
        val current = try {
            target(row.written.path, MountCapability.READ, sessionMountIds(row.owner.sessionId), allowRoot = false)
        } catch (_: WorkspaceIoException) {
            return@withContext null
        }
        if (current.saveResourceId() != row.written.resourceId || current.historyRootIdentity() != row.rootIdentity ||
            current.fs.exists(current.relative)
        ) return@withContext null
        WorkspaceEntry(
            name = current.relative.substringAfterLast('/'), relativePath = current.display,
            isDirectory = false, size = 0, lastModified = row.atEpochMs, mountId = current.mount.id,
            mountLabel = current.mount.label, mountRelativePath = current.relative,
        )
    }

    private suspend fun <T> withHistoryRevision(
        path: String, revisionId: String, unavailable: T, readOnly: Boolean = false,
        block: suspend (Target, WorkspaceTextRevision, WorkspaceTextRevision) -> T,
    ): T = withContext(Dispatchers.IO) {
        val recorded = textHistory.find(revisionId, path) ?: return@withContext unavailable
        withConfirmedTextTarget(path, null, recorded.owner.sessionId, { unavailable }, readOnly = readOnly) { target ->
            val workspace = target.historyRootIdentity() ?: return@withConfirmedTextTarget unavailable
            val entries = textHistory.list(target.saveResourceId(), target.display, workspace)
            val revision = entries.firstOrNull { it.id == revisionId } ?: return@withConfirmedTextTarget unavailable
            if (target.fs !is LocalWorkspaceFs || revision.owner != recorded.owner ||
                !canReadHistory(target, revision.owner)
            ) {
                return@withConfirmedTextTarget unavailable
            }
            block(target, revision, entries.first())
        }
    }

    internal suspend fun previewTextHistory(
        path: String, revisionId: String, point: WorkspaceHistoryPoint,
    ): WorkspaceHistoryPreview? = withHistoryRevision<WorkspaceHistoryPreview?>(
        path, revisionId, null, readOnly = true,
    ) { target, revision, head ->
        val current = textSaveCoordinator(target, MAX_WORKSPACE_HISTORY_TEXT, readOnly = true).capturePreviewSnapshot(
            target.saveResourceId(), target.display, revision.owner.assistantId, "local",
        )
        previewHistoryPoint(revision, head, point, current, writable = target.mount.canWrite)
    }

    internal suspend fun restoreTextHistory(
        preview: WorkspaceHistoryPreview, stillCurrent: () -> Boolean,
    ): SaveCommitOutcome = withHistoryRevision<SaveCommitOutcome>(
        preview.path, preview.revisionId, SaveCommitOutcome.PermissionRevoked(),
    ) { target, revision, head ->
        if (!stillCurrent()) return@withHistoryRevision SaveCommitOutcome.Cancelled()
        val expected = preview.expected ?: return@withHistoryRevision SaveCommitOutcome.Refused("请先核对当前文件")
        val desired = revision.content(preview.point) ?: return@withHistoryRevision SaveCommitOutcome.Refused("没有可恢复的内容")
        val coordinator = textSaveCoordinator(target, MAX_WORKSPACE_HISTORY_TEXT) {
            if (!stillCurrent() || target.historyRootIdentity() != revision.rootIdentity) {
                throw WorkspaceSaveRefused("当前预览或工作区已变化")
            }
        }
        val current = coordinator.capturePreviewSnapshot(target.saveResourceId(), target.display, revision.owner.assistantId, "local")
        val fresh = previewHistoryPoint(revision, head, preview.point, current)
        if (fresh == null || !preview.matchesCurrent(fresh) || !fresh.canRestore) {
            return@withHistoryRevision SaveCommitOutcome.Refused("文件已变化，请重新对比", canSaveCopy = true)
        }
        saveConfirmedText(target, coordinator, expected, desired, revision.owner, revision.id)
    }

    internal suspend fun saveTextHistoryCopy(
        preview: WorkspaceHistoryPreview, stillCurrent: () -> Boolean,
    ): SaveCommitOutcome = withContext(Dispatchers.IO) {
        val fresh = previewTextHistory(preview.path, preview.revisionId, preview.point)
            ?: return@withContext SaveCommitOutcome.PermissionRevoked()
        if (!fresh.canSaveCopy || !preview.matchesCurrent(fresh) || !stillCurrent()) {
            return@withContext SaveCommitOutcome.Refused("文件已变化，请重新对比", canSaveCopy = true)
        }
        val revision = textHistory.find(preview.revisionId, preview.path)
            ?: return@withContext SaveCommitOutcome.Refused("找不到此版本")
        val desired = revision.content(preview.point) ?: return@withContext SaveCommitOutcome.Refused("没有可恢复的内容")
        val expected = fresh.expected ?: return@withContext SaveCommitOutcome.Refused("请先核对当前文件")
        if (historyOwner(revision.owner.sessionId, revision.owner.assistantId) != revision.owner) {
            return@withContext SaveCommitOutcome.PermissionRevoked()
        }
        saveTextConflictCopyChecked(expected, historyCopyPath(preview), desired, revision.owner.sessionId, revision.rootIdentity) {
            stillCurrent() && textHistory.find(preview.revisionId, preview.path) == revision
        }
    }

    internal suspend fun checkTextHistoryResult(preview: WorkspaceHistoryPreview, copy: Boolean): PostUnknownCheckResult =
        withContext(Dispatchers.IO) {
            val checked = withHistoryRevision<PostUnknownCheckResult?>(
                preview.path, preview.revisionId, null, readOnly = true,
            ) { target, revision, _ ->
                val desired = revision.content(preview.point) ?: return@withHistoryRevision null
                val baseline = preview.expected ?: return@withHistoryRevision null
                if (baseline.resourceId != target.saveResourceId()) return@withHistoryRevision null
                if (copy) {
                    val path = historyCopyPath(preview)
                    val scope = sessionMountIds(revision.owner.sessionId)
                    val destination = this@WorkspaceManager.target(path, MountCapability.READ, scope, allowRoot = false)
                    if (destination.saveResourceId() != baseline.resourceId ||
                        destination.historyRootIdentity() != revision.rootIdentity
                    ) return@withHistoryRevision null
                    val missing = WorkspaceFileSnapshot.missing(
                        baseline.resourceId, destination.display, revision.owner.assistantId, "local",
                    )
                    textSaveCoordinator(destination, MAX_WORKSPACE_HISTORY_TEXT, readOnly = true).checkOnlyAfterUnknown(
                        missing, desired.toByteArray(Charsets.UTF_8),
                    )
                } else {
                    textSaveCoordinator(target, MAX_WORKSPACE_HISTORY_TEXT, readOnly = true).checkOnlyAfterUnknown(
                        baseline, desired.toByteArray(Charsets.UTF_8),
                    )
                }
            }
            checked ?: PostUnknownCheckResult.PermissionRevoked("无法访问此版本")
        }

    private fun historyCopyPath(preview: WorkspaceHistoryPreview): String {
        val directory = preview.path.substringBeforeLast('/', "")
        val name = preview.path.substringAfterLast('/')
        val stem = name.substringBeforeLast('.', name).take(48)
        val extension = name.substringAfterLast('.', "").take(16)
        val id = preview.revisionId.take(8)
        val point = preview.point.name.lowercase(Locale.ROOT)
        val copy = "$stem-recovered-$id-$point" + if (extension.isNotEmpty()) ".$extension" else ""
        return if (directory.isEmpty()) copy else "$directory/$copy"
    }

    internal suspend fun clearTextHistory(path: String): Boolean = withContext(Dispatchers.IO) {
        mountMutationLock.withLock {
            val target = try {
                target(path, MountCapability.READ, null, allowRoot = false)
            } catch (_: WorkspaceIoException) {
                return@withLock false
            }
            lockedBy(target) {
                val workspace = target.historyRootIdentity() ?: return@lockedBy false
                val resourceId = target.saveResourceId()
                val owners = textHistory.list(resourceId, target.display, workspace).map { it.owner }.distinct()
                    .filter { canReadHistory(target, it) }.toSet()
                owners.isNotEmpty() && textHistory.clear(resourceId, target.display, owners, workspace)
            }
        }
    }

    internal suspend fun editFileForSession(
        relativePath: String, scope: Set<String>?, sessionId: String?, decide: (String) -> EditDecision,
    ): EditResult {
        if (sessionId.isNullOrBlank()) return editFile(relativePath, scope, decide)
        val edited = withConfirmedTextTarget<EditResult?>(
            relativePath, scope, sessionId, { EditResult.Failed(it) },
        ) { target ->
            if (target.fs !is LocalWorkspaceFs) return@withConfirmedTextTarget null
            if (notTextResult(target) != null) return@withConfirmedTextTarget EditResult.Failed("只能编辑文本文件")
            val baseline = when (val probe = textSaveCoordinator(target, MAX_READ_BYTES.toInt()).capturePreviewSnapshot(
                target.saveResourceId(), target.display, null, "local",
            )) {
                is PreviewSnapshotResult.Captured -> probe
                is PreviewSnapshotResult.PermissionRevoked -> return@withConfirmedTextTarget EditResult.Failed(probe.reason)
                is PreviewSnapshotResult.Unknown -> return@withConfirmedTextTarget EditResult.Failed(probe.reason)
            }
            val bytes = baseline.contentBytes ?: return@withConfirmedTextTarget EditResult.Failed("文件不存在")
            val original = try {
                Charsets.UTF_8.newDecoder().decode(java.nio.ByteBuffer.wrap(bytes)).toString()
            } catch (_: java.nio.charset.CharacterCodingException) {
                return@withConfirmedTextTarget EditResult.Failed("文件不是 UTF-8 文本")
            }
            when (val decision = decide(original)) {
                is EditDecision.Abort -> EditResult.Rejected(decision.message)
                is EditDecision.Commit -> when (val outcome = saveConfirmedText(
                    target, textSaveCoordinator(target, MAX_WRITE_BYTES.toInt()), baseline.snapshot,
                    decision.content, historyOwner(sessionId),
                )) {
                    is SaveCommitOutcome.Saved -> EditResult.Applied(original, decision.content)
                    is SaveCommitOutcome.Conflict -> EditResult.Failed("文件已变化，请重新读取")
                    is SaveCommitOutcome.Cancelled -> EditResult.Failed(outcome.reason)
                    is SaveCommitOutcome.PermissionRevoked -> EditResult.Failed(outcome.reason)
                    is SaveCommitOutcome.Refused -> EditResult.Failed(outcome.reason)
                    is SaveCommitOutcome.UnknownStatus -> EditResult.Failed(outcome.reason)
                }
            }
        }
        return edited ?: editFile(relativePath, sessionMountIds(sessionId), decide)
    }

    /**
     * 读—改—写：在同一把路径锁内读完整个文件、交给 [decide] 判定、按判定结果写回。
     *
     * 锁必须盖住从读到写的整段，否则两个并发调用会各自读到旧内容再各自写回，
     * 后写的那次把先写的那次丢掉，而两边都返回成功。
     *
     * @param relativePath 文件路径
     * @param scope 本会话可用的挂载集合，null 表示不限制
     * @param decide 在完整原文上做判定；只做纯计算，不要再发起会加锁的调用
     */
    suspend fun editFile(relativePath: String, scope: Set<String>? = null, decide: (original: String) -> EditDecision): EditResult =
        withContext(Dispatchers.IO) {
            try {
                val t = target(relativePath, MountCapability.READ, scope, allowRoot = false)
                lockedBy(t) {
                    // 文本编辑对二进制文件就是破坏：拿 UTF-8 读出乱码再写回去，图片会直接坏掉。
                    notTextResult(t)?.let {
                        return@lockedBy EditResult.Failed("${it.display} 不是文本文件(${it.kind})，workspace_edit 只能改文本")
                    }
                    val size = t.fs.size(t.relative)
                    if (size > MAX_READ_BYTES) {
                        return@lockedBy EditResult.Failed("文件过大($size 字节),读取上限为 $MAX_READ_BYTES 字节")
                    }
                    if (!t.fs.exists(t.relative) || t.fs.isDirectory(t.relative)) {
                        return@lockedBy EditResult.Failed("文件不存在: ${t.display}")
                    }
                    commitEdit(relativePath, scope, t.fs.readText(t.relative), decide)
                }
            } catch (e: WorkspaceIoException) {
                EditResult.Failed(e.message ?: "编辑失败")
            }
        }

    /** [editFile] 持锁段的后半：判定 + 写回。调用方必须已经持有该路径的锁。 */
    private suspend fun commitEdit(
        relativePath: String,
        scope: Set<String>?,
        original: String,
        decide: (original: String) -> EditDecision,
    ): EditResult {
        val decision = decide(original)
        if (decision is EditDecision.Abort) return EditResult.Rejected(decision.message)
        val content = (decision as EditDecision.Commit).content
        if (content.toByteArray(Charsets.UTF_8).size.toLong() > MAX_WRITE_BYTES) {
            return EditResult.Failed("内容过大,写入上限为 $MAX_WRITE_BYTES 字节")
        }
        // 写回前才判写权限：只读挂载上读取是合法的，该报的是「不能写」。
        val writable = target(relativePath, MountCapability.WRITE, scope, allowRoot = false)
        writable.fs.writeText(writable.relative, content, append = false)
        return EditResult.Applied(original, content)
    }

    /** 追加写入。 */
    suspend fun appendFile(relativePath: String, content: String, scope: Set<String>? = null): OpResult = withContext(Dispatchers.IO) {
        if (content.toByteArray(Charsets.UTF_8).size.toLong() > MAX_WRITE_BYTES) {
            return@withContext OpResult.Error("内容过大,单次追加上限为 $MAX_WRITE_BYTES 字节")
        }
        try {
            val t = target(relativePath, MountCapability.WRITE, scope, allowRoot = false)
            lockedBy(t) { t.fs.writeText(t.relative, content, append = true) }
            OpResult.Success
        } catch (e: WorkspaceIoException) {
            OpResult.Error(e.message ?: "追加失败")
        }
    }

    /** 删除文件或目录（目录递归）。 */
    suspend fun delete(relativePath: String, scope: Set<String>? = null): OpResult =
        deleteTarget(relativePath, scope, null)

    suspend fun delete(entry: WorkspaceEntry, scope: Set<String>? = null): OpResult {
        val identity = entry.identity ?: return OpResult.Error("请刷新目录后重新选择要删除的条目")
        return deleteTarget(selectedEntryPath(entry), scope, identity)
    }

    private fun selectedEntryPath(entry: WorkspaceEntry): String =
        WorkspacePathParser.format(entry.mountId, entry.mountRelativePath)

    private suspend fun deleteTarget(relativePath: String, scope: Set<String>?, identity: WorkspaceEntryIdentity?): OpResult =
        withContext(Dispatchers.IO) {
            try {
                val t = target(relativePath, MountCapability.WRITE, scope, allowRoot = false)
                lockedBy(t) {
                    t.fs.delete(t.relative, identity)
                    // A deleted file must not regain an old grant if a new file takes its name.
                    resultOf { bindingStore.revokeFileTree(t.mount.id, t.display, System.currentTimeMillis()) }
                        .onError { _, failure -> Logger.w(TAG, "File deleted, but the grant history could not be updated", failure) }
                }
                OpResult.Success
            } catch (e: WorkspaceIoException) {
                OpResult.Error(e.message ?: "删除失败")
            } catch (e: SecurityException) {
                Logger.w(TAG, "工作区删除授权已失效", e)
                OpResult.Error("文件删除权限已失效，请重新授权")
            }
        }

    internal class ToolPkgProjectNameConflict : IllegalStateException("Workspace project name already exists")

    internal suspend fun instantiateToolPkgProject(
        name: String,
        sessionId: String?,
        checkActive: suspend () -> Unit,
        populate: (File) -> Int,
    ): Pair<String, Int> = withContext(Dispatchers.IO) {
        require(WorkspacePathParser.entryName(name) == name && !name.startsWith('.') && ':' !in name)
        require(!name.equals("plugins", true)) { "The target folder is reserved" }
        val workspaceGeneration = ProcessWriteGate.generation
        check(!ProcessWriteGate.restoring) { "Workspace restore is in progress" }
        val entry = target(name, MountCapability.WRITE, sessionMountIds(sessionId), allowRoot = false)
        check(entry.mount.id == WorkspaceMount.MAIN_ID && entry.mount.provider == MountProvider.LOCAL)
        lockedBy(entry) {
            val root = File(requireNotNull(entry.mount.rootPath)).canonicalFile
            check(root == WorkspaceLocation.internalRoot(context).canonicalFile) { "Choose the private workspace for templates" }
            val destination = root.toPath().resolve(entry.relative)
            check(destination.parent == root.toPath())
            if (root.list().orEmpty().any { it.equals(name, true) }) throw ToolPkgProjectNameConflict()
            val staging = java.nio.file.Files.createTempDirectory(root.toPath(), ".toolpkg-project-").toFile()
            try {
                val count = populate(staging)
                mountMutationLock.withLock {
                    checkActive()
                    check(!ProcessWriteGate.restoring && ProcessWriteGate.generation == workspaceGeneration) {
                        "Workspace was restored while staging the project"
                    }
                    if (root.list().orEmpty().any { it.equals(name, true) }) throw ToolPkgProjectNameConflict()
                    try {
                        java.nio.file.Files.move(staging.toPath(), destination)
                    } catch (collision: java.nio.file.FileAlreadyExistsException) {
                        throw ToolPkgProjectNameConflict().apply { addSuppressed(collision) }
                    }
                }
                entry.display to count
            } finally {
                if (staging.exists() && !staging.deleteRecursively()) {
                    Logger.w("WorkspaceManager", "Cannot clean up staged ToolPkg project")
                }
            }
        }
    }

    /** 创建目录（含多级）。 */
    suspend fun mkdir(relativePath: String, scope: Set<String>? = null): OpResult = withContext(Dispatchers.IO) {
        try {
            val t = target(relativePath, MountCapability.WRITE, scope, allowRoot = false)
            lockedBy(t) { t.fs.mkdirs(t.relative) }
            OpResult.Success
        } catch (e: WorkspaceIoException) {
            OpResult.Error(e.message ?: "目录创建失败")
        }
    }

    internal suspend fun createEntry(parentPath: String, rawName: String, isDirectory: Boolean): OpResult =
        withContext(Dispatchers.IO) {
            val name = WorkspacePathParser.entryName(rawName) ?: return@withContext OpResult.Error("文件或文件夹名称无效")
            try {
                val parent = target(parentPath, MountCapability.WRITE, null, allowRoot = true)
                val path = displayOf(parent.mount, joinRelative(parent.relative, name))
                val entry = target(path, MountCapability.WRITE, null, allowRoot = false)
                lockedByBoth(parent, entry) {
                    if (!parent.fs.isDirectory(parent.relative)) {
                        return@lockedByBoth OpResult.Error("目标文件夹已不存在")
                    }
                    if (entry.fs.exists(entry.relative)) {
                        return@lockedByBoth OpResult.Error("「$name」已存在，请换个名称")
                    }
                    if (isDirectory) {
                        entry.fs.mkdirs(entry.relative)
                    } else {
                        ByteArray(0).inputStream().use { input ->
                            entry.fs.writeStream(entry.relative, input, MAX_WRITE_BYTES, replaceExisting = false)
                        }
                    }
                    OpResult.Success
                }
            } catch (e: WorkspaceIoException) {
                OpResult.Error(e.message ?: "创建失败")
            }
        }

    /** 移动或重命名（限同一条挂载内）。源与目标两条路径都上锁。 */
    suspend fun move(from: String, to: String, scope: Set<String>? = null): OpResult = withContext(Dispatchers.IO) {
        try {
            val src = target(from, MountCapability.WRITE, scope, allowRoot = false)
            val dst = target(to, MountCapability.WRITE, scope, allowRoot = false)
            if (src.mount.id != dst.mount.id) {
                return@withContext OpResult.Error("不能跨挂载移动,请改用复制")
            }
            withFileReferences {
                recoverPendingFileReferences()
                lockedByBoth(src, dst) { moveWithReferences(src, dst) }
            }
        } catch (e: WorkspaceIoException) {
            OpResult.Error(e.message ?: "移动失败")
        }
    }

    private suspend fun moveWithReferences(src: Target, dst: Target): OpResult {
        val repository = artifacts
        if (repository == null) {
            src.fs.move(src.relative, dst.relative)
            return OpResult.Success
        }
        val includesChildren = src.fs.isDirectory(src.relative)
        val changes = resultOf {
            repository.workspaceFileReferenceChanges(src.mount.id, src.relative, dst.relative, includesChildren)
        }.onError { _, error -> Logger.w(TAG, "无法核对待移动文件的产物引用", error) }.getOrNull()
            ?: return OpResult.Error("无法核对产物卡片，请重试")
        if (changes.isEmpty()) {
            src.fs.move(src.relative, dst.relative)
            return OpResult.Success
        }
        if (!src.fs.exists(src.relative) || dst.fs.exists(dst.relative)) {
            return OpResult.Error("源文件不存在或目标已存在")
        }
        val identity = src.mount.artifactMoveIdentity()
        val digests = mutableMapOf<String, String?>()
        val recorded = changes.map { change ->
            val original = checkNotNull(WorkspaceFileArtifact.decode(change.previous))
            val destination = checkNotNull(WorkspaceFileArtifact.decode(change.next))
            val hash = digests.getOrPut(original.path) {
                resultOf {
                    fileFingerprint(target(original.path, MountCapability.READ, setOf(src.mount.id), allowRoot = false))
                }.onError { _, error -> Logger.w(TAG, "无法核对产物文件内容: ${error?.javaClass?.simpleName}") }.getOrNull()
            }
            val verifiedHash = hash?.takeIf { original.contentSha256 == null || it == original.contentSha256 }
            val intent = WorkspaceArtifactMove(src.display, dst.display, destination.path, identity, verifiedHash)
            change.copy(next = original.copy(pendingMove = intent).encode())
        }
        val publish = changes.zip(recorded) { change, entry -> change.copy(previous = entry.next) }
        val rollback = recorded.map { it.copy(previous = it.next, next = it.previous) }
        currentCoroutineContext().ensureActive()
        return withContext(NonCancellable) {
            val recordedIntent = resultOf { repository.updateWorkspaceFileReferences(recorded) }
                .onError { _, error -> Logger.w(TAG, "保存产物移动记录失败", error) }
            if (recordedIntent.isError) return@withContext OpResult.Error("无法保存产物移动记录，请重试")
            val moved = resultOf { src.fs.move(src.relative, dst.relative) }
            if (moved is Result.Error) {
                if (src.fs.exists(src.relative) && !dst.fs.exists(dst.relative)) clearMoveIntents(repository, rollback)
                return@withContext OpResult.Error(moved.message)
            }
            val updated = resultOf { repository.updateWorkspaceFileReferences(publish) }
                .onError { _, error -> Logger.w(TAG, "更新移动后的产物引用失败", error) }
            if (updated.isSuccess) {
                OpResult.Success
            } else {
                val restored = resultOf { dst.fs.move(dst.relative, src.relative) }
                    .onError { _, error -> Logger.w(TAG, "无法恢复产物的原文件位置", error) }
                if (restored.isSuccess) {
                    clearMoveIntents(repository, rollback)
                    OpResult.Error("产物卡片更新失败，文件已恢复到原位置")
                } else {
                    OpResult.Error("文件已移到 ${dst.display}，产物卡片的位置待核对")
                }
            }
        }
    }

    private suspend fun clearMoveIntents(repository: ArtifactRepository, rollback: List<WorkspaceArtifactReferenceUpdate>) {
        resultOf { repository.updateWorkspaceFileReferences(rollback) }
            .onError { _, error -> Logger.w(TAG, "清除产物移动记录失败", error) }
    }

    internal suspend fun recoverFileReferences() = withContext(Dispatchers.IO) {
        withFileReferences { recoverPendingFileReferences() }
    }

    internal suspend fun isArtifactFileAvailable(file: WorkspaceFileArtifact, sessionId: String): Boolean =
        withContext(Dispatchers.IO) {
            if (file.pendingMove != null) return@withContext false
            resultOf {
                val source = target(file.path, MountCapability.READ, sessionMountIds(sessionId), allowRoot = false)
                val digest = file.contentSha256
                if (digest != null) fileFingerprint(source) == digest
                else source.fs.readHead(source.relative, 1) != null
            }.onError { _, error -> Logger.w(TAG, "无法打开产物文件: ${error?.javaClass?.simpleName}") }
                .getOrNull() == true
        }

    internal class ArtifactPdfSnapshot(
        val card: ArtifactEntity,
        val file: WorkspaceFileArtifact,
        val bytes: ByteArray,
        val mount: WorkspaceMount,
        val sourceUri: Uri?,
        val restoreGeneration: Long,
        val exportSource: ExportSource?,
    )

    internal suspend fun readArtifactPdf(
        card: ArtifactEntity,
        file: WorkspaceFileArtifact,
        maxBytes: Int,
    ): ArtifactPdfSnapshot? = withContext(Dispatchers.IO) {
        if (card.type != WORKSPACE_FILE_ARTIFACT_TYPE || WorkspaceFileArtifact.decode(card.content) != file ||
            file.pendingMove != null || ProcessWriteGate.restoring || file.sizeBytes !in 1L..maxBytes.toLong()
        ) {
            return@withContext null
        }
        val generation = ProcessWriteGate.generation
        val digest = file.contentSha256 ?: return@withContext null
        resultOf {
            mountMutationLock.withLock {
                val authorization = bindingStore.exportAuthorization(card.sessionId) ?: return@withLock null
                val source = target(file.path, MountCapability.READ, sessionMountIds(card.sessionId), allowRoot = false)
                lockedBy(source) {
                    val bytes = source.fs.readHead(source.relative, file.sizeBytes.toInt() + 1) ?: return@lockedBy null
                    if (bytes.size.toLong() != file.sizeBytes || Hashing.sha256Hex(bytes) != digest) return@lockedBy null
                    val sourceUri = source.fs.contentUri(source.relative)
                    if (ProcessWriteGate.restoring || ProcessWriteGate.generation != generation) return@lockedBy null
                    if (bindingStore.exportAuthorization(card.sessionId) != authorization) return@lockedBy null
                    ArtifactPdfSnapshot(card, file, bytes, source.mount, sourceUri, generation,
                        sourceUri?.let { bindExportSource(source, card.sessionId, authorization, it, generation) })
                }
            }
        }.onError { _, error -> Logger.w(TAG, "无法读取产物 PDF", error) }.getOrNull()
    }

    private suspend fun checkArtifactRecord(snapshot: ArtifactPdfSnapshot) {
        val card = snapshot.card
        val current = artifacts?.getById(card.id)
        check(current != null && current.content == card.content && current.type == card.type &&
            current.createdAt == card.createdAt && current.messageId == card.messageId && current.sessionId == card.sessionId)
    }

    private suspend fun currentArtifactPdfSource(snapshot: ArtifactPdfSnapshot): Target {
        checkArtifactRecord(snapshot)
        val scope = sessionMountIds(snapshot.card.sessionId)
        val source = target(snapshot.file.path, MountCapability.READ, scope, allowRoot = false)
        val mount = snapshot.mount
        check(source.mount.id == mount.id && source.mount.createdAt == mount.createdAt &&
            source.mount.provider == mount.provider && source.mount.treeUri == mount.treeUri &&
            source.mount.rootPath == mount.rootPath)
        check(!ProcessWriteGate.restoring && ProcessWriteGate.generation == snapshot.restoreGeneration)
        return source
    }

    internal suspend fun canSendArtifactPdf(snapshot: ArtifactPdfSnapshot): Boolean = withContext(Dispatchers.IO) {
        resultOf {
            withFileReferences { mountMutationLock.withLock { currentArtifactPdfSource(snapshot) } }
        }.onError { _, error -> Logger.w(TAG, "产物已不可分享", error) }.isSuccess
    }

    internal suspend fun exportArtifactPdf(
        snapshot: ArtifactPdfSnapshot,
        selection: WorkspaceExportSelection,
    ): FileExportResult = exportDocument(selection, snapshot)

    internal enum class RelinkArtifactResult { SAVED, FILE_UNAVAILABLE, DIFFERENT_FILE, RECORD_CHANGED, FAILED }

    internal suspend fun relinkArtifactFile(
        id: String,
        expectedContent: String,
        selectedPath: String,
    ): RelinkArtifactResult = withContext(Dispatchers.IO) {
        val repository = artifacts ?: return@withContext RelinkArtifactResult.FAILED
        if (ProcessWriteGate.restoring) return@withContext RelinkArtifactResult.FAILED
        val generation = ProcessWriteGate.generation
        withFileReferences {
            resultOf {
                val card = repository.getById(id)
                if (card == null || card.type != WORKSPACE_FILE_ARTIFACT_TYPE || card.content != expectedContent) {
                    return@resultOf RelinkArtifactResult.RECORD_CHANGED
                }
                val file = WorkspaceFileArtifact.decode(card.content) ?: return@resultOf RelinkArtifactResult.RECORD_CHANGED
                mountMutationLock.withLock {
                    val selected = try {
                        target(selectedPath, MountCapability.READ, sessionMountIds(card.sessionId), allowRoot = false)
                    } catch (error: WorkspaceIoException) {
                        Logger.w(TAG, "无法读取重新选择的产物文件: ${error.javaClass.simpleName}")
                        return@withLock RelinkArtifactResult.FILE_UNAVAILABLE
                    }
                    lockedBy(selected) {
                        val digest = fileFingerprint(selected) ?: return@lockedBy RelinkArtifactResult.FILE_UNAVAILABLE
                        val name = selected.relative.substringAfterLast('/')
                        if (!matchesArtifactFile(file, selected, name, digest)) return@lockedBy RelinkArtifactResult.DIFFERENT_FILE
                        if (ProcessWriteGate.restoring || ProcessWriteGate.generation != generation) return@lockedBy RelinkArtifactResult.FAILED
                        val updated = file.copy(path = selected.display, fileName = name, pendingMove = null, contentSha256 = digest)
                        if (repository.updateWorkspaceFileReference(id, expectedContent, updated)) RelinkArtifactResult.SAVED
                        else RelinkArtifactResult.RECORD_CHANGED
                    }
                }
            }.onError { _, error -> Logger.w(TAG, "无法更新产物文件位置", error) }
                .getOrNull() ?: RelinkArtifactResult.FAILED
        }
    }

    private suspend fun matchesArtifactFile(file: WorkspaceFileArtifact, selected: Target, name: String, digest: String): Boolean {
        file.recoverySha256?.let { return digest == it }
        return selected.fs.size(selected.relative) == file.sizeBytes &&
            name.substringAfterLast('.', "").equals(file.fileName.substringAfterLast('.', ""), ignoreCase = true)
    }

    private suspend fun recoverPendingFileReferences() {
        val repository = artifacts ?: return
        val generation = ProcessWriteGate.generation
        if (ProcessWriteGate.restoring) return
        val rows = resultOf { repository.pendingWorkspaceFileReferences() }
            .onError { _, error -> Logger.w(TAG, "无法读取未完成的产物移动", error) }
            .getOrNull() ?: return
        for ((row, file) in rows) {
            val pending = file.pendingMove ?: continue
            resultOf {
                resolveInterruptedMove(file, pending) { recovered ->
                    if (!ProcessWriteGate.restoring && ProcessWriteGate.generation == generation) {
                        repository.updateWorkspaceFileReferences(listOf(WorkspaceArtifactReferenceUpdate(row.id, row.content, recovered.encode())))
                    }
                }
            }
                .onError { _, error -> Logger.w(TAG, "恢复产物引用失败", error) }
        }
    }

    private suspend fun resolveInterruptedMove(
        file: WorkspaceFileArtifact,
        pending: WorkspaceArtifactMove,
        writeReference: suspend (WorkspaceFileArtifact) -> Unit,
    ) {
        val src = target(pending.sourceRoot, MountCapability.READ, scope = null, allowRoot = false)
        if (src.mount.artifactMoveIdentity() != pending.mountIdentity) return
        val scope = setOf(src.mount.id)
        val dst = target(pending.destinationRoot, MountCapability.READ, scope, allowRoot = false)
        if (dst.mount.artifactMoveIdentity() != pending.mountIdentity) return
        val moved = file.afterMove(src.mount.id, src.relative, dst.relative, includesChildren = true) ?: return
        if (moved.path != pending.destinationPath || pending.sha256 == null) return
        val oldFile = target(file.path, MountCapability.READ, scope, allowRoot = false)
        val newFile = target(moved.path, MountCapability.READ, scope, allowRoot = false)
        lockedByPaths(src, dst, oldFile, newFile) {
            val sourceExists = src.fs.exists(src.relative)
            val destinationExists = dst.fs.exists(dst.relative)
            when {
                sourceExists && !destinationExists && fileFingerprint(oldFile) == pending.sha256 ->
                    writeReference(file.copy(pendingMove = null))
                !sourceExists && destinationExists && fileFingerprint(newFile) == pending.sha256 ->
                    writeReference(moved.copy(pendingMove = null))
                else -> Unit
            }
        }
    }

    private suspend fun fileFingerprint(file: Target): String? {
        val size = file.fs.size(file.relative)
        // 产物写入有上限。多读一个字节可识别提供方过期的文件大小。
        if (size !in 0L..MAX_WRITE_BYTES) return null
        return file.fs.readHead(file.relative, size.toInt() + 1)
            ?.takeIf { it.size.toLong() == size }
            ?.let { Hashing.sha256Hex(it) }
    }

    /** 复制（同一挂载内直接复制，跨挂载流式搬运）。源与目标两条路径都上锁。 */
    suspend fun copy(from: String, to: String, scope: Set<String>? = null): OpResult = withContext(Dispatchers.IO) {
        try {
            val src = target(from, MountCapability.READ, scope, allowRoot = false)
            val dst = target(to, MountCapability.WRITE, scope, allowRoot = false)
            lockedByBoth(src, dst) { copyLocked(src, dst) }
        } catch (e: WorkspaceIoException) {
            OpResult.Error(e.message ?: "复制失败")
        }
    }

    /** 持锁段内的复制本体。 */
    private suspend fun copyLocked(src: Target, dst: Target): OpResult {
        if (src.mount.id == dst.mount.id) {
            src.fs.copy(src.relative, dst.relative)
            return OpResult.Success
        }
        if (src.fs.isDirectory(src.relative)) return OpResult.Error("跨挂载只能复制单个文件")
        // 已知超限的本地文件无需创建暂存。读取期间仍可能增长，流式写入继续独立计数。
        if (src.mount.provider == MountProvider.LOCAL && src.fs.size(src.relative) > MAX_WRITE_BYTES) {
            return OpResult.Error("文件过大")
        }
        val input = workspaceIo("读取源文件") {
            src.fs.contentUri(src.relative)
                ?.let(context.contentResolver::openInputStream)
        } ?: return OpResult.Error("读取源文件失败: ${src.display}")
        input.use { dst.fs.writeStream(dst.relative, it, MAX_WRITE_BYTES, replaceExisting = false) }
        return OpResult.Success
    }

    // ── 搜索 ──────────────────────────────────────────────────────────────────

    /**
     * 在工作区内搜索内容。
     *
     * 遍历本会话可见的挂载，逐文件扫描。跳过超限文件、二进制文件与无法解码的文件。
     *
     * @param pattern 要找的文本，或正则（[isRegex] 为真时）
     * @param relativePath 搜索起点，默认全部挂载根目录
     * @param scope 本会话可用的挂载集合，null 表示不限制
     */
    suspend fun grep(
        pattern: String,
        relativePath: String = "",
        isRegex: Boolean = false,
        maxResults: Int = DEFAULT_GREP_MAX_RESULTS,
        scope: Set<String>? = null,
    ): GrepResult = withContext(Dispatchers.IO) {
        if (pattern.isEmpty()) return@withContext GrepResult.Error("pattern 不能为空")
        val regex = if (isRegex) {
            matchOrNull(pattern) ?: return@withContext GrepResult.Error("正则语法错误: $pattern")
        } else {
            null
        }
        try {
            val starts = resolveGrepStarts(relativePath, scope)
            val matches = mutableListOf<GrepMatch>()
            var scanned = 0
            var truncated = false
            for (start in starts) {
                if (matches.size >= maxResults) {
                    truncated = true
                    break
                }
                val outcome = scanMount(start, regex, pattern, maxResults, matches)
                scanned += outcome.scanned
                if (outcome.reachedCap) truncated = true
            }
            GrepResult.Success(matches, scanned, truncated)
        } catch (e: WorkspaceIoException) {
            GrepResult.Error(e.message ?: "搜索失败")
        }
    }

    /** 一次扫描的结果：扫了多少文件、是否撞上命中上限。 */
    private data class ScanOutcome(val scanned: Int, val reachedCap: Boolean)

    /** 搜索起点：一条路径对应一个挂载；空路径时展开到所有可见挂载。 */
    private suspend fun resolveGrepStarts(relativePath: String, scope: Set<String>?): List<Target> {
        val ids = mountStore.mountIds()
        val parsed = WorkspacePathParser.parse(relativePath, ids)
        if (parsed.mountId != null || parsed.relative.isNotEmpty()) {
            return listOf(target(relativePath, MountCapability.READ, scope, allowRoot = true))
        }
        return mountStore.mounts()
            .filter { scope == null || it.id in scope }
            .map(::withCurrentGrant)
            .filter { MountCapability.READ in it.capabilities }
            .map { Target(it, "", fsFor(it), it.id) }
    }

    /** 扫描一条挂载，把命中追加到 [out]。 */
    private suspend fun scanMount(
        start: Target,
        regex: Regex?,
        pattern: String,
        maxResults: Int,
        out: MutableList<GrepMatch>,
    ): ScanOutcome {
        val files = try {
            start.fs.walkFiles(start.relative, MAX_GREP_FILES)
        } catch (e: WorkspaceIoException) {
            Logger.w(TAG, "grep 遍历失败: ${e.message}")
            return ScanOutcome(0, false)
        }
        var scanned = 0
        for (rel in files) {
            if (out.size >= maxResults) return ScanOutcome(scanned, true)
            scanned++
            if (collectHits(start, rel, regex, pattern, maxResults, out)) return ScanOutcome(scanned, true)
        }
        return ScanOutcome(scanned, false)
    }

    /** 扫一个文件并把命中写进 [out]；返回是否因为达到上限而要停。 */
    private suspend fun collectHits(
        start: Target,
        rel: String,
        regex: Regex?,
        pattern: String,
        maxResults: Int,
        out: MutableList<GrepMatch>,
    ): Boolean {
        val size = runCatching { start.fs.size(rel) }.getOrDefault(0L)
        if (size > MAX_GREP_FILE_BYTES) return false
        if (!isReadableTextForGrep(start, rel, size)) return false
        val text = runCatching { start.fs.readText(rel) }.getOrNull() ?: return false
        val display = displayOf(start.mount, rel)
        text.lineSequence().forEachIndexed { idx, line ->
            if (out.size >= maxResults) return@forEachIndexed
            val hit = if (regex != null) regex.containsMatchIn(line) else line.contains(pattern)
            if (hit) out.add(GrepMatch(display, idx + 1, line.take(MAX_GREP_LINE_CHARS)))
        }
        return out.size >= maxResults
    }

    /**
     * grep 前的类型判定。
     *
     * 与 workspace_read 共用 [WorkspaceFileSniffer]，不再另写一份 NUL 规则（两处各写一份
     * 就是本次事故的根源）。只读文件头，不为了判类型先把整份文件拉进内存。
     *
     * @return 可以当文本搜索时返回 true
     */
    private suspend fun isReadableTextForGrep(start: Target, rel: String, size: Long): Boolean {
        val head = runCatching { start.fs.readHead(rel, WorkspaceFileSniffer.HEAD_BYTES) }.getOrNull()
            ?: return false
        return WorkspaceFileSniffer.sniff(head, size).kind == WorkspaceFileKind.TEXT
    }

    /** 编译正则，语法非法时返回 null。 */
    private fun matchOrNull(pattern: String): Regex? = try {
        Regex(pattern)
    } catch (e: Exception) {
        Logger.w(TAG, "grep 正则编译失败: ${e.message}")
        null
    }

    // ── 导入 ──────────────────────────────────────────────────────────────────

    /**
     * 从系统文件选择器选中的 URI 导入一个文件。
     *
     * 流式拷贝，不把整个文件读进内存；目标重名时自动追加序号。
     * 序号判定与落盘在同一次持锁内完成（见 [importInto]）：
     * 只锁写入的话，两个并发导入会算出同一个序号，后写的那次把先写的覆盖掉。
     * URI 只在本次调用期间读取，不保留长期授权。
     *
     * @param uri 系统选择器返回的文件 URI
     * @param targetDirectory 目标目录，空串表示默认挂载根目录
     * @param displayName 可选目标文件名，为空时向系统查询
     */
    suspend fun importFile(uri: Uri, targetDirectory: String, displayName: String? = null, scope: Set<String>? = null): FileImportResult =
        withContext(Dispatchers.IO) {
            try {
                val dir = target(targetDirectory, MountCapability.WRITE, scope, allowRoot = true)
                val rawName = displayName?.trim()?.takeIf { it.isNotEmpty() }
                    ?: queryDisplayName(uri)
                    ?: "imported-file"
                importInto(dir, sanitizeImportedName(rawName), uri, scope)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (e: WorkspaceIoException) {
                FileImportResult.Error(e.message ?: "文件导入失败")
            } catch (e: Exception) {
                Logger.w(TAG, "importFile 失败: ${e.message}", e)
                FileImportResult.Error("文件导入失败: ${e.message}")
            }
        }

    @Serializable
    internal data class ExportSource(
        val path: String,
        val relative: String,
        val sessionId: String?,
        val authorization: String,
        val mountId: String,
        val mountIdentity: String,
        val mountRevision: String,
        val uri: String,
        val restoreGeneration: Long,
    )

    internal suspend fun prepareFileExport(path: String, sessionId: String?): ExportSource? =
        withContext(Dispatchers.IO) {
            try {
                mountMutationLock.withLock {
                    if (ProcessWriteGate.restoring) return@withLock null
                    val generation = ProcessWriteGate.generation
                    val authorization = bindingStore.exportAuthorization(sessionId) ?: return@withLock null
                    val source = target(path, MountCapability.READ, sessionMountIds(sessionId), allowRoot = false)
                    val uri = source.fs.contentUri(source.relative) ?: return@withLock null
                    if (bindingStore.exportAuthorization(sessionId) != authorization ||
                        ProcessWriteGate.restoring || ProcessWriteGate.generation != generation
                    ) return@withLock null
                    bindExportSource(source, sessionId, authorization, uri, generation)
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                Logger.w(TAG, "无法准备工作区文件导出", error)
                null
            }
        }

    private fun bindExportSource(
        source: Target, sessionId: String?, authorization: String, uri: Uri, generation: Long,
    ) = ExportSource(
        source.display, source.relative, sessionId, authorization, source.mount.id,
        source.mount.artifactMoveIdentity(), exportMountRevisions.computeIfAbsent(context.filesDir to source.mount.id) {
            UUID.randomUUID().toString()
        }, uri.toString(), generation,
    )

    private suspend fun checkFileExportSource(source: ExportSource, fullCheck: Boolean = false) {
        currentCoroutineContext().ensureActive()
        val key = context.filesDir to source.mountId
        fun stillBound() = !ProcessWriteGate.restoring && ProcessWriteGate.generation == source.restoreGeneration &&
            exportMountRevisions[key] == source.mountRevision
        check(stillBound())
        val mount = findMount(source.mountId)
        check(mount?.canRead == true && mount.artifactMoveIdentity() == source.mountIdentity)
        check(bindingStore.exportAuthorization(source.sessionId) == source.authorization)
        val uri = if (fullCheck) {
            val entry = target(source.path, MountCapability.READ, sessionMountIds(source.sessionId), allowRoot = false)
            entry.fs.contentUri(entry.relative)
        } else {
            fsFor(mount).contentUri(source.relative)
        }
        check(uri?.toString() == source.uri && stillBound())
        check(bindingStore.exportAuthorization(source.sessionId) == source.authorization)
    }

    internal val canExportFiles: Boolean
        get() = Build.VERSION.SDK_INT >= Build.VERSION_CODES.R || legacyAppend.available

    internal suspend fun exportToNewDocument(selection: WorkspaceExportSelection): FileExportResult =
        exportDocument(selection, null)

    private suspend fun exportDocument(
        selection: WorkspaceExportSelection,
        pdf: ArtifactPdfSnapshot?,
    ): FileExportResult = withContext(Dispatchers.IO) {
        if (!selection.consume()) return@withContext FileExportResult.FAILED
        if (!canExportFiles) return@withContext FileExportResult.INCOMPLETE
        try {
            val source = selection.source
            val destination = selection.uri
            if (!DocumentsContract.isDocumentUri(context, destination)) return@withContext FileExportResult.INCOMPLETE
            val sourceUri = Uri.parse(source.uri)
            if (sourceUri == destination || (sourceUri.authority == destination.authority &&
                    DocumentsContract.isDocumentUri(context, sourceUri) &&
                    DocumentsContract.getDocumentId(sourceUri) == DocumentsContract.getDocumentId(destination))
            ) return@withContext FileExportResult.CONFLICT

            pathLocks.withLock(source.mountId, source.relative, source.path) {
                if (pdf != null) check(pdf.exportSource == source)
                suspend fun validate(full: Boolean = false) {
                    if (pdf != null) checkArtifactRecord(pdf)
                    checkFileExportSource(source, full)
                    currentCoroutineContext().ensureActive()
                }
                validate(true)
                val scope = sessionMountIds(source.sessionId)
                val version = if (scope != null && source.mountId !in scope) {
                    val access = checkNotNull(bindingStore.scopedFileAccess(scope))
                    check(access.file.path == source.path && access.sessionId == source.sessionId &&
                        access.stateAt(System.currentTimeMillis()) == WorkspaceFileAccessState.ACTIVE)
                    access.file
                } else {
                    null
                }
                val resolver = context.contentResolver
                validate()
                suspend fun send(stat: () -> StructStat, open: () -> InputStream): FileExportResult {
                    val sourceStat = stat()
                    check(sourceStat.st_ino != 0L)
                    validate()
                    suspend fun write(stream: InputStream) =
                        writeExport(destination, sourceStat, stream) {
                            val current = stat()
                            check(sourceStat.st_dev == current.st_dev && sourceStat.st_ino == current.st_ino)
                            validate()
                        }
                    if (pdf != null) {
                        val copy = pdf.bytes.copyOf()
                        check(copy.size.toLong() == pdf.file.sizeBytes && Hashing.sha256Hex(copy) == pdf.file.contentSha256)
                        if (version != null) check(version.bytes == pdf.file.sizeBytes && version.sha256 == pdf.file.contentSha256)
                        return copy.inputStream().use { write(it) }
                    }
                    return open().use { input ->
                        if (version == null) write(input)
                        else withVerifiedSnapshot(input, version, { validate() }) { write(it) }
                    }
                }
                val result = if (sourceUri.scheme == "file") {
                    send({ Os.stat(requireNotNull(sourceUri.path)) }) {
                        checkNotNull(resolver.openInputStream(sourceUri))
                    }
                } else {
                    checkNotNull(resolver.openAssetFileDescriptor(sourceUri, "r")).use { asset ->
                        validate()
                        send({ Os.fstat(asset.fileDescriptor) }) { asset.createInputStream() }
                    }
                }
                validate(true)
                result
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            Logger.w(TAG, "导出工作区文件中断", error)
            FileExportResult.INCOMPLETE
        }
    }

    private suspend fun withVerifiedSnapshot(
        stream: InputStream,
        version: WorkspaceFileVersion,
        validate: suspend () -> Unit,
        send: suspend (InputStream) -> FileExportResult,
    ): FileExportResult {
        // Keep the same private handle through verification and export. A provider may change bytes on reopen.
        validate()
        val path = File(context.cacheDir, "workspace-export-${UUID.randomUUID()}").toPath()
        return Files.newByteChannel(
            path, StandardOpenOption.CREATE_NEW, StandardOpenOption.READ, StandardOpenOption.WRITE,
            StandardOpenOption.DELETE_ON_CLOSE,
        ).use { channel ->
            val digest = MessageDigest.getInstance("SHA-256")
            val buffer = ByteArray(64 * 1024)
            var remaining = version.bytes
            val output = Channels.newOutputStream(channel)
            while (remaining > 0) {
                validate()
                val count = stream.read(buffer, 0, minOf(remaining, buffer.size.toLong()).toInt())
                check(count > 0)
                validate()
                output.write(buffer, 0, count)
                digest.update(buffer, 0, count)
                remaining -= count
            }
            validate()
            check(stream.read() == -1 && channel.size() == version.bytes)
            check(digest.digest().joinToString("") { String.format(Locale.ROOT, "%02x", it) } == version.sha256)
            channel.position(0)
            send(Channels.newInputStream(channel))
        }
    }

    private fun checkExportAppend(handle: ParcelFileDescriptor, enable: Boolean): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return legacyAppend.check(handle, enable)
        val fd = handle.fileDescriptor
        val flags = Os.fcntlInt(fd, OsConstants.F_GETFL, 0)
        if (flags and OsConstants.O_ACCMODE != OsConstants.O_RDWR) return false
        if (flags and OsConstants.O_APPEND != 0) return true
        if (!enable) return false
        // Append preserves bytes written by a concurrent owner after the last size check.
        val expected = flags or OsConstants.O_APPEND
        Os.fcntlInt(fd, OsConstants.F_SETFL, expected)
        return Os.fcntlInt(fd, OsConstants.F_GETFL, 0) == expected
    }

    private suspend fun writeExport(
        destination: Uri,
        source: StructStat,
        stream: InputStream,
        validate: suspend () -> Unit,
    ): FileExportResult {
        val resolver = context.contentResolver
        val digest = MessageDigest.getInstance("SHA-256")
        var written = 0L

        // Providers can expose different devices for r and rw. Compare only handles from the same mode and URI.
        suspend fun openTarget(): ParcelFileDescriptor {
            validate()
            return checkNotNull(resolver.openFileDescriptor(destination, "rw"))
        }

        suspend fun empty(handle: ParcelFileDescriptor): Boolean {
            validate()
            return Os.pread(handle.fileDescriptor, ByteArray(1), 0, 1, 0L) == 0
        }

        suspend fun verify(handle: ParcelFileDescriptor, identity: StructStat, expected: ByteArray) {
            validate()
            val fd = handle.fileDescriptor
            val stat = Os.fstat(fd)
            check(sameExportDocument(identity, stat) && stat.st_size == written)
            // Positional reads leave the borrowed descriptor and its shared offset untouched.
            val input = object : InputStream() {
                private var position = 0L

                override fun read(bytes: ByteArray, offset: Int, length: Int): Int {
                    if (length == 0) return 0
                    val count = Os.pread(fd, bytes, offset, length, position)
                    check(count >= 0)
                    if (count == 0) return -1
                    position += count
                    return count
                }

                override fun read(): Int {
                    val byte = ByteArray(1)
                    return if (read(byte, 0, 1) == -1) -1 else byte[0].toInt() and 0xff
                }
            }
            check(matchesWorkspaceOutput(input, written, expected) { validate() })
            val after = Os.fstat(fd)
            check(sameExportDocument(identity, after) && after.st_size == written)
        }

        val (identity, expected) = openTarget().use { handle ->
            validate()
            val fd = handle.fileDescriptor
            val first = Os.fstat(fd)
            check(OsConstants.S_ISREG(first.st_mode) && first.st_ino != 0L)
            // A collision across mount views is ambiguous. It may veto a copy but never authorize one.
            val possibleAlias = source.st_dev != first.st_dev && source.st_ino == first.st_ino
            if (sameExportDocument(source, first) || possibleAlias || first.st_size != 0L || !empty(handle)) {
                return FileExportResult.CONFLICT
            }
            check(checkExportAppend(handle, enable = true))
            val buffer = ByteArray(64 * 1024)
            while (true) {
                validate()
                val count = stream.read(buffer)
                if (written == 0L) {
                    // The source read may block while another owner replaces the selected document.
                    openTarget().use { probe ->
                        validate()
                        val current = Os.fstat(probe.fileDescriptor)
                        if (!sameExportDocument(first, current) || current.st_size != 0L || !empty(probe)) {
                            return FileExportResult.CONFLICT
                        }
                    }
                }
                if (count < 0) break
                check(count > 0)
                var offset = 0
                while (offset < count) {
                    val current = Os.fstat(fd)
                    check(sameExportDocument(first, current) && current.st_size == written)
                    check(checkExportAppend(handle, enable = false))
                    validate()
                    val copied = Os.write(fd, buffer, offset, count - offset)
                    check(copied > 0)
                    digest.update(buffer, offset, copied)
                    offset += copied
                    written += copied
                }
            }
            validate()
            Os.fsync(fd)
            val hash = digest.digest()
            verify(handle, first, hash)
            first to hash
        }
        // Closing a provider handle can commit or replace a document. Verify the selected URI again.
        openTarget().use { verify(it, identity, expected) }
        // A provider can serve different bytes to ordinary readers after committing its writable view.
        validate()
        checkNotNull(resolver.openInputStream(destination)).use { visible ->
            check(matchesWorkspaceOutput(visible, written, expected) { validate() })
        }
        validate()
        return FileExportResult.SAVED
    }

    private fun sameExportDocument(first: StructStat, second: StructStat): Boolean =
        OsConstants.S_ISREG(second.st_mode) && first.st_ino != 0L &&
            first.st_dev == second.st_dev && first.st_ino == second.st_ino

    internal enum class FileExportResult { SAVED, FAILED, INCOMPLETE, CONFLICT }

    /**
     * 持锁的导入本体：先在「目标目录 + 基础文件名」这把锁下算序号，再落盘。
     *
     * 对外层这把基础名锁，是为了让同名的并发导入排队而不是各自算出一模一样的序号；
     * 对实际文件名再取一把锁，是为了跟显式写这个文件的调用也串行。
     * 两把锁只有导入这条路径会同时持有，且顺序固定（先基础名、后实际名）；
     * 若与 move/copy 这类双路径操作碰到同一对路径，最坏是一次等锁超时，不会永久挂住。
     */
    private suspend fun importInto(dir: Target, safeName: String, uri: Uri, scope: Set<String>?): FileImportResult {
        val base = target(displayOf(dir.mount, joinRelative(dir.relative, safeName)), MountCapability.WRITE, scope, allowRoot = false)
        return lockedBy(base) {
            val candidateRel = uniqueName(dir, safeName)
            val dest = target(displayOf(dir.mount, candidateRel), MountCapability.WRITE, scope, allowRoot = false)
            if (pathLocks.keyOf(dest.mount.id, dest.relative) == pathLocks.keyOf(base.mount.id, base.relative)) {
                streamInto(dest, uri)
            } else {
                lockedBy(dest) { streamInto(dest, uri) }
            }
        }
    }

    /** 把 URI 流式拷进 [dest]（调用方负责持锁）。 */
    private suspend fun streamInto(dest: Target, uri: Uri): FileImportResult {
        val input = context.contentResolver.openInputStream(uri)
            ?: return FileImportResult.Error("无法读取所选文件")
        var bytes = 0L
        input.use { stream -> bytes = dest.fs.writeStream(dest.relative, stream, MAX_IMPORT_BYTES) }
        return FileImportResult.Success(dest.display, bytes)
    }

    /** 在目标目录里找一个不冲突的文件名。 */
    private suspend fun uniqueName(dir: Target, safeName: String): String {
        var candidate = joinRelative(dir.relative, safeName)
        if (!dir.fs.exists(candidate)) return candidate
        val dot = safeName.lastIndexOf('.')
        val stem = if (dot > 0) safeName.substring(0, dot) else safeName
        val extension = if (dot > 0) safeName.substring(dot) else ""
        var suffix = 1
        while (true) {
            candidate = joinRelative(dir.relative, "$stem ($suffix)$extension")
            if (!dir.fs.exists(candidate)) return candidate
            suffix++
        }
    }

    /** 把目录相对路径与文件名接起来。 */
    private fun joinRelative(parent: String, name: String): String = if (parent.isEmpty()) name else "$parent/$name"

    private fun queryDisplayName(uri: Uri): String? = runCatching {
        context.contentResolver.query(
            uri,
            arrayOf(android.provider.OpenableColumns.DISPLAY_NAME),
            null,
            null,
            null,
        )?.use { cursor ->
            if (cursor.moveToFirst()) {
                val index = cursor.getColumnIndex(android.provider.OpenableColumns.DISPLAY_NAME)
                if (index >= 0) cursor.getString(index) else null
            } else {
                null
            }
        }
    }.onFailure { Logger.w(TAG, "读取导入文件名失败: ${it.message}") }.getOrNull()

    private fun sanitizeImportedName(raw: String): String {
        val leaf = raw.trim().substringAfterLast('/').substringAfterLast('\\')
        val cleaned = leaf
            .replace(Regex("[\\u0000-\\u001F]"), "_")
            .replace("..", "_")
            .trim()
        return cleaned.take(MAX_FILE_NAME_LENGTH).ifBlank { "imported-file-${UUID.randomUUID().toString().take(8)}" }
    }

    // ── 结果类型（便于 UI/工具统一处理）──────────────────────────────────────

    /**
     * 工作区内的一条目录/文件条目。
     *
     * @param name 显示名（不含路径）
     * @param relativePath 可回传的路径：默认挂载为相对路径，其他挂载带 `mount:/` 前缀
     * @param isDirectory 是否为目录
     * @param size 字节数（目录恒为 0）
     * @param lastModified 最后修改时间戳（毫秒）
     * @param mountId 条目所在挂载的标识（`main` = 默认工作区）
     * @param mountLabel 挂载展示名；删除确认得说清“这是哪块目录”
     * @param mountSystem 是否系统内置挂载。
     *   内置工作区里的文件要么是导入时的副本、要么是 Muse 自己写的；
     *   用户自己挂进来的目录指向的是手机上的**原目录**，删下去就是真删。
     *   界面必须按这个区分文案，不然一句「不可撤销」同时说错了两种情况。
     */
    data class WorkspaceEntry(
        val name: String,
        val relativePath: String,
        val isDirectory: Boolean,
        val size: Long,
        val lastModified: Long,
        val mountId: String = WorkspaceMount.MAIN_ID,
        val mountLabel: String = "",
        val mountSystem: Boolean = true,
        val identity: WorkspaceEntryIdentity? = null,
        val mountRelativePath: String = relativePath,
    ) {
        val listKey: String get() = "${mountId}:${identity ?: relativePath}"
    }

    /**
     * 一条内容命中。
     *
     * @param path 文件路径
     * @param lineNumber 行号（1 起）
     * @param line 命中行内容
     */
    data class GrepMatch(
        val path: String,
        val lineNumber: Int,
        val line: String,
    )

    /** [grep] 的结果。 */
    sealed class GrepResult {
        /**
         * @param matches 命中列表（最多 maxResults 条）
         * @param scannedFiles 实际扫描的文件数
         * @param truncated 是否因命中数达到上限而提前停止
         */
        data class Success(
            val matches: List<GrepMatch>,
            val scannedFiles: Int,
            val truncated: Boolean,
        ) : GrepResult()

        data class Error(val message: String) : GrepResult()
    }

    /** listDir 结果。 */
    sealed class ListResult {
        data class Success(val entries: List<WorkspaceEntry>) : ListResult()

        data class Error(val message: String) : ListResult()
    }

    /** readFile 结果。 */
    sealed class ReadResult {
        /**
         * @param offsetChars 本次读取的起始字符位
         * @param totalChars 文件总字符数
         * @param revision 根据大小和修改时间比较版本
         */
        data class Success(
            val content: String,
            val offsetChars: Int = 0,
            val totalChars: Int = content.length,
            val revision: String = "",
            val nextOffsetChars: Int? = null,
        ) : ReadResult()

        /**
         * 目标不是文本：已按内容嗅探判出类型，**没有**解码。
         *
         * 以前这条路会把二进制当 UTF-8 读，返回一堆 U+FFFD 加「还有后续内容」提示，
         * 模型一轮一轮翻页烧 token。现在给调用方一个能据以分流的确定结论。
         *
         * @param display 给用户看的路径
         * @param kind 内容类型
         * @param mimeType 猜出的 MIME，可能为空
         * @param sizeBytes 文件字节数
         * @param note 补充说明（如 UTF-16 编码提醒）
         */
        data class NotText(
            val display: String,
            val kind: WorkspaceFileKind,
            val mimeType: String,
            val sizeBytes: Long,
            val note: String? = null,
        ) : ReadResult()

        data class Error(val message: String) : ReadResult()
    }

    sealed class WriteSnapshot {
        data class Existing(val content: String, val version: WorkspaceFileSnapshot? = null) : WriteSnapshot()
        data object Missing : WriteSnapshot()
        data class Refused(val reason: String) : WriteSnapshot()
    }

    /** 通用操作（write/delete/mkdir/move/copy）结果。 */
    sealed class OpResult {
        object Success : OpResult()

        data class Error(val message: String) : OpResult()
    }

    /**
     * 读—改—写里「改」这一步的结论，由 [editFile] 的调用方在完整原文上给出。
     */
    sealed class EditDecision {
        /** 放弃写入，[message] 原样回给调用方；文件保持原样。 */
        data class Abort(val message: String) : EditDecision()

        /** 写回 [content]。 */
        data class Commit(val content: String) : EditDecision()
    }

    /** [editFile] 的结果。 */
    sealed class EditResult {
        /** 已写回；[original] 与 [updated] 供调用方渲染 diff。 */
        data class Applied(val original: String, val updated: String) : EditResult()

        /** 判定阶段拒绝，文件未改动。 */
        data class Rejected(val message: String) : EditResult()

        /** 读或写失败（含等锁超时）。 */
        data class Failed(val message: String) : EditResult()
    }

    /** 文件导入结果。 */
    sealed class FileImportResult {
        data class Success(val relativePath: String, val bytes: Long) : FileImportResult()

        data class Error(val message: String) : FileImportResult()
    }

    companion object {
        private const val PDF_PREVIEW_MAX_BYTES = 10 * 1024 * 1024
        private const val TAG = "WorkspaceManager"
        private val mountMutationLock = Mutex()
        private val exportMountRevisions = ConcurrentHashMap<Pair<File, String>, String>()

        /** 默认挂载的目录名。 */

        /** 读取文件大小上限：1MB。 */
        const val MAX_READ_BYTES: Long = 1L * 1024 * 1024

        /** 写入文件大小上限：10MB。 */
        const val MAX_WRITE_BYTES: Long = 10L * 1024 * 1024

        /** 文件导入上限：256MB，流式复制不产生整文件内存峰值。 */
        const val MAX_IMPORT_BYTES: Long = 256L * 1024 * 1024

        private const val MAX_FILE_NAME_LENGTH = 180
    }
}

/** grep 单文件大小上限：超过则不读。 */
private const val MAX_GREP_FILE_BYTES: Long = 2L * 1024 * 1024

/** grep 最多检查的文件数。 */
private const val MAX_GREP_FILES: Int = 2000

/** grep 默认命中数上限。 */
private const val DEFAULT_GREP_MAX_RESULTS: Int = 100

/** grep 命中行截断长度。 */
private const val MAX_GREP_LINE_CHARS: Int = 400
