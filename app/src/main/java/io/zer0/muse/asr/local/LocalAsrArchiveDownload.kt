package io.zer0.muse.asr.local

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.IOException
import java.security.MessageDigest

/** Downloads one pinned artifact, keeping a usable prefix when the request is paused. */
internal suspend fun downloadLocalAsrArchive(
    client: OkHttpClient,
    url: String,
    target: File,
    size: Long,
    sha256: String,
    onBytes: (Long) -> Unit,
    onVerify: () -> Unit,
    beforePublish: () -> Unit = {},
) {
    val part = File(target.parentFile, "${target.name}.part")
    if (part.isFile && part.length() == size) {
        onVerify()
        if (localAsrFileMatches(part, size, sha256)) {
            currentCoroutineContext().ensureActive()
            beforePublish()
            check(part.renameTo(target)) { "Could not publish the verified speech model file" }
            return
        }
        deleteBrokenPart(part)
    }
    val saved = part.takeIf(File::isFile)?.length()?.takeIf { it in 1 until size } ?: 0
    suspend fun transfer(resumeOffset: Long): Boolean {
        currentCoroutineContext().ensureActive()
        val rangeHeader = if (resumeOffset > 0L) "bytes=$resumeOffset-" else null
        val request = Request.Builder().url(url).header("Accept-Encoding", "identity").apply {
            rangeHeader?.let { header("Range", it) }
        }.build()
        val call = client.newCall(request)
        return coroutineScope {
            val transferScope = coroutineContext
            val transfer = async(Dispatchers.IO) {
                try {
                    call.execute().use { response ->
                        val responseUrl = response.request.url
                        if (response.code == 416 && rangeHeader != null && response.request.header("Range") == rangeHeader &&
                            responseUrl.scheme == request.url.scheme && responseUrl.host == request.url.host &&
                            responseUrl.port == request.url.port
                        ) {
                            return@async true
                        }
                        val offset = when (response.code) {
                            200 -> 0L
                            206 -> {
                                val range = response.header("Content-Range")?.let(contentRange::matchEntire)
                                val start = range?.groupValues?.get(1)?.toLongOrNull()
                                val end = range?.groupValues?.get(2)?.toLongOrNull()
                                val total = range?.groupValues?.get(3)?.toLongOrNull()
                                if (resumeOffset == 0L || start != resumeOffset || total != size || end != size - 1L) {
                                    throw IOException("The server returned a different byte range")
                                }
                                resumeOffset
                            }
                            else -> throw IOException("HTTP ${response.code}")
                        }
                        val body = response.body
                        val receivedSize = body.contentLength()
                        if (receivedSize >= 0L && receivedSize != size - offset) throw IOException("Unexpected model download size")
                        var written = offset
                        onBytes(written)
                        java.io.FileOutputStream(part, offset > 0).use { output ->
                            body.byteStream().use { input ->
                                val buffer = ByteArray(64 * 1024)
                                var lastProgress = written
                                while (true) {
                                    currentCoroutineContext().ensureActive()
                                    val count = input.read(buffer)
                                    if (count < 0) break
                                    if (count > size - written) throw IOException("Model download exceeds its declared size")
                                    output.write(buffer, 0, count)
                                    written += count
                                    if (written - lastProgress >= 512 * 1024) {
                                        onBytes(written)
                                        lastProgress = written
                                    }
                                }
                            }
                        }
                        if (written != size) throw IOException("Model download ended early")
                        onBytes(written)
                        false
                    }
                } catch (failure: IOException) {
                    // Closing the call wakes a blocked read. Keep cancellation as the result of a pause.
                    if (call.isCanceled()) transferScope.ensureActive()
                    throw failure
                }
            }
            try {
                transfer.await()
            } finally {
                if (!transfer.isCompleted) call.cancel()
            }
        }
    }

    if (transfer(saved)) transfer(0L)
    onVerify()
    if (!localAsrFileMatches(part, size, sha256)) {
        deleteBrokenPart(part)
        throw IOException("Speech model checksum differs from the expected value")
    }
    currentCoroutineContext().ensureActive()
    beforePublish()
    check(part.renameTo(target)) { "Could not publish the verified speech model file" }
}

internal suspend fun localAsrFileMatches(file: File, size: Long, expectedSha256: String): Boolean {
    val context = currentCoroutineContext()
    return matchesSpeechArtifact(file, size, expectedSha256) { context.ensureActive() }
}

internal fun matchesSpeechArtifact(file: File, size: Long, expectedSha256: String, checkActive: () -> Unit = {}): Boolean {
    if (!file.isFile || file.length() != size) return false
    val digest = MessageDigest.getInstance("SHA-256")
    file.inputStream().use { input ->
        val buffer = ByteArray(64 * 1024)
        while (true) {
            checkActive()
            val count = input.read(buffer)
            if (count < 0) break
            digest.update(buffer, 0, count)
        }
    }
    return digest.digest().joinToString("") { "%02x".format(it) }.equals(expectedSha256, ignoreCase = true)
}

private fun deleteBrokenPart(file: File) {
    if (!file.delete()) throw IOException("Could not remove the failed model download")
}

private val contentRange = Regex("bytes (\\d+)-(\\d+)/(\\d+)", RegexOption.IGNORE_CASE)
