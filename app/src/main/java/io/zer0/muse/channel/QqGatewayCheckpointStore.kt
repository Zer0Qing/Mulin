package io.zer0.muse.channel

import io.zer0.common.AppJson
import io.zer0.common.Logger
import io.zer0.muse.data.AtomicFileStore
import io.zer0.muse.data.SecureKeyStore
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.Serializable
import java.io.File
import java.security.MessageDigest

@Serializable
internal data class QqGatewayCheckpoint(val sessionId: String, val sequence: Long)

internal class QqGatewayCheckpointStore(private val dataDir: File) {
    suspend fun read(replyScope: String): QqGatewayCheckpoint? {
        val path = pathFor(replyScope)
        if (!path.isFile) return null
        return try {
            val stored = SecureKeyStore.decryptOrNull(path.readText()) ?: return null
            AppJson.decodeFromString(QqGatewayCheckpoint.serializer(), stored).takeIf { it.sessionId.isNotBlank() && it.sequence > 0 }
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            Logger.w(TAG, "Could not read gateway checkpoint (${error.javaClass.simpleName})")
            null
        }
    }

    suspend fun write(replyScope: String, checkpoint: QqGatewayCheckpoint) {
        val json = AppJson.encodeToString(QqGatewayCheckpoint.serializer(), checkpoint)
        AtomicFileStore.writeText(pathFor(replyScope), SecureKeyStore.encrypt(json))
    }

    fun clear(replyScope: String) {
        val path = pathFor(replyScope)
        if (path.exists() && !path.delete()) Logger.w(TAG, "Could not remove invalid gateway checkpoint")
    }

    private fun pathFor(replyScope: String): File {
        val key = MessageDigest.getInstance("SHA-256").digest(replyScope.encodeToByteArray())
            .joinToString("") { "%02x".format(it) }
        return File(dataDir, "qq_gateway_$key.json")
    }

    private companion object {
        const val TAG = "QqGateway"
    }
}
