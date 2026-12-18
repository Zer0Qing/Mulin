package io.zer0.muse.asr.local

import android.content.Context
import io.zer0.ai.core.ProxyProvider
import io.zer0.common.Logger
import io.zer0.common.ProcessWriteGate
import io.zer0.muse.asr.AsrConstants
import io.zer0.muse.data.AtomicFileStore
import io.zer0.muse.runtime.DownloadRouteProbe
import io.zer0.muse.util.GlobalCoroutineExceptionHandler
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
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import java.io.File
import java.io.IOException
import java.util.concurrent.TimeUnit

internal object LocalModelDownloader {
    private const val TAG = "LocalModelDownloader"

    private const val BASE_URL =
        "https://www.modelscope.cn/models/pengzhendong/sherpa-onnx-sense-voice-zh-en-ja-ko-yue/" +
            "resolve/73eca47697f980daa3d16112404174b6b950b514/"

    private const val FALLBACK_BASE_URL =
        "https://huggingface.co/csukuangfj/sherpa-onnx-sense-voice-zh-en-ja-ko-yue-2024-07-17/" +
            "resolve/2365baeacb507f821a0c8120fcee3d484dba7a07/"

    const val MODEL_SHA256 = "c71f0ce00bec95b07744e116345e33d8cbbe08cef896382cf907bf4b51a2cd51"
    const val TOKENS_SHA256 = "f449eb28dc567533d7fa59be34e2abca8784f771850c78a47fb731a31429a1dc"
    const val MODEL_BYTES = 239_233_841L
    const val TOKENS_BYTES = 315_894L

    const val TOTAL_BYTES = MODEL_BYTES + TOKENS_BYTES

    private data class Artifact(val name: String, val bytes: Long, val hash: String)

    private val artifacts = listOf(
        Artifact(LocalModelStore.MODEL_FILE, MODEL_BYTES, MODEL_SHA256),
        Artifact(LocalModelStore.TOKENS_FILE, TOKENS_BYTES, TOKENS_SHA256),
    )
    private val client = ProxyProvider.applyTo(OkHttpClient.Builder())
        .connectTimeout(AsrConstants.CONNECT_TIMEOUT_SEC, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .build()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO + GlobalCoroutineExceptionHandler)
    private val mutableState = MutableStateFlow<DownloadState>(DownloadState.Idle)
    val state = mutableState.asStateFlow()
    private var job: Job? = null

    @Synchronized
    fun start(context: Context, allowFallback: Boolean = true) {
        if (job != null || mutableState.value == DownloadState.Deleting) return
        val appContext = context.applicationContext
        val generation = ProcessWriteGate.generation
        mutableState.value = DownloadState.Preparing
        var outcome: DownloadState? = null
        val worker = scope.launch(start = CoroutineStart.LAZY) {
            outcome = try {
                install(appContext, allowFallback, generation)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                Logger.w(TAG, "Could not finish downloading the speech model", failure)
                DownloadState.Failed
            } finally {
                LocalModelStoreBridge.refresh()
            }
        }
        job = worker
        worker.invokeOnCompletion { cause ->
            synchronized(this) {
                job = null
                mutableState.value = outcome ?: if (cause is CancellationException) DownloadState.Paused else DownloadState.Failed
            }
        }
        worker.start()
    }

    @Synchronized
    fun pause() {
        val worker = job ?: return
        mutableState.value = DownloadState.Pausing
        worker.cancel()
    }

    suspend fun delete(context: Context): Boolean {
        val generation = ProcessWriteGate.generation
        synchronized(this) {
            if (job != null || mutableState.value == DownloadState.Deleting) return false
            mutableState.value = DownloadState.Deleting
        }
        return withContext(Dispatchers.IO + NonCancellable) {
            try {
                checkWritable(generation)
                LocalModelStore.delete(context)
            } finally {
                mutableState.value = DownloadState.Idle
            }
        }
    }

