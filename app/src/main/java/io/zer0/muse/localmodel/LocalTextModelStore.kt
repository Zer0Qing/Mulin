package io.zer0.muse.localmodel

import android.content.Context
import io.zer0.common.AppJson
import io.zer0.common.Logger
import io.zer0.common.ProcessWriteGate
import io.zer0.common.resultOf
import io.zer0.muse.data.AtomicFileStore
import io.zer0.muse.runtime.RuntimeDownloadProgress
import io.zer0.muse.runtime.RuntimeDownloadRequest
import io.zer0.muse.runtime.RuntimeDownloader
import io.zer0.muse.runtime.RuntimeManifest
import io.zer0.muse.runtime.RuntimeVersion
import io.zer0.muse.util.GlobalCoroutineExceptionHandler
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable

internal data class LocalTextModelFiles(val model: File, val tokenizer: File) {
    val totalBytes: Long get() = model.length() + tokenizer.length()
}

internal sealed interface LocalTextModelStatus {
    data object Checking : LocalTextModelStatus
    data class Missing(val savedBytes: Long) : LocalTextModelStatus
    data class Ready(val bytes: Long) : LocalTextModelStatus
    data object PreparingDownload : LocalTextModelStatus
    data class Downloading(
        val bytes: Long,
        val verifying: Boolean,
        val sourceIndex: Int = 0,
        val speedBytesPerSecond: Long = 0,
    ) : LocalTextModelStatus
    data object Pausing : LocalTextModelStatus
    data object Removing : LocalTextModelStatus
    data class NeedsSpace(val bytes: Long, val savedBytes: Long) : LocalTextModelStatus
    data class Failed(val savedBytes: Long) : LocalTextModelStatus
}

internal object LocalTextModelStore {
    const val DISPLAY_NAME = "SmolLM2-135M-Instruct"
    const val MODEL_CARD = "https://huggingface.co/HuggingFaceTB/SmolLM2-135M-Instruct"
    const val REVISION = "a91318be21aeaf0879874faa161dcb40c68847e9"
    const val TOTAL_BYTES = 139_252_537L
    private const val RECEIPT = "verified.json"

