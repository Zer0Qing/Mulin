package io.zer0.muse.connector

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.OpenableColumns
import io.zer0.common.AppJson
import io.zer0.common.Logger
import io.zer0.common.resultOf
import io.zer0.muse.R
import io.zer0.muse.data.AtomicFileStore
import io.zer0.muse.data.SettingsRepository
import io.zer0.muse.data.assistant.AssistantRepository
import io.zer0.muse.data.session.SessionRepository
import io.zer0.muse.tools.ToolExecutionContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import org.koin.core.context.GlobalContext
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.security.MessageDigest
import java.util.UUID

@Serializable
internal data class ConnectorFileGrant(
    val id: String,
    val owner: ConnectorOwner,
    val name: String,
    val uri: String,
    val digest: String,
)

internal data class ConnectorFileSelection(val uri: Uri, val name: String, val digest: String)

@Serializable
internal enum class ConnectorAuditStatus { SUCCESS, DENIED, FAILED, UNCONFIRMED }

@Serializable
internal data class ConnectorAuditEntry(
    val connectorId: String,
    val at: Long,
    val status: ConnectorAuditStatus,
    val method: String,
    val spaceId: String? = null,
    val resourceLabel: String? = null,
)

@Serializable
internal data class ConnectorAccessSnapshot(
    val files: List<ConnectorFileGrant> = emptyList(),
    val audit: List<ConnectorAuditEntry> = emptyList(),
)

internal class ConnectorAccessStore(private val context: Context) {
    private val file = File(context.noBackupFilesDir, "connector_access.json")
    private val resolver = context.contentResolver
    private val sessions get() = GlobalContext.get().get<SessionRepository>()
    private val settings get() = GlobalContext.get().get<SettingsRepository>()
    private val assistants get() = GlobalContext.get().get<AssistantRepository>()
    val changes = updates.asStateFlow()

    suspend fun validOwner(execution: ToolExecutionContext?): ConnectorOwner? {
        val owner = ConnectorOwner.fromExecution(execution) ?: return null
        return resultOf {
            val session = sessions.getSessionById(owner.sessionId)
            if (session != null && owner.matches(session) && isActive(owner) && execution?.mayExecute?.invoke() != false) {
                owner.copy(sessionCreatedAt = session.createdAt)
            } else {
                null
            }
        }
            .onError { _, error -> Logger.w(TAG, "Unable to check connector scope: ${error?.javaClass?.simpleName}") }
            .getOrNull()
    }

    private suspend fun isActive(owner: ConnectorOwner): Boolean =
        settings.currentSpaceIdFlow.first() == owner.spaceId && owner.matches(sessions.getSessionById(owner.sessionId)) &&
            assistants.getById(owner.assistantId)?.enabled == true

    suspend fun snapshot(): ConnectorAccessSnapshot = withContext(Dispatchers.IO) {
        lock.withLock { load() }
    }

