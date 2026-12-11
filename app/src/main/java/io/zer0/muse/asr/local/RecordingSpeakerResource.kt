package io.zer0.muse.asr.local

import android.content.Context
import io.zer0.common.Logger
import io.zer0.muse.runtime.RuntimeDownloadProgress
import io.zer0.muse.runtime.RuntimeDownloadRequest
import io.zer0.muse.runtime.RuntimeDownloader
import io.zer0.muse.runtime.RuntimeManifest
import io.zer0.muse.runtime.RuntimeVersion
import io.zer0.muse.util.GlobalCoroutineExceptionHandler
import java.io.File
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

internal object RecordingSpeakerResource {
    private const val TAG = "RecordingSpeaker"
    const val BYTES = 28_281_165L
    private const val NAME = "3dspeaker_speech_campplus_sv_zh_en_16k-common_advanced.onnx"
    private const val SHA256 = "53cab20ba8f2eb2f6e2d89ecc18e88ef3222169b61b4419cbc13666744a4574b"
    private val sources = listOf("https://github.com/k2-fsa/sherpa-onnx/releases/download/speaker-recongition-models/$NAME")
    private val version = RuntimeVersion(
        revision = "campplus-zh-en-v1",
        archive = RuntimeManifest.Archive(NAME, BYTES, SHA256, sources),
        installedBytes = BYTES,
    )
    private val downloader = RuntimeDownloader()
    private val files = Mutex()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO + GlobalCoroutineExceptionHandler)
    private var job: Job? = null

    sealed interface Operation {
        data object Idle : Operation
        data class Downloading(
            val bytes: Long,
            val sourceIndex: Int = 0,
            val speedBytesPerSecond: Long = 0,
        ) : Operation
        data object Verifying : Operation
        data object Pausing : Operation
        data object Removing : Operation
        data object DownloadFailed : Operation
        data object RemoveFailed : Operation
    }

    data class Status(
        val ready: Boolean = false,
        val hasFiles: Boolean = false,
        val partialBytes: Long = 0L,
        val operation: Operation = Operation.Idle,
    )

    private val mutableStatus = MutableStateFlow(Status())
    val status = mutableStatus.asStateFlow()

    suspend fun refresh(context: Context) = withContext(Dispatchers.IO) {
        // The active file operation publishes its final state. Opening a screen should not wait for a download.
        if (!files.tryLock()) return@withContext
        try {
            refreshStatus(target(context))
        } finally {
            files.unlock()
        }
    }

    fun install(context: Context) = startOperation(
        context,
        Operation.Downloading(status.value.partialBytes),
        Operation.DownloadFailed,
    ) { target ->
        downloader.download(
            RuntimeDownloadRequest(
                version = version,
                destination = target,
                expectedSha256 = SHA256,
                expectedSize = BYTES,
                sourceUrls = sources,
                operationId = "recording-speaker-model",
                targetAbi = "any",
            ),
            ::publishProgress,
        ).getOrThrow()
    }

    @Synchronized
    fun pause() {
        val worker = job ?: return
        if (status.value.operation !is Operation.Downloading) return
        setOperation(Operation.Pausing)
        // Disconnecting a blocking HTTP read can take time.
        scope.launch { worker.cancel() }
    }

    fun remove(context: Context) = startOperation(context, Operation.Removing, Operation.RemoveFailed) { target ->
        // Preserve the installed model if clearing the download files fails.
        for (file in downloadFiles(target)) {
            if (file.exists()) check(file.delete()) { "Could not remove the speaker model file" }
        }
    }

    @Synchronized
    private fun startOperation(
        context: Context,
        initial: Operation,
        failure: Operation,
        action: suspend (File) -> Unit,
    ) {
        if (job != null) return
        val appContext = context.applicationContext
        setOperation(initial)
        var outcome: Operation = Operation.Idle
        val worker = scope.launch(start = CoroutineStart.LAZY) {
            files.withLock {
                val target = target(appContext)
                try {
                    action(target)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (error: Exception) {
                    Logger.w(TAG, "Speaker model operation failed (${error.javaClass.simpleName})")
                    outcome = failure
                } finally {
                    withContext(NonCancellable) { refreshStatus(target) }
                }
            }
        }
        job = worker
        worker.invokeOnCompletion { cause ->
            synchronized(this) {
                job = null
                setOperation(if (cause == null || cause is CancellationException) outcome else failure)
            }
        }
        worker.start()
    }

    private fun publishProgress(progress: RuntimeDownloadProgress) {
        val operation = when (progress.phase) {
            RuntimeDownloadProgress.Phase.DOWNLOADING -> Operation.Downloading(
                progress.downloadedBytes.coerceIn(0L, BYTES), progress.sourceIndex, progress.speedBytesPerSecond,
            )
            RuntimeDownloadProgress.Phase.VERIFYING, RuntimeDownloadProgress.Phase.COMPLETED -> Operation.Verifying
        }
        mutableStatus.update {
            if (it.operation == Operation.Pausing) it else it.copy(operation = operation)
        }
    }

    suspend fun open(context: Context): RecordingSpeakerModel = files.withLock {
        val target = target(context)
        check(refreshStatus(target)) { "A verified speaker model is required" }
        RecordingSpeakerModel(target)
    }

    private suspend fun refreshStatus(target: File): Boolean {
        val ready = try {
            localAsrFileMatches(target, BYTES, SHA256)
        } catch (error: IOException) {
            Logger.w(TAG, "Could not verify the speaker model (${error.javaClass.simpleName})")
            false
        }
        val hasFiles = downloadFiles(target).any(File::exists)
        val part = partialDownload(target)
        val partialBytes = if (part.isFile) part.length().takeIf { it <= BYTES } ?: 0L else 0L
        mutableStatus.update { it.copy(ready = ready, hasFiles = hasFiles, partialBytes = partialBytes) }
        return ready
    }

    private fun setOperation(operation: Operation) = mutableStatus.update { it.copy(operation = operation) }

    private fun downloadFiles(target: File): List<File> =
        listOf(File(target.parentFile, "$NAME.part.meta"), partialDownload(target), target)

    private fun partialDownload(target: File): File = File(target.parentFile, "$NAME.part")

    private fun target(context: Context): File = File(context.applicationContext.noBackupFilesDir, "recording-speakers/$NAME")
}
