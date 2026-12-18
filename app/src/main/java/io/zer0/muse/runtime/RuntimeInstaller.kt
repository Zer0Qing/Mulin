package io.zer0.muse.runtime

import android.content.Context
import android.os.StatFs
import io.zer0.common.Logger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.net.SocketTimeoutException
import java.util.UUID
import java.util.concurrent.TimeUnit

class RuntimeInstaller(
    private val context: Context,
    private val store: RuntimeStore,
    private val downloader: RuntimeDownloader = RuntimeDownloader(),
    private val operationStore: RuntimeInstallOperationStore = RuntimeInstallOperationStore(store.operationFile()),
) {

    sealed interface Progress {
        data class Downloading(
            val downloaded: Long,
            val total: Long,
            val sourceIndex: Int = 0,
            val speedBytesPerSecond: Long = 0L,
        ) : Progress
        data object Verifying : Progress
        data class Extracting(val writtenBytes: Long) : Progress
        data object SelfCheck : Progress
        data object Done : Progress
    }

    suspend fun install(
        id: RuntimeId,
        manifest: RuntimeManifest,
        manifestCandidates: List<ManifestCandidate> = emptyList(),
        forceRepair: Boolean = false,
        replaceExisting: Boolean = false,
        serviceRequestId: String? = null,
        origin: RuntimeInstallOrigin = RuntimeInstallOrigin.OFFICIAL,
        confirmedUpdate: RuntimeInstallOperation? = null,
        onProgress: (Progress) -> Unit = {},
    ): Result<Unit> = withContext(Dispatchers.IO) {
        var operation = confirmedUpdate
        try {
            cleanupAbandoned(id)
            val current = store.state(id)
            if (!forceRepair && !replaceExisting && current is RuntimeState.Ready && current.revision == manifest.revision) {
                onProgress(Progress.Done)
                return@withContext Result.success(Unit)
            }

            val operationId = confirmedUpdate?.operationId ?: UUID.randomUUID().toString()
            val archiveFile = if (confirmedUpdate != null) {
                store.updateArchive(id, operationId)
            } else {
                val archiveIdentity = runtimeDownloadIdentity(
                    manifest.abi,
                    manifest.archive.sizeBytes,
                    manifest.archive.sha256.takeIf(String::isNotBlank),
                    manifest.archive.urls.firstOrNull().orEmpty(),
                )
                File(store.rootDir(), "${id.manifestKey}-$archiveIdentity.tar.gz")
            }
            val cachedBytes = if (confirmedUpdate == null) {
                0L
            } else {
                maxOf(
                    archiveFile.length(),
                    File(confirmedUpdate.partPath).length(),
                )
            }
            storageFailure(manifest, cachedBytes)?.let { throw it }
            val selected = confirmedUpdate?.copy(attemptCount = confirmedUpdate.attemptCount + 1, lastError = null, cancelReason = null)
                ?: createOperation(id, manifest, operationId, archiveFile, forceRepair, serviceRequestId)
                    .copy(manifestCandidates = manifestCandidates, origin = origin)
            operation = selected.copy(phase = RuntimeInstallPhase.DOWNLOADING, updatedAt = System.currentTimeMillis())
            val replacedUpdate = operationStore.load()?.takeIf { it.kind == RuntimeInstallKind.UPDATE && it.operationId != operationId }
            operationStore.saveAtomic(operation)
            replacedUpdate?.let { store.cleanupUpdateDownload(id, it.operationId) }

            val download = downloader.download(
                RuntimeDownloadRequest(
                    version = versionFor(manifest),
                    destination = archiveFile,
                    expectedSha256 = manifest.archive.sha256.takeIf(String::isNotBlank),
                    expectedSize = manifest.archive.sizeBytes,
                    sourceUrls = manifest.archive.urls,
                    operationId = operationId,
                    targetAbi = manifest.abi,
                    manifestCandidates = manifestCandidates,
                ),
            ) { progress ->
                when (progress.phase) {
                    RuntimeDownloadProgress.Phase.DOWNLOADING -> onProgress(
                        Progress.Downloading(
                            progress.downloadedBytes,
                            progress.totalBytes,
                            progress.sourceIndex,
                            progress.speedBytesPerSecond,
                        ),
                    )
                    RuntimeDownloadProgress.Phase.VERIFYING -> onProgress(Progress.Verifying)
                    RuntimeDownloadProgress.Phase.COMPLETED -> Unit
                }
                val phase = if (progress.phase == RuntimeDownloadProgress.Phase.DOWNLOADING) {
                    RuntimeInstallPhase.DOWNLOADING
                } else {
                    RuntimeInstallPhase.VERIFYING
                }
                operation = operation?.copy(
                    phase = phase,
                    sourceUrl = progress.sourceUrl,
                    sourceIndex = progress.sourceIndex,
                    downloadedBytes = progress.downloadedBytes,
                    totalBytes = progress.totalBytes,
                    updatedAt = System.currentTimeMillis(),
                )
                operation?.let(operationStore::saveAtomic)
            }.getOrElse { error ->
                operation = failedOperation(operation, error)
                operation?.let(operationStore::saveAtomic)
                return@withContext Result.failure(error)
            }

            operation = operation?.copy(
                phase = RuntimeInstallPhase.VERIFYING,
                sourceUrl = download.sourceUrl,
                downloadedBytes = download.bytes,
                totalBytes = download.bytes,
                etag = download.etag,
                lastModified = download.lastModified,
                updatedAt = System.currentTimeMillis(),
            )
            operation?.let(operationStore::saveAtomic)
            installVerifiedArchive(
                id,
                manifest,
                download.archiveFile,
                checkNotNull(operation),
                onProgress,
            ).also { result ->
                if (result.isSuccess) {
                    if (confirmedUpdate != null) {
                        store.cleanupUpdateDownload(id, operationId)
                    } else {
                        download.archiveFile.delete()
                        File(archiveFile.parentFile, archiveFile.name + ".part.meta").delete()
                    }
                }
            }
        } catch (cancelled: CancellationException) {
            operation = operation?.copy(
                phase = RuntimeInstallPhase.CANCELLED,
                cancelReason = "安装协程已取消",
                updatedAt = System.currentTimeMillis(),
            )
            operation?.let(operationStore::saveAtomic)
            throw cancelled
        } catch (error: IOException) {
            operation = failedOperation(operation, error)
            operation?.let(operationStore::saveAtomic)
            Logger.e(TAG, "安装失败: ${error.message}", error)
            Result.failure(error)
        } catch (error: IllegalStateException) {
            operation = failedOperation(operation, error)
            operation?.let(operationStore::saveAtomic)
            Logger.e(TAG, "安装失败: ${error.message}", error)
            Result.failure(error)
        }
    }

    internal fun queueUpdate(id: RuntimeId, update: RuntimeUpdate, requestId: String): String {
        cleanupAbandoned(id)
        val previous = operationStore.load()?.takeIf { it.kind == RuntimeInstallKind.UPDATE }
        if (previous != null && previous.phase.canResume && previous.manifest == update.manifest && previous.updateFrom == update.installed) {
            operationStore.saveAtomic(
                previous.copy(
                    phase = RuntimeInstallPhase.SELECTING,
                    serviceRequestId = requestId,
                    updatedAt = System.currentTimeMillis(),
                ),
            )
            return previous.operationId
        }
        val operationId = UUID.randomUUID().toString()
        val operation = createOperation(
            id,
            update.manifest,
            operationId,
            store.updateArchive(id, operationId),
            false,
            requestId,
        ).copy(kind = RuntimeInstallKind.UPDATE, updateFrom = update.installed, origin = RuntimeInstallOrigin.OFFICIAL, attemptCount = 0)
        operationStore.saveAtomic(operation)
        previous?.let { store.cleanupUpdateDownload(id, it.operationId) }
        return operationId
    }

    private fun versionFor(manifest: RuntimeManifest): RuntimeVersion = RuntimeVersion(
        revision = manifest.revision,
        upstream = manifest.upstream,
        archive = manifest.archive,
        installedBytes = manifest.installedBytes,
        bins = manifest.bins,
        sourceTrust = manifest.sourceTrust,
    )

    private fun createOperation(
        id: RuntimeId,
        manifest: RuntimeManifest,
        operationId: String,
        archiveFile: File,
        forceRepair: Boolean,
        serviceRequestId: String?,
    ): RuntimeInstallOperation {
        val partFile = File(archiveFile.parentFile, archiveFile.name + ".part")
        val previousOperation = operationStore.load()
            ?.takeIf { it.runtimeId == id.manifestKey && it.revision == manifest.revision }
        return RuntimeInstallOperation(
            operationId = operationId,
            runtimeId = id.manifestKey,
            abi = manifest.abi,
            revision = manifest.revision,
            phase = RuntimeInstallPhase.SELECTING,
            sourceTrust = manifest.sourceTrust,
            expectedSha256 = manifest.archive.sha256.takeIf(String::isNotBlank),
            sourceUrl = manifest.archive.urls.firstOrNull().orEmpty(),
            archivePath = archiveFile.absolutePath,
            partPath = partFile.absolutePath,
            downloadedBytes = partFile.takeIf(File::isFile)?.length() ?: 0L,
            totalBytes = manifest.archive.sizeBytes,
            attemptCount = (previousOperation?.attemptCount ?: 0) + 1,
            updatedAt = System.currentTimeMillis(),
            etag = previousOperation?.etag,
            lastModified = previousOperation?.lastModified,
            kind = if (forceRepair) RuntimeInstallKind.REPAIR else RuntimeInstallKind.DOWNLOAD,
            manifest = manifest,
            directoryRevision = "generation-$operationId",
            serviceRequestId = serviceRequestId,
        )
    }

    internal fun canFitUpdate(manifest: RuntimeManifest): Boolean = storageFailure(manifest) == null

    private fun storageFailure(manifest: RuntimeManifest, cachedBytes: Long = 0): IOException? {
        val remainingBytes = manifest.archive.sizeBytes - cachedBytes.coerceIn(0L, manifest.archive.sizeBytes)
        if (manifest.installedBytes > Long.MAX_VALUE - remainingBytes - SPACE_MARGIN_BYTES) {
            return IOException("运行环境包超出可用存储空间")
        }
        val need = manifest.installedBytes + remainingBytes + SPACE_MARGIN_BYTES
        val available = availableBytes(store.rootDir())
        return if (available < need) {
            IOException("存储空间不足：需要约 ${need / MB} MB，可用 ${available.coerceAtLeast(0) / MB} MB")
        } else {
            null
        }
    }

    suspend fun installFromArchive(
        id: RuntimeId,
        manifest: RuntimeManifest,
        archiveFile: File,
        serviceRequestId: String? = null,
        onProgress: (Progress) -> Unit = {},
    ): Result<Unit> = withContext(Dispatchers.IO) {
        cleanupAbandoned(id)
        val operationId = UUID.randomUUID().toString()
        val operation = RuntimeInstallOperation(
            operationId = operationId,
            runtimeId = id.manifestKey,
            abi = manifest.abi,
            revision = manifest.revision,
            phase = RuntimeInstallPhase.VERIFYING,
            sourceTrust = manifest.sourceTrust,
            expectedSha256 = manifest.archive.sha256.takeIf(String::isNotBlank),
            sourceUrl = "local-file",
            archivePath = archiveFile.absolutePath,
            totalBytes = archiveFile.length(),
            updatedAt = System.currentTimeMillis(),
            kind = RuntimeInstallKind.LOCAL_ARCHIVE,
            manifest = manifest,
            directoryRevision = "generation-$operationId",
            serviceRequestId = serviceRequestId,
            origin = RuntimeInstallOrigin.LOCAL_ARCHIVE,
        )
        val replacedUpdate = operationStore.load()?.takeIf { it.kind == RuntimeInstallKind.UPDATE }
        operationStore.saveAtomic(operation)
        replacedUpdate?.let { store.cleanupUpdateDownload(id, it.operationId) }
        onProgress(Progress.Verifying)
        val verificationStart = System.nanoTime()
        val verification = try {
            downloader.verifyArchive(archiveFile, manifest.archive.sizeBytes, manifest.archive.sha256)
        } catch (cancelled: CancellationException) {
            operationStore.saveAtomic(operation.copy(phase = RuntimeInstallPhase.CANCELLED, updatedAt = System.currentTimeMillis()))
            throw cancelled
        } catch (error: IOException) {
            operationStore.saveAtomic(operation.copy(phase = RuntimeInstallPhase.FAILED_RETRYABLE, lastError = error.message))
            return@withContext Result.failure(error)
        }
        logTiming("Imported archive verification", verificationStart)
        verification.exceptionOrNull()?.let { error ->
            val failed = operation.copy(
                phase = RuntimeInstallPhase.FAILED_PERMANENT,
                lastError = error.message ?: error.javaClass.simpleName,
                updatedAt = System.currentTimeMillis(),
            )
            operationStore.saveAtomic(failed)
            store.releaseImport(archiveFile.absolutePath, failed)
            return@withContext Result.failure(error)
        }
        storageFailure(manifest, archiveFile.length())?.let { error ->
            operationStore.saveAtomic(operation.copy(phase = RuntimeInstallPhase.FAILED_RETRYABLE, lastError = error.message))
            return@withContext Result.failure(error)
        }
        installVerifiedArchive(id, manifest, archiveFile, operation, onProgress)
    }

    private fun cleanupAbandoned(id: RuntimeId) {
        operationStore.load()?.directoryRevision?.let { store.cleanupGeneration(id, it) }
    }

    private suspend fun installVerifiedArchive(
        id: RuntimeId,
        manifest: RuntimeManifest,
        archiveFile: File,
        initialOperation: RuntimeInstallOperation,
        onProgress: (Progress) -> Unit,
    ): Result<Unit> = withContext(Dispatchers.IO) {
        var operation = initialOperation
        val directoryRevision = checkNotNull(initialOperation.directoryRevision)
        val staging = File(store.dirFor(id), directoryRevision)
        try {
            currentCoroutineContext().ensureActive()
            operation = operation.copy(phase = RuntimeInstallPhase.EXTRACTING, updatedAt = System.currentTimeMillis())
            operationStore.saveAtomic(operation)
            onProgress(Progress.Extracting(0))
            if (!staging.mkdirs()) throw IOException("无法创建运行环境暂存目录")
            val installContext = currentCoroutineContext()
            val extractionStart = System.nanoTime()
            TarGzExtractor.extract(archiveFile, staging) { written ->
                installContext.ensureActive()
                onProgress(Progress.Extracting(written))
            }
            currentCoroutineContext().ensureActive()

            logTiming("Runtime extraction", extractionStart)
            if (operation.kind == RuntimeInstallKind.UPDATE && !RuntimeUpdatePolicy.hasTargetNodeAbi(staging, manifest.abi)) {
                throw RuntimeInstallException("运行环境包架构不匹配", RuntimeFailureKind.ABI)
            }
            operation = operation.copy(phase = RuntimeInstallPhase.SELF_CHECKING, updatedAt = System.currentTimeMillis())
            operationStore.saveAtomic(operation)
            onProgress(Progress.SelfCheck)
            val initializationStart = System.nanoTime()
            val keepPython = (operation.kind == RuntimeInstallKind.UPDATE || operation.kind == RuntimeInstallKind.REPAIR) &&
                store.installedGeneration(id)?.let {
                    PythonRuntime.hasPythonEntrypoint(File(store.dirFor(id), it.directoryRevision))
                } == true
            val health = ProotProbe(context).healthCheck(
                staging,
                manifest.revision,
                requiresPython = keepPython || !manifest.upstream["python"].isNullOrBlank() || PythonRuntime.hasPythonEntrypoint(staging),
            )
            if (!health.healthy) {
                throw RuntimeInstallException(
                    message = "运行环境自检失败: ${health.failureKind}: ${health.stderrTail}",
                    failureKind = health.failureKind ?: RuntimeFailureKind.SELF_CHECK,
                )
            }

            val installedHealth = store.healthAt(id, directoryRevision, manifest.revision)
            if (installedHealth is RuntimeHealth.Broken) {
                throw RuntimeInstallException(
                    "切换前完整性检查失败: ${installedHealth.missingPaths.joinToString()}",
                    RuntimeFailureKind.BROKEN,
                )
            }

            currentCoroutineContext().ensureActive()
            operation = operation.copy(phase = RuntimeInstallPhase.SWITCHING, updatedAt = System.currentTimeMillis())
            operationStore.saveAtomic(operation)
            store.publish(id, manifest.revision, manifest.installedBytes, directoryRevision, operation.origin)
            logTiming("Runtime initialization and activation", initializationStart)
            operationStore.recordPublished(operation)
            onProgress(Progress.Done)
            Logger.i(TAG, "${id.manifestKey} 安装完成，node=${health.nodeVersion}, npm=${health.npmVersion}")
            Result.success(Unit)
        } catch (cancelled: CancellationException) {
            operation = operation.copy(
                phase = RuntimeInstallPhase.CANCELLED,
                cancelReason = "安装协程已取消",
                updatedAt = System.currentTimeMillis(),
            )
            operationStore.saveAtomic(operation)
            throw cancelled
        } catch (error: Exception) {
            failedOperation(operation, error)?.let(operationStore::saveAtomic)
            Logger.e(TAG, "运行环境解包或切换失败: ${error.message}", error)
            Result.failure(error)
        } finally {
            store.cleanupGeneration(id, directoryRevision)
        }
    }

    private fun logTiming(stage: String, start: Long) {
        Logger.i(TAG, "$stage: ${TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start)} ms")
    }

    private fun failedOperation(operation: RuntimeInstallOperation?, error: Throwable): RuntimeInstallOperation? {
        val phase = when (error) {
            is SocketTimeoutException, is IOException -> RuntimeInstallPhase.FAILED_RETRYABLE
            else -> RuntimeInstallPhase.FAILED_PERMANENT
        }
        return operation?.copy(
            phase = phase,
            lastError = error.message ?: error.javaClass.simpleName,
            updatedAt = System.currentTimeMillis(),
        )
    }

    private fun availableBytes(dir: File): Long = runCatching {
        StatFs(dir.absolutePath).availableBytes
    }.getOrDefault(-1L)

    private class RuntimeInstallException(
        message: String,
        val failureKind: RuntimeFailureKind,
    ) : IllegalStateException(message)

    private companion object {
        const val TAG = "RuntimeInstaller"
        const val MB = 1024L * 1024L
        const val SPACE_MARGIN_BYTES = 64L * MB
    }
}
