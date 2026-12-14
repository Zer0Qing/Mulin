package io.zer0.muse.data.`import`

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import io.zer0.ai.core.UIMessage
import io.zer0.common.AppJson
import io.zer0.common.Logger
import io.zer0.common.ProcessWriteGate
import io.zer0.muse.data.SettingsRepository
import io.zer0.muse.data.assistant.AssistantRepository
import io.zer0.muse.data.session.MuseDb
import io.zer0.muse.data.session.SessionEntity
import io.zer0.muse.data.session.SessionRepository
import io.zer0.muse.importer.ConfigImporter
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.security.MessageDigest
import java.util.Locale
import java.util.UUID

internal enum class ConversationImportFormat { ChatGpt, Claude, DeepSeek, Rikka, Kelivo, Cherry, Chatbox, DesktopConfiguration }
internal enum class ConversationImportConflict { New, SameTitle, AlreadyImported }
internal enum class ConversationImportPolicy { KeepCopy, Skip }

internal data class ReviewedConversation(
    val id: String,
    val title: String,
    val assistantId: String,
    val messageCount: Int,
)

internal data class ConversationImportRow(
    val conversation: ReviewedConversation,
    val assistantName: String,
    val conflict: ConversationImportConflict,
    val matchingSessionIds: Set<String>,
)

internal enum class ImportConfigurationKind { Provider, Assistant }

internal data class ConversationImportPreview(
    val uri: Uri,
    val name: String?,
    val size: Long,
    val digest: List<Byte>,
    val generation: Long,
    val rows: List<ConversationImportRow>,
    val configurationKinds: Set<ImportConfigurationKind>,
    val diagnostics: ImportResult,
    val formats: Set<ConversationImportFormat>,
    val duplicatesInFile: Int,
) {
    val hasConfiguration: Boolean get() = configurationKinds.isNotEmpty()
}

internal sealed interface ConversationImportOutcome {
    data class Changed(val preview: ConversationImportPreview) : ConversationImportOutcome
    data class Finished(
        val sessions: Int,
        val messages: Long,
        val copies: Int,
        val skipped: Int,
        val diagnostics: ImportResult,
        val providerResult: ConfigImporter.Result?,
    ) : ConversationImportOutcome
}

