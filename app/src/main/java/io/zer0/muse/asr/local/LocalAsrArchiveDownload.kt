package io.zer0.muse.asr.local

import java.io.File
import java.io.IOException
import java.security.MessageDigest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import okhttp3.OkHttpClient
import okhttp3.Request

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
    val request = Request.Builder().url(url).header("Accept-Encoding", "identity").apply {
        if (saved > 0) header("Range", "bytes=$saved-")
    }.build()
    val call = client.newCall(request)
    coroutineScope {
        val transfer = async(Dispatchers.IO) {
            call.execute().use { response ->
                val offset = when (response.code) {
                    200 -> 0L
                    206 -> {
                        val range = response.header("Content-Range")?.let(contentRange::matchEntire)
                        val start = range?.groupValues?.get(1)?.toLongOrNull()
                        val end = range?.groupValues?.get(2)?.toLongOrNull()
                        val total = range?.groupValues?.get(3)?.toLongOrNull()
                        if (saved == 0L || start != saved || total != size || end != size - 1L) {
                            throw IOException("The server returned a different byte range")
                        }
                        saved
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
            }
        }
        try {
            transfer.await()
        } finally {
            call.cancel()
        }
    }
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
    if (!file.isFile || file.length() != size) return false
    val digest = MessageDigest.getInstance("SHA-256")
    file.inputStream().use { input ->
        val buffer = ByteArray(64 * 1024)
        while (true) {
            currentCoroutineContext().ensureActive()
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