    suspend fun inspect(uri: Uri): ConnectorFileSelection = withContext(Dispatchers.IO) {
        require(uri.scheme == "content")
        val name = resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
            if (cursor.moveToFirst()) cursor.getString(0) else null
        }?.takeIf(String::isNotBlank) ?: context.getString(R.string.ui107_connectors_unnamed_file)
        ConnectorFileSelection(uri, name.take(200), digest(readBytes(uri)))
    }

    suspend fun grant(owner: ConnectorOwner, selection: ConnectorFileSelection) = withContext(Dispatchers.IO) {
        check(owner.sessionCreatedAt != null && isActive(owner))
        check(digest(readBytes(selection.uri)) == selection.digest)
        lock.withLock {
            val before = load()
            val existing = before.files.firstOrNull { it.owner == owner && it.uri == selection.uri.toString() }
            if (existing?.digest == selection.digest && hasReadGrant(selection.uri)) return@withLock
            val remaining = before.files.filterNot { it.id == existing?.id }
            check(remaining.size < MAX_FILES)
            resolver.takePersistableUriPermission(selection.uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
            val grant = ConnectorFileGrant(
                id = "$LOCAL_PREFIX${UUID.randomUUID()}",
                owner = owner,
                name = selection.name,
                uri = selection.uri.toString(),
                digest = selection.digest,
            )
            save(before.copy(files = remaining + grant))
        }
    }

    suspend fun revoke(id: String) = withContext(Dispatchers.IO) {
        lock.withLock {
            val before = load()
            val remaining = before.files.filterNot { it.id == id }
            if (remaining.size != before.files.size) save(before.copy(files = remaining))
        }
    }

    suspend fun readFile(id: String, owner: ConnectorOwner?): Pair<String, ConnectorAuditStatus> {
        val grant = snapshot().files.firstOrNull { it.id == id && it.owner == owner }
            ?: return message(R.string.ui107_connectors_scope_denied) to ConnectorAuditStatus.DENIED
        val bytes = resultOf { withContext(Dispatchers.IO) {
            val uri = Uri.parse(grant.uri)
            check(hasReadGrant(uri))
            readBytes(uri)
        } }.onError { _, error ->
            Logger.w(TAG, "Selected connector file is unavailable: ${error?.javaClass?.simpleName}")
        }.getOrNull()
        if (bytes == null || digest(bytes) != grant.digest) {
            return message(R.string.ui107_connectors_file_changed) to ConnectorAuditStatus.FAILED
        }
        return utf8(bytes) to ConnectorAuditStatus.SUCCESS
    }

    suspend fun isReadCurrent(id: String, owner: ConnectorOwner?, execution: ToolExecutionContext?): Boolean =
        owner != null && validOwner(execution) == owner && snapshot().files.any { it.id == id && it.owner == owner }

    suspend fun record(
        connectorId: String,
        status: ConnectorAuditStatus,
        method: String,
        owner: ConnectorOwner?,
        localGrantId: String? = null,
        documentId: String? = null,
    ) = withContext(Dispatchers.IO) {
        resultOf {
            lock.withLock {
                val before = load()
                val localName = if (localGrantId == null || owner == null) null else
                    before.files.firstOrNull { it.id == localGrantId && it.owner == owner }?.name
                val entry = ConnectorAuditEntry(connectorId, System.currentTimeMillis(), status, method, owner?.spaceId, localName ?: documentId)
                save(before.copy(audit = (listOf(entry) + before.audit).take(MAX_AUDIT)))
            }
        }.onError { _, error ->
            Logger.w(TAG, "Connector call history write failed: ${error?.javaClass?.simpleName}")
        }
        Unit
    }

    fun message(id: Int): String = context.getString(id)

    private fun hasReadGrant(uri: Uri): Boolean = resolver.persistedUriPermissions.any { it.uri == uri && it.isReadPermission }

    private fun readBytes(uri: Uri): ByteArray {
        val input = resolver.openInputStream(uri) ?: throw IOException("Document provider returned no stream")
        return input.use {
            val bytes = ByteArrayOutputStream()
            val buffer = ByteArray(8192)
            while (true) {
                val count = it.read(buffer)
                if (count < 0) break
                require(bytes.size() + count <= MAX_BYTES)
                bytes.write(buffer, 0, count)
            }
            bytes.toByteArray().also { data -> utf8(data) }
        }
    }

    private fun utf8(bytes: ByteArray): String = Charsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString().also {
        require('\u0000' !in it)
    }

    private fun load(): ConnectorAccessSnapshot =
        if (file.exists()) AppJson.decodeFromString(ConnectorAccessSnapshot.serializer(), file.readText()) else ConnectorAccessSnapshot()

    private fun save(snapshot: ConnectorAccessSnapshot) {
        AtomicFileStore.writeText(file, AppJson.encodeToString(ConnectorAccessSnapshot.serializer(), snapshot))
        updates.value++
    }

    companion object {
        const val LOCAL_PREFIX = "local:"
        const val LOCAL_AUDIT_ID = "local"
        private const val TAG = "ConnectorAccess"
        private const val MAX_FILES = 100
        private const val MAX_AUDIT = 100
        private const val MAX_BYTES = 256 * 1024
        private val lock = Mutex()
        private val updates = MutableStateFlow(0L)

        private fun digest(data: ByteArray): String =
            MessageDigest.getInstance("SHA-256").digest(data).joinToString("") { "%02x".format(it) }
    }
}