internal class ThirdPartyImportReview(
    private val context: Context,
    private val settings: SettingsRepository,
    private val assistants: AssistantRepository,
    private val sessions: SessionRepository,
    private val database: MuseDb,
    private val configImporter: ConfigImporter,
) {
    suspend fun preview(uri: Uri): ConversationImportPreview = withContext(Dispatchers.IO) {
        ThirdPartyImportCapture(context.cacheDir).use { capture ->
            val diagnostics = ThirdPartyImporter.readFromUri(context, uri, settings, assistants, sessions, capture)
            capture.toPreview(uri, documentName(uri), diagnostics)
        }
    }

    suspend fun execute(
        reviewed: ConversationImportPreview,
        selected: Set<String>,
        policy: ConversationImportPolicy,
        includeConfiguration: Boolean,
        copyTitle: (String, Int) -> String,
    ): ConversationImportOutcome = withContext(Dispatchers.IO) {
        val selectedRows = reviewed.rows.filter { it.conversation.id in selected }
        require(selectedRows.size == selected.size && selectedRows.none { it.conflict == ConversationImportConflict.AlreadyImported })
        require(!includeConfiguration || reviewed.hasConfiguration)
        require(selected.isNotEmpty() || includeConfiguration)
        val proposed = planConversationImport(selectedRows, policy)
        val applicable = proposed.rows
        ThirdPartyImportCapture(context.cacheDir, applicable.mapTo(hashSetOf()) { it.conversation.id }).use { capture ->
            val diagnostics = ThirdPartyImporter.readFromUri(context, reviewed.uri, settings, assistants, sessions, capture)
            check(!capture.payloadFailed)
            sessions.importConversations {
                val latest = capture.toPreview(reviewed.uri, reviewed.name, diagnostics)
                if (!reviewed.samePlan(latest, selected)) {
                    return@importConversations ConversationImportOutcome.Changed(latest)
                }
                val titles = sessions.observeAllSessions().first().filter(SessionEntity::countsForImportConflict)
                    .mapTo(hashSetOf()) { normalizedImportTitle(it.title) }
                val reserved = applicable.mapTo(hashSetOf()) { normalizedImportTitle(it.conversation.title) }
                var messages = 0L
                var copies = 0
                for (row in applicable) {
                    currentCoroutineContext().ensureActive()
                    val entry = row.conversation
                    check(sessions.getSessionById(entry.id) == null)
                    val title = nextImportTitle(entry.title, titles, reserved, copyTitle)
                    if (title != entry.title) copies++
                    val now = System.currentTimeMillis()
                    database.sessionDao().insert(
                        SessionEntity(
                            id = entry.id,
                            title = title,
                            assistantId = entry.assistantId,
                            createdAt = now,
                            updatedAt = now,
                            warmupPending = true,
                        ),
                    )
                    val appended = capture.replay(entry.id) { message -> sessions.appendImportedMessage(entry.id, message) }
                    check(appended == entry.messageCount)
                    messages += appended
                }
                ConversationImportOutcome.Finished(applicable.size, messages, copies, selected.size - applicable.size, diagnostics, null)
            }.let { outcome ->
                if (outcome is ConversationImportOutcome.Finished && includeConfiguration) {
                    // Configuration uses its own stores. A failure there must not hide an already committed history.
                    try {
                        check(!ProcessWriteGate.restoring && ProcessWriteGate.generation == reviewed.generation)
                        val config = capture.configuration?.invoke()
                        val desktop = capture.desktopConfiguration?.let { configImporter.importFromJson(it) }
                        val withConfig = if (config == null) diagnostics else diagnostics.copy(
                            providersImported = config.providersImported,
                            assistantsImported = config.assistantsImported,
                            errors = diagnostics.errors + config.errors,
                            configurationConflictsSkipped = config.configurationConflictsSkipped,
                        )
                        outcome.copy(diagnostics = withConfig, providerResult = desktop)
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (error: Exception) {
                        Logger.w("ThirdPartyImportReview", "Could not import selected configuration", error)
                        outcome.copy(diagnostics = diagnostics.copy(
                            errors = diagnostics.errors + context.getString(io.zer0.muse.R.string.backup_import_failed),
                        ))
                    }
                } else {
                    outcome
                }
            }
        }
    }

    private fun documentName(uri: Uri): String? = try {
        context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
            ?.use { cursor -> if (cursor.moveToFirst()) cursor.getString(0) else null }
    } catch (error: Exception) {
        Logger.w("ThirdPartyImportReview", "Could not read document metadata", error)
        null
    }

    private suspend fun ThirdPartyImportCapture.toPreview(uri: Uri, name: String?, diagnostics: ImportResult): ConversationImportPreview {
        val available = assistants.getAll()
        val byId = available.associateBy { it.id }
        val default = byId["default"] ?: available.firstOrNull()
        val local = sessions.observeAllSessions().first()
        val imported = local.mapTo(hashSetOf()) { it.id }
        val titles = local.filter(SessionEntity::countsForImportConflict).groupBy { normalizedImportTitle(it.title) }
        val rows = entries.values.map { entry ->
            val assistant = byId[entry.assistantId] ?: default
            val matches = titles[normalizedImportTitle(entry.title)].orEmpty().mapTo(hashSetOf()) { it.id }
            ConversationImportRow(
                conversation = entry.copy(assistantId = assistant?.id ?: "default"),
                assistantName = assistant?.name.orEmpty(),
                conflict = when {
                    entry.id in imported -> ConversationImportConflict.AlreadyImported
                    matches.isNotEmpty() -> ConversationImportConflict.SameTitle
                    else -> ConversationImportConflict.New
                },
                matchingSessionIds = matches,
            )
        }
        return ConversationImportPreview(
            uri = uri,
            name = name,
            size = size,
            digest = digest,
            generation = ProcessWriteGate.generation,
            rows = rows,
            configurationKinds = configurationKinds.toSet(),
            diagnostics = diagnostics,
            formats = formats.toSet(),
            duplicatesInFile = duplicates,
        )
    }
}

internal data class ConversationImportPlan(
    val rows: List<ConversationImportRow>,
    val repeated: Set<String>,
    val conflictCount: Int,
)

internal fun planConversationImport(
    selected: List<ConversationImportRow>,
    policy: ConversationImportPolicy,
): ConversationImportPlan {
    val seen = hashSetOf<String>()
    val repeated = hashSetOf<String>()
    var conflictCount = 0
    val applicable = selected.filter { row ->
        val collisionInSelection = !seen.add(normalizedImportTitle(row.conversation.title))
        if (collisionInSelection) repeated += row.conversation.id
        val conflict = row.conflict == ConversationImportConflict.SameTitle || collisionInSelection
        if (conflict) conflictCount++
        !conflict || policy == ConversationImportPolicy.KeepCopy
    }
    return ConversationImportPlan(applicable, repeated, conflictCount)
}

private fun SessionEntity.countsForImportConflict(): Boolean =
    deletedAt == null && !isAgentSession && !isMiniPhone && !externalA2aSession &&
        folderId != io.zer0.muse.data.session.CARD_FAVORITE_SESSION_MARKER

internal fun ConversationImportPreview.samePlan(latest: ConversationImportPreview, selected: Set<String>): Boolean =
    generation == latest.generation && digest.isNotEmpty() && digest == latest.digest &&
        configurationKinds == latest.configurationKinds &&
        diagnostics == latest.diagnostics && formats == latest.formats &&
        rows.filter { it.conversation.id in selected } == latest.rows.filter { it.conversation.id in selected }

internal fun normalizedImportTitle(title: String): String = title.trim().lowercase(Locale.ROOT)

internal fun nextImportTitle(
    title: String,
    occupied: MutableSet<String>,
    reserved: Set<String>,
    copyTitle: (String, Int) -> String,
): String {
    if (occupied.add(normalizedImportTitle(title))) return title
    var number = 1
    while (true) {
        val candidate = copyTitle(title, number++)
        val normalized = normalizedImportTitle(candidate)
        if (normalized !in reserved && occupied.add(normalized)) return candidate
    }
}

internal class ThirdPartyImportCapture(
    private val cacheDir: File,
    private val selected: Set<String> = emptySet(),
) : AutoCloseable {
    val entries = linkedMapOf<String, ReviewedConversation>()
    val formats = linkedSetOf<ConversationImportFormat>()
    private data class Payload(val offset: Long, val messageCount: Int)

    private val payloads = mutableMapOf<String, Payload>()
    private var spoolFile: File? = null
    private var spool: RandomAccessFile? = null
    var digest: List<Byte> = emptyList()
        private set
    var size: Long = 0
        private set
    var payloadFailed = false
        private set
    var duplicates = 0
        private set
    var configuration: (suspend () -> ImportResult)? = null
        private set
    var desktopConfiguration: String? = null
        private set
    val configurationKinds = linkedSetOf<ImportConfigurationKind>()

    fun fileRead(digest: ByteArray, size: Long) {
        this.digest = digest.toList()
        this.size = size
    }

    fun configuration(kinds: Set<ImportConfigurationKind>, writer: suspend () -> ImportResult) {
        configurationKinds += kinds
        configuration = writer
    }

    fun desktopConfiguration(text: String) {
        configurationKinds += ImportConfigurationKind.Provider
        desktopConfiguration = text
    }

    suspend fun conversation(source: ConversationImportFormat, sourceId: String?, title: String, assistantId: String, messages: List<UIMessage>) {
        formats += source
        val id = reviewedConversationId(source.name, sourceId, title, messages)
        if (entries.putIfAbsent(id, ReviewedConversation(id, title, assistantId, messages.size)) != null) {
            duplicates++
            return
        }
        if (id !in selected) return
        try {
            val target = spool ?: openSpool()
            val offset = target.filePointer
            for (message in messages) {
                currentCoroutineContext().ensureActive()
                val bytes = AppJson.encodeToString(UIMessage.serializer(), message).toByteArray(Charsets.UTF_8)
                target.writeInt(bytes.size)
                target.write(bytes)
            }
            payloads[id] = Payload(offset, messages.size)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            payloadFailed = true
            throw error
        }
    }

    private fun openSpool(): RandomAccessFile {
        val file = File.createTempFile("import-conversations-", ".tmp", cacheDir)
        spoolFile = file
        val handle = RandomAccessFile(file, "rw")
        spool = handle
        // An unlinked file stays available through the open descriptor and is reclaimed on process exit.
        if (file.delete()) spoolFile = null
        return handle
    }

    suspend fun replay(id: String, append: suspend (UIMessage) -> Unit): Int {
        val payload = requireNotNull(payloads[id])
        val source = requireNotNull(spool)
        source.seek(payload.offset)
        repeat(payload.messageCount) {
            currentCoroutineContext().ensureActive()
            val bytes = ByteArray(source.readInt())
            source.readFully(bytes)
            append(AppJson.decodeFromString(UIMessage.serializer(), bytes.toString(Charsets.UTF_8)))
        }
        return payload.messageCount
    }

    override fun close() {
        try {
            spool?.close()
        } catch (error: java.io.IOException) {
            Logger.w("ThirdPartyImportReview", "Could not close temporary import payload", error)
        } finally {
            val file = spoolFile
            if (file != null && !file.delete()) Logger.w("ThirdPartyImportReview", "Could not remove temporary import payload")
        }
    }
}

internal fun reviewedConversationId(source: String, sourceId: String?, title: String, messages: List<UIMessage>): String {
    val digest = MessageDigest.getInstance("SHA-256")
    fun field(value: String) {
        val bytes = value.toByteArray(Charsets.UTF_8)
        digest.update(ByteBuffer.allocate(Int.SIZE_BYTES).putInt(bytes.size).array())
        digest.update(bytes)
    }
    field("mulin-third-party-conversation-v1")
    field(source)
    field(sourceId.orEmpty())
    if (sourceId.isNullOrBlank()) field(title)
    messages.forEach { message ->
        field(message.role.name)
        field(message.content)
        field(message.reasoning.orEmpty())
        field(message.createdAt.toString())
    }
    val identity = ByteBuffer.wrap(digest.digest())
    return UUID(identity.long, identity.long).toString()
}
