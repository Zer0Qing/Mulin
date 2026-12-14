package io.zer0.muse.runtime

import android.content.Context
import io.zer0.common.Logger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/**
 * 运行环境的唯一入口。
 *
 * 上层（设置页、安装卡、工具层）都只跟它打交道，好处是：
 *  - 同一时刻只有一次安装在跑（[installMutex]），重复点安装不会下两遍；
 *  - 状态只有一份（[stateFlow]），界面与工具层不会各说各话；
 *  - 安装失败不需要调用方处理回滚，[RuntimeInstaller] 已经把目录清干净。
 */
class RuntimeManager(
    private val context: Context,
    internal val store: RuntimeStore = RuntimeStore(context),
    private val installer: RuntimeInstaller,
    private val manifestSource: RuntimeManifestSource = RuntimeManifestSource(context),
) {

    private val _progress = MutableStateFlow<RuntimeInstaller.Progress?>(null)

    /** 正在进行的安装进度；null 表示没有安装任务。 */
    val progress: StateFlow<RuntimeInstaller.Progress?> = _progress.asStateFlow()

    fun operation(id: RuntimeId = RuntimeId.UBUNTU_NODE): RuntimeInstallOperation? =
        RuntimeInstallOperationStore(store.operationFile(id)).load()

    /** 当前 ABI 的清单（远程优先、内置兜底）；没有对应包时返回 null。 */
    suspend fun manifest(id: RuntimeId = RuntimeId.UBUNTU_NODE): RuntimeManifest? = selectedManifest(manifestSource.loadCandidates(id))

    suspend fun versions(id: RuntimeId = RuntimeId.UBUNTU_NODE, offline: Boolean = false): List<RuntimeVersion> =
        manifestSource.loadCandidates(id, forCatalog = true, offline = offline)
            .flatMap { it.document.versionsOrLegacy() }
            .distinctBy(RuntimeVersion::revision)

    /**
     * 安装（幂等）。返回 Result 里的错误消息可直接展示给用户。
     */
    suspend fun install(id: RuntimeId = RuntimeId.UBUNTU_NODE, serviceRequestId: String? = null): Result<Unit> = lockFor(id).withLock {
        if (store.state(id) is RuntimeState.Ready) return@withLock Result.success(Unit)
        val candidates = manifestSource.loadCandidates(id)
        val manifest = selectedManifest(candidates)
            ?: return@withLock Result.failure(IllegalStateException("这个设备架构没有对应的运行环境包"))
        installResolved(id, manifest, candidates, serviceRequestId = serviceRequestId)
    }

    suspend fun installSelected(id: RuntimeId, revision: String, serviceRequestId: String? = null): Result<Unit> = lockFor(id).withLock {
        if (store.state(id) is RuntimeState.Ready) {
            return@withLock Result.failure(IllegalStateException("请先确认运行环境更新"))
        }
        val candidates = manifestSource.loadCandidates(id)
        val manifest = selectedManifest(candidates, revision)
            ?: return@withLock Result.failure(IllegalArgumentException("清单中没有版本 $revision"))
        installResolved(id, manifest, candidates, serviceRequestId = serviceRequestId)
    }

    suspend fun installCustomUrl(
        id: RuntimeId,
        revision: String,
        url: String,
        sha256: String?,
        serviceRequestId: String? = null,
    ): Result<Unit> = lockFor(id).withLock {
        val candidates = manifestSource.loadCandidates(id)
        val manifest = selectedManifest(candidates, revision)
            ?: return@withLock Result.failure(IllegalArgumentException("清单中没有版本 $revision"))
        if (!RuntimeManifestDocument.isAllowedCustomUrl(url)) {
            return@withLock Result.failure(IllegalArgumentException("自定义来源必须是公开 HTTPS 地址"))
        }
        val normalizedSha = sha256?.trim()?.takeIf(String::isNotEmpty)?.lowercase()
        if (normalizedSha != null && !RuntimeManifestDocument.isValidSha256(normalizedSha)) {
            return@withLock Result.failure(IllegalArgumentException("SHA-256 格式非法"))
        }
        val custom = manifest.copy(
            archive = manifest.archive.copy(sha256 = normalizedSha.orEmpty(), urls = listOf(url)),
            sourceTrust = if (normalizedSha == null) RuntimeSourceTrust.UNVERIFIED else RuntimeSourceTrust.CHECKSUM_PINNED,
        )
        installResolved(
            id,
            custom,
            emptyList(),
            replaceExisting = true,
            serviceRequestId = serviceRequestId,
            origin = RuntimeInstallOrigin.CUSTOM,
        )
    }

    internal suspend fun localVersion(revision: String, sha256: String): RuntimeManifest? =
        manifestSource.localManifest(RuntimeId.UBUNTU_NODE, revision, sha256)

    internal suspend fun permittedUpdates(versions: List<RuntimeVersion>, id: RuntimeId = RuntimeId.UBUNTU_NODE): Set<String> =
        withContext(Dispatchers.IO) {
            val installed = updateBaseline(id) ?: return@withContext emptySet()
            val abi = manifestSource.primaryAbi()
            if (!hasMatchingAbi(id, installed, abi)) return@withContext emptySet()
            val python = hasPython(id, installed)
            val document = RuntimeManifestDocument(id.manifestKey, abi, versions)
            versions.filter { RuntimeUpdatePolicy.permits(installed, python, document.toManifest(it), id, abi) }
                .mapTo(mutableSetOf(), RuntimeVersion::revision)
        }

    suspend fun installFromArchive(
        id: RuntimeId,
        revision: String,
        archiveFile: File,
        serviceRequestId: String? = null,
        expectedSha256: String? = null,
    ): Result<Unit> = lockFor(id).withLock {
        val manifest = manifestSource.localManifest(id, revision, expectedSha256)
            ?: return@withLock Result.failure(IllegalArgumentException("清单中没有版本 $revision"))
        installArchiveResolved(id, manifest, archiveFile, serviceRequestId)
    }

    /**
     * 交给前台服务在后台安装（界面与工具层的推荐入口）。
     *
     * 不直接在当前协程里下 76MB：用户可能随时退出应用，前台服务能把它跑完。
     */
    fun startInstall(id: RuntimeId = RuntimeId.UBUNTU_NODE) {
        RuntimeInstallService.start(context, id)
    }

    internal suspend fun checkForUpdate(id: RuntimeId = RuntimeId.UBUNTU_NODE, selected: RuntimeVersion? = null): RuntimeUpdate? =
        withContext(Dispatchers.IO) {
            if (RuntimeInstallStatus.serviceActive.value || store.state(id) !is RuntimeState.Ready) return@withContext null
            val installed = updateBaseline(id) ?: return@withContext null
            if (installed.origin != null && installed.origin != RuntimeInstallOrigin.OFFICIAL) return@withContext null
            val abi = manifestSource.primaryAbi()
            if (!hasMatchingAbi(id, installed, abi)) return@withContext null
            val candidates = if (selected == null) {
                manifestSource.loadCandidates(id)
            } else {
                val document = RuntimeManifestDocument(id.manifestKey, abi, listOf(selected))
                if (document.validateFor(abi) != ManifestValidation.Valid) return@withContext null
                listOf(ManifestCandidate(document, "settings"))
            }
            if (RuntimeInstallStatus.serviceActive.value || installed != updateBaseline(id)) return@withContext null
            val offer = RuntimeUpdatePolicy.select(installed, hasPython(id, installed), candidates, id, abi) {
                installer.canFitUpdate(it) && manifestSource.hasDownloadableArchive(it)
            }
            offer?.takeIf { !RuntimeInstallStatus.serviceActive.value && installed == updateBaseline(id) }
        }

    internal suspend fun confirmUpdate(update: RuntimeUpdate, id: RuntimeId = RuntimeId.UBUNTU_NODE): Boolean {
        if (_progress.value != null || !RuntimeInstallStatus.tryBeginService()) return false
        return withContext(NonCancellable) {
            val requestId = UUID.randomUUID().toString()
            try {
                val queued = withContext(Dispatchers.IO) {
                    lockFor(id).withLock {
                        if (!isStillEligible(id, update)) return@withLock null
                        installer.queueUpdate(id, update, requestId)
                    }
                }
                if (queued == null) {
                    RuntimeInstallStatus.endService()
                    return@withContext false
                }
                RuntimeInstallService.startConfirmedUpdate(context, id, requestId, queued)
            } catch (error: Exception) {
                RuntimeInstallStatus.endService()
                if (error is CancellationException) throw error
                Logger.w(TAG, "无法保存运行环境更新操作", error)
                false
            }
        }
    }

    internal suspend fun resumeInterruptedUpdate(id: RuntimeId = RuntimeId.UBUNTU_NODE) {
        val pending = withContext(Dispatchers.IO) {
            operation(id)?.takeIf {
                it.kind == RuntimeInstallKind.UPDATE && it.phase.interruptedUpdate
            }
        } ?: return
        RuntimeInstallService.startInterruptedUpdate(context, id, pending.operationId)
    }

    private fun updateBaseline(id: RuntimeId): RuntimeGeneration? {
        val generation = store.installedGeneration(id) ?: return null
        if (generation.origin != null) return generation
        // Older pointers did not record the channel. Preserve it when the published operation still identifies it.
        val previous = operation(id)?.takeIf {
            it.phase == RuntimeInstallPhase.COMPLETED && it.revision == generation.revision &&
                (it.directoryRevision ?: it.revision) == generation.directoryRevision
        } ?: return generation
        val origin = when {
            previous.kind == RuntimeInstallKind.LOCAL_ARCHIVE -> RuntimeInstallOrigin.LOCAL_ARCHIVE
            previous.sourceTrust == RuntimeSourceTrust.UNVERIFIED -> RuntimeInstallOrigin.CUSTOM
            previous.kind == RuntimeInstallKind.DOWNLOAD && previous.manifestCandidates.isEmpty() -> RuntimeInstallOrigin.CUSTOM
            else -> RuntimeInstallOrigin.OFFICIAL
        }
        return generation.copy(origin = origin)
    }

    private fun hasPython(id: RuntimeId, installed: RuntimeGeneration): Boolean =
        PythonRuntime.hasPythonEntrypoint(File(store.dirFor(id), installed.directoryRevision))

    private fun hasMatchingAbi(id: RuntimeId, installed: RuntimeGeneration, abi: String): Boolean = runCatching {
        RuntimeUpdatePolicy.hasTargetNodeAbi(File(store.dirFor(id), installed.directoryRevision), abi)
    }.onFailure { Logger.w(TAG, "无法检查已安装的运行环境架构", it) }.getOrDefault(false)

    private fun isStillEligible(id: RuntimeId, update: RuntimeUpdate): Boolean {
        val installed = store.installedGeneration(id) ?: return false
        val abi = manifestSource.primaryAbi()
        return installed.revision == update.installed.revision && installed.directoryRevision == update.installed.directoryRevision &&
            (installed.origin == null || installed.origin == update.installed.origin) &&
            store.state(id) is RuntimeState.Ready &&
            hasMatchingAbi(id, installed, abi) &&
            RuntimeUpdatePolicy.permits(update.installed, hasPython(id, installed), update.manifest, id, abi)
    }

    /** 卸载并释放空间。 */
    suspend fun uninstall(id: RuntimeId = RuntimeId.UBUNTU_NODE) {
        lockFor(id).withLock {
            store.uninstall(id)
            Logger.i(TAG, "已卸载 ${id.manifestKey}")
        }
    }

    suspend fun rollback(id: RuntimeId = RuntimeId.UBUNTU_NODE): Result<Unit> = lockFor(id).withLock {
        withContext(Dispatchers.IO) {
            store.rollback(id) { rootfs, revision ->
                ProotProbe(context).healthCheck(rootfs, revision, PythonRuntime.hasPythonEntrypoint(rootfs)).healthy
            }.also { RuntimeInstallStatus.refresh(context) }
        }
    }

    suspend fun repair(id: RuntimeId = RuntimeId.UBUNTU_NODE, serviceRequestId: String? = null): Result<Unit> = lockFor(id).withLock {
        val candidates = manifestSource.loadCandidates(id)
        val revision = store.currentRevision(id)
        val manifest = (if (revision == null) selectedManifest(candidates) else selectedManifest(candidates, revision))
            ?: return@withLock Result.failure(IllegalStateException("没有可用于修复的运行环境版本"))
        installResolved(
            id,
            manifest,
            candidates,
            forceRepair = true,
            serviceRequestId = serviceRequestId,
            origin = updateBaseline(id)?.origin ?: RuntimeInstallOrigin.OFFICIAL,
        )
    }

    suspend fun resume(
        id: RuntimeId = RuntimeId.UBUNTU_NODE,
        automatic: Boolean = false,
        serviceRequestId: String? = null,
        expectedUpdateId: String? = null,
    ): Result<Unit> {
        return lockFor(id).withLock {
            val operationStore = RuntimeInstallOperationStore(store.operationFile(id))
            val operation = operationStore.load()?.takeIf { it.runtimeId == id.manifestKey }
                ?: return@withLock Result.failure(IllegalStateException("没有可继续的安装操作"))
            if (expectedUpdateId != null && (operation.kind != RuntimeInstallKind.UPDATE || operation.operationId != expectedUpdateId)) {
                return@withLock Result.failure(IllegalStateException("更新操作已更改"))
            }
            if (store.isCurrentGeneration(id, operation.revision, operation.directoryRevision) &&
                store.state(id) is RuntimeState.Ready
            ) {
                operationStore.recordPublished(operation)
                if (operation.kind == RuntimeInstallKind.UPDATE) store.cleanupUpdateDownload(id, operation.operationId)
                return@withLock Result.success(Unit)
            }
            val canResume = when {
                !automatic -> operation.phase.canResume
                operation.kind == RuntimeInstallKind.UPDATE -> operation.phase.interruptedUpdate
                else -> operation.phase.canResume && operation.phase != RuntimeInstallPhase.CANCELLED
            }
            if (!canResume) {
                return@withLock Result.failure(IllegalStateException(operation.lastError ?: "没有可继续的安装操作"))
            }
            val resumedRequestId = serviceRequestId ?: operation.serviceRequestId
            if (operation.kind == RuntimeInstallKind.UPDATE) {
                val manifest = operation.manifest
                val baseline = operation.updateFrom
                if (manifest == null || baseline == null || !isStillEligible(id, RuntimeUpdate(baseline, manifest))) {
                    operationStore.saveAtomic(
                        operation.copy(
                            phase = RuntimeInstallPhase.FAILED_PERMANENT,
                            updatedAt = System.currentTimeMillis(),
                        ),
                    )
                    return@withLock Result.failure(IllegalStateException("已安装的运行环境已更改，请重新检查更新"))
                }
                return@withLock installResolved(
                    id,
                    manifest,
                    emptyList(),
                    replaceExisting = true,
                    serviceRequestId = resumedRequestId,
                    confirmedUpdate = operation.copy(serviceRequestId = resumedRequestId),
                )
            }
            val manifest = operation.manifest ?: (
                if (operation.isLocalArchive) {
                    manifestSource.localManifest(id, operation.revision, operation.expectedSha256)
                } else {
                    selectedManifest(manifestSource.loadCandidates(id), operation.revision)
                }
                )
                ?: return@withLock Result.failure(IllegalArgumentException("清单中没有版本 ${operation.revision}"))
            if (operation.isLocalArchive) {
                if (manifest.abi != manifestSource.primaryAbi() || manifest.runtimeId != id.manifestKey ||
                    manifest.revision != operation.revision || !RuntimeManifestDocument.isValidSha256(manifest.archive.sha256) ||
                    !operation.expectedSha256.equals(manifest.archive.sha256, ignoreCase = true) ||
                    operation.totalBytes != manifest.archive.sizeBytes
                ) {
                    return@withLock Result.failure(IllegalStateException("原本地归档的信息已变化，请重新选择文件"))
                }
                val localRoot = File(context.filesDir, "runtime/imports").canonicalFile
                val localArchive = File(operation.archivePath).canonicalFile
                if (localArchive.isFile && localArchive.path.startsWith(localRoot.path + File.separator)) {
                    return@withLock installArchiveResolved(id, manifest, localArchive, resumedRequestId)
                }
                return@withLock Result.failure(IllegalStateException("原本地归档已清理，请重新选择文件"))
            }
            val resumedManifest = if (operation.manifest == null) {
                val source = operation.sourceUrl
                if (!RuntimeManifestDocument.isAllowedCustomUrl(source)) {
                    return@withLock Result.failure(IllegalStateException("原下载来源不可用，请重新选择运行环境包"))
                }
                manifest.copy(
                    archive = manifest.archive.copy(
                        sha256 = operation.expectedSha256.orEmpty(),
                        sizeBytes = operation.totalBytes,
                        urls = listOf(source),
                    ),
                    sourceTrust = operation.sourceTrust,
                )
            } else {
                manifest
            }
            installResolved(
                id,
                resumedManifest,
                operation.manifestCandidates,
                forceRepair = operation.kind == RuntimeInstallKind.REPAIR,
                replaceExisting = true,
                serviceRequestId = resumedRequestId,
                origin = operation.origin ?: if (operation.manifestCandidates.isEmpty()) RuntimeInstallOrigin.CUSTOM else RuntimeInstallOrigin.OFFICIAL,
            )
        }
    }

    /** 已安装时占用的字节数（用于设置页展示与空间统计）。 */
    private fun selectedManifest(candidates: List<ManifestCandidate>): RuntimeManifest? {
        val candidate = candidates.firstOrNull() ?: return null
        val version = candidate.document.versionsOrLegacy().firstOrNull() ?: return null
        return candidate.document.toManifest(version)
    }

    private fun selectedManifest(candidates: List<ManifestCandidate>, revision: String): RuntimeManifest? {
        val candidate = candidates.firstOrNull { source ->
            source.document.versionsOrLegacy().any { it.revision == revision }
        } ?: return null
        val version = candidate.document.versionsOrLegacy().firstOrNull { it.revision == revision } ?: return null
        return candidate.document.toManifest(version)
    }

    private suspend fun installResolved(
        id: RuntimeId,
        manifest: RuntimeManifest,
        candidates: List<ManifestCandidate>,
        forceRepair: Boolean = false,
        replaceExisting: Boolean = false,
        serviceRequestId: String? = null,
        origin: RuntimeInstallOrigin = RuntimeInstallOrigin.OFFICIAL,
        confirmedUpdate: RuntimeInstallOperation? = null,
    ): Result<Unit> {
        Logger.i(TAG, "开始安装 ${id.manifestKey} ${manifest.revision}（${manifest.archive.sizeBytes / 1024 / 1024} MB）")
        RuntimeInstallStatus.begin()
        RuntimeInstallStatus.setRevision(manifest.revision)
        val result = try {
            installer.install(
                id,
                manifest,
                candidates,
                forceRepair,
                replaceExisting,
                serviceRequestId,
                origin,
                confirmedUpdate,
            ) { progress ->
                _progress.value = progress
                RuntimeInstallStatus.updateProgress(progress)
            }
        } finally {
            _progress.value = null
            RuntimeInstallStatus.updateProgress(null)
            RuntimeInstallStatus.refresh(context)
        }
        result.onFailure { RuntimeInstallStatus.fail(it.message) }
        return result
    }

    private suspend fun installArchiveResolved(
        id: RuntimeId,
        manifest: RuntimeManifest,
        archiveFile: File,
        serviceRequestId: String?,
    ): Result<Unit> {
        RuntimeInstallStatus.begin()
        RuntimeInstallStatus.setRevision(manifest.revision)
        return try {
            installer.installFromArchive(id, manifest, archiveFile, serviceRequestId) { progress ->
                _progress.value = progress
                RuntimeInstallStatus.updateProgress(progress)
            }.also { result -> result.onFailure { RuntimeInstallStatus.fail(it.message) } }
        } finally {
            _progress.value = null
            RuntimeInstallStatus.updateProgress(null)
            RuntimeInstallStatus.refresh(context)
        }
    }

    private fun lockFor(id: RuntimeId): Mutex = locks.computeIfAbsent(id) { Mutex() }

    private companion object {
        const val TAG = "RuntimeManager"
        val locks = ConcurrentHashMap<RuntimeId, Mutex>()
    }
}

/** 已安装状态（由指针推导，不缓存，避免界面与磁盘不一致）。 */
fun RuntimeManager.state(id: RuntimeId = RuntimeId.UBUNTU_NODE): RuntimeState = store.state(id)

fun RuntimeManager.currentRevision(id: RuntimeId = RuntimeId.UBUNTU_NODE): String? = store.currentRevision(id)

fun RuntimeManager.hasRollbackVersion(id: RuntimeId = RuntimeId.UBUNTU_NODE): Boolean = store.previousRevision(id) != null

fun RuntimeManager.installedBytes(id: RuntimeId = RuntimeId.UBUNTU_NODE): Long =
    (store.state(id) as? RuntimeState.Ready)?.installedBytes ?: 0L