    private val modelFile = Asset(
        "onnx/model_quantized.onnx",
        137_147_981L,
        "ecc1a19eece6494e2963cf74f78ace35916e8d0b803168ddd41db00979f18e39",
    )
    private val tokenizerFile = Asset(
        "tokenizer.json",
        2_104_556L,
        "9ca9acddb6525a194ec8ac7a87f24fbba7232a9a15ffa1af0c1224fcd888e47c",
    )
    private val artifacts = listOf(modelFile, tokenizerFile)
    private val downloader = RuntimeDownloader()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO + GlobalCoroutineExceptionHandler)
    private val filesLock = Mutex()
    private val mutableStatus = MutableStateFlow<LocalTextModelStatus>(LocalTextModelStatus.Checking)
    val status = mutableStatus.asStateFlow()
    private var installJob: Job? = null

    suspend fun refresh(context: Context) = withContext(Dispatchers.IO) {
        if (status.value.busy) return@withContext
        filesLock.withLock {
            val directory = root(context)
            val disk = diskStatus(directory)
            mutableStatus.update { current ->
                when {
                    current.busy -> current
                    current is LocalTextModelStatus.Failed && disk is LocalTextModelStatus.Missing ->
                        LocalTextModelStatus.Failed(disk.savedBytes)
                    current is LocalTextModelStatus.NeedsSpace && disk is LocalTextModelStatus.Missing ->
                        missingSpace(directory)?.let { LocalTextModelStatus.NeedsSpace(it, disk.savedBytes) } ?: disk
                    else -> disk
                }
            }
        }
    }

    @Synchronized
    fun start(context: Context) {
        if (installJob != null || status.value is LocalTextModelStatus.Removing) return
        val generation = ProcessWriteGate.generation
        val directory = root(context)
        mutableStatus.value = LocalTextModelStatus.PreparingDownload
        var finalStatus: LocalTextModelStatus? = null
        val worker = scope.launch(start = CoroutineStart.LAZY) {
            finalStatus = try {
                filesLock.withLock { install(directory, generation) }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                Logger.w("LocalTextModel", "Could not install model (${failure.javaClass.simpleName})")
                LocalTextModelStatus.Failed(savedBytes(directory))
            }
        }
        installJob = worker
        worker.invokeOnCompletion {
            synchronized(this) {
                installJob = null
                mutableStatus.value = finalStatus ?: diskStatus(directory)
            }
        }
        worker.start()
    }

    @Synchronized
    fun pause() {
        val worker = installJob ?: return
        mutableStatus.value = LocalTextModelStatus.Pausing
        worker.cancel()
    }

    suspend fun remove(context: Context) {
        val generation = ProcessWriteGate.generation
        val directory = root(context)
        synchronized(this) {
            check(installJob == null && status.value !is LocalTextModelStatus.Removing)
            mutableStatus.value = LocalTextModelStatus.Removing
        }
        withContext(NonCancellable + Dispatchers.IO) {
            try {
                filesLock.withLock {
                    checkWritable(generation)
                    // Delete partial downloads first so a failure there leaves the verified model usable.
                    val partial = artifacts.flatMap { asset -> listOf("${asset.name}.part", "${asset.name}.part.meta") }
                    val names = partial + artifacts.map(Asset::name) + RECEIPT
                    for (name in names) {
                        val target = File(directory, name)
                        if (target.exists()) check(target.delete()) { "Could not remove the local model file" }
                    }
                }
            } finally {
                mutableStatus.value = diskStatus(directory)
            }
        }
    }

    suspend fun <T> withInstalledModel(context: Context, operation: suspend (LocalTextModelFiles) -> T): T =
        filesLock.withLock {
            val files = withContext(Dispatchers.IO) {
                val directory = root(context)
                verifiedFiles(directory) ?: run {
                    mutableStatus.update { current -> if (current.busy) current else LocalTextModelStatus.Missing(savedBytes(directory)) }
                    error("No verified text model is installed")
                }
            }
            operation(files)
        }

    private suspend fun install(directory: File, generation: Long): LocalTextModelStatus {
        checkWritable(generation)
        verifiedFiles(directory)?.let { return LocalTextModelStatus.Ready(it.totalBytes) }
        check(directory.isDirectory || directory.mkdirs())
        missingSpace(directory)?.let { bytes ->
            return LocalTextModelStatus.NeedsSpace(bytes, savedBytes(directory))
        }

        var completed = 0L
        for (asset in artifacts) {
            checkWritable(generation)
            val urls = listOf("$MODEL_CARD/resolve/$REVISION/${asset.path}")
            val version = RuntimeVersion(
                revision = REVISION,
                archive = RuntimeManifest.Archive(asset.name, asset.size, asset.sha256, urls),
                installedBytes = asset.size,
            )
            downloader.download(
                RuntimeDownloadRequest(
                    version = version,
                    destination = File(directory, asset.name),
                    expectedSha256 = asset.sha256,
                    expectedSize = asset.size,
                    sourceUrls = urls,
                    operationId = "local-text-${asset.name}",
                    targetAbi = "any",
                ),
            ) { progress ->
                val downloading = LocalTextModelStatus.Downloading(
                    (completed + progress.downloadedBytes).coerceAtMost(TOTAL_BYTES),
                    progress.phase == RuntimeDownloadProgress.Phase.VERIFYING,
                    progress.sourceIndex,
                    progress.speedBytesPerSecond,
                )
                mutableStatus.update { current -> if (current is LocalTextModelStatus.Pausing) current else downloading }
            }.getOrThrow()
            completed += asset.size
        }
        currentCoroutineContext().ensureActive()
        checkWritable(generation)
        val receipt = Receipt(REVISION, artifacts.associate { it.name to File(directory, it.name).lastModified() })
        AtomicFileStore.writeText(File(directory, RECEIPT), AppJson.encodeToString(Receipt.serializer(), receipt))
        return diskStatus(directory)
    }

    private val LocalTextModelStatus.busy: Boolean
        get() = this is LocalTextModelStatus.PreparingDownload || this is LocalTextModelStatus.Downloading ||
            this is LocalTextModelStatus.Pausing || this is LocalTextModelStatus.Removing

    private fun diskStatus(directory: File): LocalTextModelStatus =
        verifiedFiles(directory)?.let { LocalTextModelStatus.Ready(it.totalBytes) }
            ?: LocalTextModelStatus.Missing(savedBytes(directory))

    private fun savedBytes(directory: File): Long = artifacts.sumOf { asset ->
        File(directory, asset.name).length() + File(directory, "${asset.name}.part").length()
    }

    private fun missingSpace(directory: File): Long? {
        val remaining = artifacts.sumOf { asset ->
            val downloaded = maxOf(File(directory, asset.name).length(), File(directory, "${asset.name}.part").length())
            asset.size - downloaded.coerceAtMost(asset.size)
        }
        return (remaining - directory.usableSpace).takeIf { it > 0 }
    }

    private fun verifiedFiles(directory: File): LocalTextModelFiles? {
        val receiptFile = File(directory, RECEIPT)
        if (!receiptFile.isFile || receiptFile.length() > 4096L) return null
        val receipt = resultOf { AppJson.decodeFromString(Receipt.serializer(), receiptFile.readText()) }.getOrNull() ?: return null
        if (receipt.revision != REVISION) return null
        for (asset in artifacts) {
            val file = File(directory, asset.name)
            if (!file.isFile || file.length() != asset.size || receipt.timestamps[asset.name] != file.lastModified()) return null
        }
        return LocalTextModelFiles(File(directory, modelFile.name), File(directory, tokenizerFile.name))
    }

    private fun checkWritable(generation: Long) {
        check(!ProcessWriteGate.restoring && ProcessWriteGate.generation == generation)
    }

    private fun root(context: Context): File = File(context.applicationContext.noBackupFilesDir, "smollm2-135m")

    private data class Asset(val path: String, val size: Long, val sha256: String) {
        val name: String get() = path.substringAfterLast('/')
    }

    @Serializable
    private data class Receipt(val revision: String, val timestamps: Map<String, Long>)
}