    private suspend fun install(context: Context, allowFallback: Boolean, generation: Long): DownloadState {
        checkWritable(generation)
        val directory = LocalModelStore.modelDir(context)
        check(directory.isDirectory || directory.mkdirs())
        LocalModelStore.verifyFiles(context)
        val missingSpace = LocalModelStore.remainingBytes(context) - directory.usableSpace
        if (missingSpace > 0) return DownloadState.NeedsSpace(missingSpace)

        var completed = 0L
        for (artifact in artifacts) {
            checkWritable(generation)
            val target = File(directory, artifact.name)
            if (target.isFile && target.length() == artifact.bytes) {
                publishProgress(DownloadState.Verifying(completed + artifact.bytes))
            }
            if (!localAsrFileMatches(target, artifact.bytes, artifact.hash)) {
                downloadArtifact(artifact, target, completed, generation, allowFallback)
            }
            completed += artifact.bytes
        }
        return if (LocalModelStore.verifyFiles(context)) DownloadState.Done else DownloadState.Failed
    }

    private suspend fun downloadArtifact(artifact: Artifact, target: File, completed: Long, generation: Long, allowFallback: Boolean) {
        val sources = if (allowFallback) listOf(BASE_URL, FALLBACK_BASE_URL) else listOf(BASE_URL)
        val part = File(target.parentFile, "${target.name}.part")
        val sourceFile = File(target.parentFile, "${target.name}.part.source")
        val savedBase = if (part.isFile) {
            if (sourceFile.isFile) sourceFile.readText() else BASE_URL
        } else {
            null
        }
        val urls = DownloadRouteProbe.order(
            sources.map { it + artifact.name },
            artifact.bytes,
            savedBase?.let { it + artifact.name },
        )
        var previousBase = savedBase
        urls.forEachIndexed { index, url ->
            checkWritable(generation)
            val base = url.removeSuffix(artifact.name)
            if (previousBase != base && part.isFile && !part.delete()) {
                throw IOException("Could not clear the previous speech model route")
            }
            AtomicFileStore.writeText(sourceFile, base)
            previousBase = base
            try {
                val beganAt = System.nanoTime()
                var initial = -1L
                downloadLocalAsrArchive(
                    client = client,
                    url = url,
                    target = target,
                    size = artifact.bytes,
                    sha256 = artifact.hash,
                    onBytes = { published ->
                        if (initial < 0L) initial = published
                        val elapsed = (System.nanoTime() - beganAt).coerceAtLeast(1L)
                        val speed = ((published - initial).toDouble() * 1_000_000_000L / elapsed).toLong()
                        publishProgress(DownloadState.Downloading(completed + published, index, speed))
                    },
                    onVerify = { publishProgress(DownloadState.Verifying(completed + artifact.bytes)) },
                    beforePublish = { checkWritable(generation) },
                )
                java.nio.file.Files.deleteIfExists(sourceFile.toPath())
                return
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                if (index == urls.lastIndex) throw failure
                Logger.w(TAG, "Speech model route ${index + 1} failed", failure)
            }
        }
    }

    private fun publishProgress(progress: DownloadState) {
        mutableState.update { current -> if (current is DownloadState.Pausing) current else progress }
    }

    private fun checkWritable(generation: Long) {
        if (ProcessWriteGate.restoring || ProcessWriteGate.generation != generation) {
            throw IOException("Speech model files are unavailable during restore")
        }
    }

    sealed interface DownloadState {
        data object Idle : DownloadState
        data object Preparing : DownloadState
        data class Downloading(
            val bytesDone: Long,
            val sourceIndex: Int = 0,
            val speedBytesPerSecond: Long = 0,
        ) : DownloadState
        data class Verifying(val bytesDone: Long) : DownloadState
        data object Pausing : DownloadState
        data object Paused : DownloadState
        data object Deleting : DownloadState
        data object Done : DownloadState
        data object Failed : DownloadState
        data class NeedsSpace(val bytes: Long) : DownloadState
    }
}
