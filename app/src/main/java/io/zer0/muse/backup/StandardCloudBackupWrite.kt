package io.zer0.muse.backup

import io.zer0.common.Hashing
import io.zer0.common.Logger
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okio.BufferedSink
import java.io.File
import java.io.IOException
import java.io.InterruptedIOException
import java.net.ProtocolException
import java.net.SocketTimeoutException
import javax.net.ssl.SSLException

internal enum class StandardCloudBackupWrite {
    ACKNOWLEDGED,
    NO_RESPONSE,
    REJECTED,
}

internal fun matchesStandardBackupCopy(readBack: File, expectedBytes: Long, expectedSha256: String): Boolean =
    readBack.length() == expectedBytes && Hashing.sha256Hex(readBack) == expectedSha256

internal suspend fun executeStandardBackupPut(client: OkHttpClient, request: Request): StandardCloudBackupWrite {
    val operation = currentCoroutineContext()
    operation.ensureActive()
    val original = requireNotNull(request.body)
    val singleWrite = object : RequestBody() {
        override fun contentType() = original.contentType()
        override fun contentLength() = original.contentLength()
        override fun isOneShot() = true
        override fun writeTo(sink: BufferedSink) = original.writeTo(sink)
    }
    val call = client.newCall(request.newBuilder().put(singleWrite).build())
    val receipt = try {
        call.execute().use { response ->
            when (response.code) {
                200, 201, 204 -> StandardCloudBackupWrite.ACKNOWLEDGED
                else -> {
                    Logger.w("CloudBackup", "Backup PUT rejected: HTTP ${response.code}")
                    StandardCloudBackupWrite.REJECTED
                }
            }
        }
    } catch (failure: IOException) {
        operation.ensureActive()
        Logger.w("CloudBackup", "Backup PUT did not return a response: ${failure.javaClass.simpleName}")
        if (call.isCanceled() || Thread.currentThread().isInterrupted || failure is SSLException || failure is ProtocolException ||
            (failure is InterruptedIOException && failure !is SocketTimeoutException)
        ) {
            StandardCloudBackupWrite.REJECTED
        } else {
            StandardCloudBackupWrite.NO_RESPONSE
        }
    }
    operation.ensureActive()
    return receipt
}
