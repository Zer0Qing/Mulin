package io.zer0.muse.data.`import`

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import io.zer0.ai.core.MessageRole
import io.zer0.ai.core.UIMessage
import io.zer0.common.AppJson
import io.zer0.common.Logger
import io.zer0.muse.R
import io.zer0.muse.data.assistant.AssistantRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import java.io.File
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneOffset
import java.time.format.DateTimeParseException

internal val RIKKA_HISTORY_FILES = setOf("rikka_hub.db", "rikka_hub.db-wal", "rikka_hub.db-shm")
private const val MAX_DESKTOP_JSON_BYTES = 16L * 1024 * 1024

internal suspend fun readRikkaConversationArchive(
    context: Context,
    settingsPath: String,
    entries: Map<String, File>,
    capture: ThirdPartyImportCapture,
): Boolean {
    val archiveRoot = settingsPath.removeSuffix("settings.json")
    val main = entries[archiveRoot + "rikka_hub.db"] ?: return false
    val wal = entries[archiveRoot + "rikka_hub.db-wal"]
    val companion = File(main.path + "-wal")
    try {
        if (wal != null) {
            check(wal.renameTo(companion))
        }
        SQLiteDatabase.openDatabase(main.path, null, SQLiteDatabase.OPEN_READONLY or SQLiteDatabase.NO_LOCALIZED_COLLATORS).use { db ->
            val hasNodes = db.rawQuery("SELECT 1 FROM sqlite_master WHERE type = 'table' AND name = 'message_node'", null)
                .use { it.moveToFirst() }
            val conversations = if (hasNodes) {
                "SELECT id, title, assistant_id FROM ConversationEntity ORDER BY id"
            } else {
                "SELECT id, title, assistant_id, nodes FROM ConversationEntity ORDER BY id"
            }
            db.rawQuery(conversations, null).use { cursor ->
                while (cursor.moveToNext()) {
                    currentCoroutineContext().ensureActive()
                    val id = cursor.getString(0)
                    val title = cursor.getString(1).ifBlank { context.getString(R.string.import_default_session_title) }
                    val assistant = cursor.getString(2)?.let { "rikka_$it" } ?: "default"
                    val messages = if (hasNodes) {
                        db.rawQuery(
                            "SELECT messages, select_index FROM message_node WHERE conversation_id = ? ORDER BY node_index",
                            arrayOf(id),
                        ).use { nodes ->
                            buildList {
                                while (nodes.moveToNext()) {
                                    currentCoroutineContext().ensureActive()
                                    addRikkaMessage(nodes.getString(0), nodes.getInt(1))?.let(::add)
                                }
                            }
                        }
                    } else {
                        val nodes = AppJson.parseToJsonElement(cursor.getString(3)) as? JsonArray
                        nodes.orEmpty().filterIsInstance<JsonObject>().mapNotNull { node ->
                            val options = node["messages"] as? JsonArray
                            val index = (node["selectIndex"] as? JsonPrimitive)?.intOrNull ?: 0
                            (options?.getOrNull(index) as? JsonObject)?.let(::rikkaMessage)
                        }
                    }
                    if (messages.isNotEmpty()) capture.conversation(ConversationImportFormat.Rikka, id, title, assistant, messages)
                }
            }
        }
        return true
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (error: Exception) {
        Logger.w("ThirdPartyConversationFormats", "Could not read history database", error)
        return false
    } finally {
        if (companion.exists() && !companion.delete()) {
            Logger.w("ThirdPartyConversationFormats", "Could not remove temporary history journal")
        }
        val sharedMemory = File(main.path + "-shm")
        if (sharedMemory.exists() && !sharedMemory.delete()) {
            Logger.w("ThirdPartyConversationFormats", "Could not remove temporary history index")
        }
    }
}

private fun addRikkaMessage(raw: String, index: Int): UIMessage? {
    val options = AppJson.parseToJsonElement(raw) as? JsonArray
    return (options?.getOrNull(index) as? JsonObject)?.let(::rikkaMessage)
}

private fun rikkaMessage(raw: JsonObject): UIMessage? {
    val role = conversationRole(raw.text("role")) ?: return null
    val text = (raw["parts"] as? JsonArray).orEmpty().filterIsInstance<JsonObject>()
        .filter { it.text("type").orEmpty().substringAfterLast('.').equals("text", ignoreCase = true) }
        .mapNotNull { it.text("text") }.joinToString("\n")
    if (text.isBlank()) return null
    return UIMessage(role = role, content = text, createdAt = importedTimestamp(raw.text("createdAt")))
}

internal suspend fun readKelivoConversationExport(
    context: Context,
    file: File,
    assistants: AssistantRepository,
    capture: ThirdPartyImportCapture,
) {
    val temp = File.createTempFile("import-kelivo-", ".db", context.cacheDir)
    val coroutine = currentCoroutineContext()
    val assistantIds = assistants.getAll().mapTo(hashSetOf()) { it.id }
    try {
        SQLiteDatabase.openOrCreateDatabase(temp, null).use { spool ->
            spool.execSQL("CREATE TABLE messages (conversation TEXT NOT NULL, payload TEXT NOT NULL)")
            spool.beginTransaction()
            try {
                ImportJsonRecords(file.bufferedReader(), ensureActive = coroutine::ensureActive).use { records ->
                    records.array("messages").filterIsInstance<JsonObject>().forEach { raw ->
                        val id = raw.text("conversationId") ?: return@forEach
                        spool.execSQL("INSERT INTO messages VALUES (?, ?)", arrayOf(id, raw.toString()))
                    }
                }
                spool.execSQL("CREATE INDEX messages_by_conversation ON messages(conversation)")
                spool.setTransactionSuccessful()
            } finally {
                spool.endTransaction()
            }
            ImportJsonRecords(file.bufferedReader(), ensureActive = coroutine::ensureActive).use { records ->
                for (raw in records.array("conversations").filterIsInstance<JsonObject>()) {
                    val id = raw.text("id") ?: continue
                    val title = raw.text("title") ?: context.getString(R.string.import_default_session_title)
                    val mappedAssistant = raw.text("assistantId")?.let { "kelivo_$it" }?.takeIf { it in assistantIds } ?: "default"
                    val messages = spool.rawQuery("SELECT payload FROM messages WHERE conversation = ? ORDER BY rowid", arrayOf(id))
                        .use { values ->
                            buildList {
                                while (values.moveToNext()) {
                                    coroutine.ensureActive()
                                    val message = AppJson.parseToJsonElement(values.getString(0)) as? JsonObject ?: continue
                                    val role = conversationRole(message.text("role")) ?: continue
                                    val content = message.text("content").orEmpty()
                                    add(UIMessage(
                                        role = role,
                                        content = content,
                                        reasoning = message.text("reasoningText"),
                                        createdAt = importedTimestamp(message.text("timestamp")),
                                    ))
                                }
                            }
                        }
                    capture.conversation(ConversationImportFormat.Kelivo, id, title, mappedAssistant, messages)
                }
            }
        }
    } finally {
        if (!SQLiteDatabase.deleteDatabase(temp)) {
            Logger.w("ThirdPartyConversationFormats", "Could not remove temporary message index")
        }
    }
}

internal suspend fun readDesktopConversationExport(
    context: Context,
    file: File,
    capture: ThirdPartyImportCapture,
): ImportResult? {
    if (file.length() > MAX_DESKTOP_JSON_BYTES) return null
    val text = file.readText().removePrefix("\uFEFF")
    if (!text.trimStart().startsWith('{')) return null
    val root = try {
        AppJson.parseToJsonElement(text) as? JsonObject ?: return null
    } catch (error: IllegalArgumentException) {
        Logger.w("ThirdPartyConversationFormats", "Could not recognize desktop export", error)
        return null
    }
    val indexed = jsonObjectOrEncoded(root["indexedDB"]) ?: (root["database"] as? JsonObject) ?: root
    val dexieData = (indexed["data"] as? JsonObject)?.get("data") as? JsonArray
    val dexieTables = dexieData.orEmpty().filterIsInstance<JsonObject>().associate { it.text("tableName") to it["rows"] }
    fun table(name: String): JsonArray? = (indexed[name] ?: dexieTables[name]) as? JsonArray

    val topics = table("topics")
    val isSingleSession = root.text("id") != null && root["messages"] is JsonArray &&
        (root.text("name") != null || root.text("title") != null)
    val sessions = (root["sessions"] as? JsonArray) ?: if (isSingleSession) JsonArray(listOf(root)) else null
    val stored = jsonObjectOrEncoded((root["localStorage"] as? JsonObject)?.get("persist:cherry-studio"))
    val assistantSettings = jsonObjectOrEncoded(stored?.get("assistants"))
    val assistantRecords = (assistantSettings?.get("assistants") as? JsonArray).orEmpty().filterIsInstance<JsonObject>()
    val titledTopics = (assistantRecords + listOfNotNull(assistantSettings?.get("defaultAssistant") as? JsonObject))
        .flatMap { (it["topics"] as? JsonArray).orEmpty().filterIsInstance<JsonObject>() }
        .mapNotNull { topic -> topic.text("id")?.let { id -> topic.text("name")?.let { id to it } } }.toMap()
    val flatMessages by lazy {
        table("messages").orEmpty().filterIsInstance<JsonObject>().groupBy { it.text("topicId") }
    }
    val blocks by lazy {
        (table("message_blocks") ?: table("messageBlocks")).orEmpty().filterIsInstance<JsonObject>()
            .mapNotNull { block -> block.text("id")?.let { it to block } }.toMap()
    }
    val source = if (topics != null) ConversationImportFormat.Cherry else ConversationImportFormat.Chatbox
    if (topics != null || sessions != null) capture.formats += source
    for (topic in (topics ?: sessions).orEmpty().filterIsInstance<JsonObject>()) {
        currentCoroutineContext().ensureActive()
        val id = topic.text("id")
        val title = topic.text("name") ?: topic.text("title") ?: id?.let(titledTopics::get)
            ?: context.getString(R.string.import_default_session_title)
        val nested = (topic["messages"] as? JsonArray).orEmpty().filterIsInstance<JsonObject>()
        val rawMessages = nested.ifEmpty { id?.let(flatMessages::get).orEmpty() }
        val messages = rawMessages.mapNotNull { raw ->
            val role = conversationRole(raw.text("role")) ?: return@mapNotNull null
            val parts = (raw["contentParts"] as? JsonArray).orEmpty().filterIsInstance<JsonObject>()
                .filter { it.text("type") == "text" }.mapNotNull { it.text("text") }
            val blockText = (raw["blocks"] as? JsonArray).orEmpty().mapNotNull { part ->
                val block = (part as? JsonObject) ?: (part as? JsonPrimitive)?.contentOrNull?.let(blocks::get)
                block?.takeIf { it.text("type") in setOf("main_text", "text") }?.text("content")
            }
            val content = raw.text("content") ?: raw.text("text") ?: (parts + blockText).joinToString("\n")
            if (content.isBlank()) return@mapNotNull null
            UIMessage(role = role, content = content, createdAt = importedTimestamp(raw.text("createdAt")))
        }
        if (messages.isNotEmpty()) capture.conversation(source, id, title, "default", messages)
    }
    // The settings-specific parser still validates each provider and rejects duplicate ids on write.
    val providerArray = (root["providers"] as? JsonArray).orEmpty().filterIsInstance<JsonObject>()
    val providerRecords = providerArray.any {
        it.text("apiHost") != null || it.text("endpoint") != null ||
            it.text("apiKey") != null || it["models"] is JsonArray
    } || (root["settings"] as? JsonObject).orEmpty().values.filterIsInstance<JsonObject>().any {
        it.text("apiHost") != null || it.text("endpoint") != null || it.text("apiKey") != null || it["models"] is JsonArray
    }
    val desktopHistory = topics != null || sessions != null
    if (!providerRecords) return if (desktopHistory) ImportResult() else null
    if (!desktopHistory) {
        if (providerArray.any { it.text("type") != null && it.text("baseUrl") != null }) return null
        val mayBeRikkaSettings = providerArray.any {
            ("assistants" in root || it.text("type") != null) && isRikkaHubProviderRecord(it) &&
                it.text("apiHost") == null && it.text("endpoint") == null
        }
        if (mayBeRikkaSettings) {
            val configuration = validateRikkaHubConfiguration(root)
            if (configuration == RikkaHubConfiguration.Malformed ||
                configuration is RikkaHubConfiguration.Ready && configuration.isStandaloneRikkaHubSettings(root)
            ) return null
        }
        capture.formats += ConversationImportFormat.DesktopConfiguration
    }
    capture.desktopConfiguration(JsonObject(root.filterKeys { it == "providers" || it == "settings" }).toString())
    return ImportResult()
}

private fun jsonObjectOrEncoded(value: kotlinx.serialization.json.JsonElement?): JsonObject? = when (value) {
    is JsonObject -> value
    is JsonPrimitive -> {
        try {
            value.contentOrNull?.let { AppJson.parseToJsonElement(it) as? JsonObject }
        } catch (error: IllegalArgumentException) {
            Logger.w("ThirdPartyConversationFormats", "Could not read nested desktop settings")
            null
        }
    }
    is JsonArray, null -> null
}

private fun JsonObject.text(key: String): String? =
    (get(key) as? JsonPrimitive)?.contentOrNull?.takeIf(String::isNotBlank)

private fun conversationRole(raw: String?): MessageRole? {
    if (raw.equals("user", ignoreCase = true) || raw.equals("human", ignoreCase = true)) return MessageRole.USER
    if (raw.equals("assistant", ignoreCase = true)) return MessageRole.ASSISTANT
    // Imported history can contain system directives and tool calls that have no authority here.
    return null
}

private fun importedTimestamp(value: String?): Long {
    if (value == null) return 0
    return value.toLongOrNull() ?: try {
        Instant.parse(value).toEpochMilli()
    } catch (_: DateTimeParseException) {
        try {
            LocalDateTime.parse(value).toInstant(ZoneOffset.UTC).toEpochMilli()
        } catch (_: DateTimeParseException) {
            0L
        }
    }
}
