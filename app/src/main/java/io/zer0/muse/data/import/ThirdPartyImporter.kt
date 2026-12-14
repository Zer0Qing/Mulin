package io.zer0.muse.data.`import`

import android.content.Context
import android.net.Uri
import io.zer0.ai.core.MessageRole
import io.zer0.ai.core.Model
import io.zer0.ai.core.ModelAbility
import io.zer0.ai.core.ProviderConfig
import io.zer0.ai.core.ProviderType
import io.zer0.ai.core.UIMessage
import io.zer0.common.AppJson
import io.zer0.common.Logger
import io.zer0.muse.R
import io.zer0.muse.data.SettingsRepository
import io.zer0.muse.data.assistant.AssistantEntity
import io.zer0.muse.data.assistant.AssistantRepository
import io.zer0.muse.data.session.SessionRepository
import io.zer0.muse.util.copyZipEntryWithLimit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.floatOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.File
import java.io.StringReader
import java.security.MessageDigest
import java.util.zip.CRC32
import java.util.zip.CheckedInputStream
import java.util.zip.ZipFile
import kotlin.uuid.Uuid

/**
 * v1.61-A: 第三方数据导入结果。
 */
// i18n 已评估(结构重构暂缓)— errors: List<String> 的填充已全部改用
// context.getString(R.string.import_error_* / import_default_*),用户可见消息已本地化。
// 进一步将 List<String> 改为 List<Int>(资源 ID)需同步改 ImportResult 结构 + UI 调用方
// + 含参消息的 String.format,改动跨文件且含动态参数(e.message / skippedMessages),
// 风险较大,暂缓。i18n 目标已达成,仅结构偏好延后。
data class ImportResult(
    val providersImported: Int = 0,
    val assistantsImported: Int = 0,
    val conversationsImported: Int = 0,
    val messagesImported: Int = 0,
    val errors: List<String> = emptyList(),
    val rikkaHubHistoryNotImported: Boolean = false,
    val configurationConflictsSkipped: Int = 0,
    val rikkaHubConfigurationMalformed: Boolean = false,
)

/**
 * v1.61-A: 第三方数据导入器。
 * 支持 RikkaHub 和 Kelivo 两种备份格式。
 */
object ThirdPartyImporter {

    private const val TAG = "ThirdPartyImporter"

    private const val MAX_TOTAL_SIZE = 4L * 1024 * 1024 * 1024
    private const val MAX_SINGLE_FILE = 1L * 1024 * 1024 * 1024
    private const val MAX_FILE_COUNT = 100000
    private const val MAX_SETTINGS_BYTES = 4L * 1024 * 1024
    private const val MIN_FREE_SPACE = 16L * 1024 * 1024

    /**
     * v2.4.6: ChatGPT 新版导出将会话分片为 conversations-000.json / conversations-001.json ...
     * 匹配该命名(用于 zip 解包白名单与分片合并)。
     */
    private val CONVERSATIONS_SHARD_REGEX = Regex("conversations-\\d+\\.json", RegexOption.IGNORE_CASE)

    /** DeepSeek 官方导出的入口文件（含 export_format_version）。 */
    private const val DEEPSEEK_MANIFEST = "manifest.json"

    /** DeepSeek 官方导出的会话索引（标题、置顶、时间）。 */
    private const val DEEPSEEK_INDEX = "chat_session_index.json"

    /** DeepSeek 会话文件所在目录前缀。 */
    private const val DEEPSEEK_SESSION_PREFIX = "chat_sessions/"

    /**
     * 自动检测备份格式并导入。
     * @param backupUri SAF URI(backup_*.zip / kelivo_backup_*.zip / ChatGPT conversations.json)
     */
    suspend fun importFromUri(
        context: Context,
        uri: Uri,
        settings: SettingsRepository,
        assistantRepo: AssistantRepository,
        sessionRepo: SessionRepository,
    ): ImportResult = readFromUri(context, uri, settings, assistantRepo, sessionRepo)

    internal suspend fun readFromUri(
        context: Context,
        uri: Uri,
        settings: SettingsRepository,
        assistantRepo: AssistantRepository,
        sessionRepo: SessionRepository,
        review: ThirdPartyImportCapture? = null,
    ): ImportResult = withContext(Dispatchers.IO) {
        val ctx = context
        val digest = review?.let { MessageDigest.getInstance("SHA-256") }

        // 流式复制到缓存文件,避免 readBytes() 把整个文件一次性读进内存导致 OOM。
        val tempFile = java.io.File.createTempFile("import_", ".tmp", context.cacheDir)
        try {
            val input = context.contentResolver.openInputStream(uri)
                ?: run {
                    tempFile.delete()
                    return@withContext ImportResult(
                        errors = listOf(context.getString(R.string.import_error_read_file_failed)),
                    )
                }
            input.use { source ->
                tempFile.outputStream().buffered().use { output ->
                    val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
                    var bytes = 0L
                    while (true) {
                        currentCoroutineContext().ensureActive()
                        val count = source.read(buffer)
                        if (count < 0) break
                        bytes += count
                        check(bytes <= MAX_TOTAL_SIZE && context.cacheDir.usableSpace >= MIN_FREE_SPACE + count) {
                            "导入文件过大或缓存空间不足"
                        }
                        digest?.update(buffer, 0, count)
                        output.write(buffer, 0, count)
                    }
                }
            }
        } catch (e: CancellationException) {
            tempFile.delete()
            throw e
        } catch (e: Exception) {
            Logger.w(TAG, "无法读取导入文件", e)
            tempFile.delete()
            return@withContext ImportResult(errors = listOf(context.getString(R.string.import_error_read_file_failed)))
        }

        if (digest != null) review?.fileRead(digest.digest(), tempFile.length())
        if (!isZipFile(tempFile)) {
            return@withContext try {
                importJsonFile(ctx, tempFile, settings, assistantRepo, sessionRepo, review)
            } finally {
                tempFile.delete()
            }
        }

        val archivePaths = mutableListOf<String>()
        val extracted = mutableMapOf<String, java.io.File>()
        var totalSize = 0L
        try {
            ZipFile(tempFile).use { zip ->
                check(zip.size() <= MAX_FILE_COUNT) { "压缩包条目太多" }
                for (entry in zip.entries()) {
                    currentCoroutineContext().ensureActive()
                    val name = entry.name
                    if (entry.isDirectory || name.startsWith("/") || name.split('/').any { it == ".." }) continue
                    archivePaths.add(name)
                    val baseName = name.substringAfterLast('/')
                    val keep = baseName == "settings.json" || baseName == "chats.json" ||
                        baseName.endsWith("conversations.json") || CONVERSATIONS_SHARD_REGEX.matches(baseName) ||
                        name == DEEPSEEK_MANIFEST || name == DEEPSEEK_INDEX || DEEPSEEK_SESSION_PREFIX in name ||
                        (review != null && (baseName in RIKKA_HISTORY_FILES || baseName == "data.json"))
                    if (!keep) continue
                    val maxBytes = minOf(
                        if (baseName == "settings.json") MAX_SETTINGS_BYTES else MAX_SINGLE_FILE,
                        MAX_TOTAL_SIZE - totalSize,
                        context.cacheDir.usableSpace - MIN_FREE_SPACE,
                    )
                    check(maxBytes >= 0 && entry.size <= maxBytes) { "解压内容过大或缓存空间不足" }
                    val tmp = File.createTempFile("import-entry-", ".tmp", context.cacheDir)
                    try {
                        zip.getInputStream(entry).use { source ->
                            val input = if (baseName == "settings.json" || review != null) CheckedInputStream(source, CRC32()) else source
                            tmp.outputStream().buffered().use { output ->
                                totalSize += copyZipEntryWithLimit(input, output, maxBytes, baseName)
                            }
                            if (input is CheckedInputStream) {
                                check(input.checksum.value == entry.crc) {
                                    ctx.getString(R.string.import_error_parse_failed)
                                }
                            }
                        }
                        check(review == null || name !in extracted) { ctx.getString(R.string.import_error_parse_failed) }
                        extracted.put(name, tmp)?.delete()
                    } catch (error: Exception) {
                        tmp.delete()
                        throw error
                    }
                }
            }
        } catch (cancelled: CancellationException) {
            extracted.values.forEach { it.delete() }
            throw cancelled
        } catch (e: IllegalStateException) {
            Logger.w(TAG, "解压终止: ${e.message}")
            extracted.values.forEach { it.delete() }
            tempFile.delete()
            return@withContext ImportResult(errors = listOf(e.message ?: context.getString(R.string.import_error_unzip_size_exceeded)))
        } catch (e: Exception) {
            Logger.w(TAG, "无法解压文件", e)
            extracted.values.forEach { it.delete() }
            tempFile.delete()
            return@withContext ImportResult(errors = listOf(context.getString(R.string.import_error_unzip_failed, e.message)))
        } finally {
            tempFile.delete()
        }

        // 判断格式:
        //  - ChatGPT 导出: conversations.json(顶层数组或 {conversations: [...]})或新版分片 conversations-000.json ...
        //  - Kelivo: chats.json + settings.json
        //  - RikkaHub: settings.json(且无 chats.json)
        // key 现在是完整路径，这里按文件名取，兼容旧的根目录布局。
        fun byBaseName(base: String): java.io.File? = extracted.entries.firstOrNull { it.key == base || it.key.endsWith("/" + base) }?.value
        val settingsPath = extracted.keys.firstOrNull { it.substringAfterLast('/') == "settings.json" }
        val settingsFile = settingsPath?.let(extracted::get)
        val chatsFile = byBaseName("chats.json")
        val hasChats = chatsFile != null
        // v2.4.6: 收集所有 conversations 文件(含分片),按名称排序(conversations.json 优先,分片次之)合并
        val conversationFiles = extracted.entries
            .filter {
                val base = it.key.substringAfterLast('/')
                base == "conversations.json" || base.endsWith("conversations.json") ||
                    CONVERSATIONS_SHARD_REGEX.matches(base)
            }
            .sortedBy { it.key }
            .map { it.value }

        try {
            // DeepSeek 官方导出：有 manifest.json + chat_sessions/*.json。
            // 放在最前判断——它的文件组合与其他格式不重叠，先认出来最省事。
            val deepSeekSessions = extracted.entries
                .filter {
                    (it.key.startsWith(DEEPSEEK_SESSION_PREFIX) || "/$DEEPSEEK_SESSION_PREFIX" in it.key) &&
                        it.key.endsWith(".json")
                }
                .map { it.value }
            val deepSeekManifest = byBaseName(DEEPSEEK_MANIFEST)
            val isDeepSeek = deepSeekManifest != null && deepSeekSessions.isNotEmpty()

            when {
                isDeepSeek -> importDeepSeek(
                    ctx,
                    deepSeekSessions,
                    byBaseName(DEEPSEEK_INDEX),
                    assistantRepo,
                    sessionRepo,
                    review,
                )
                hasChats -> importKelivo(
                    ctx,
                    settingsFile?.readConfiguration(),
                    chatsFile,
                    settings,
                    assistantRepo,
                    sessionRepo,
                    review,
                )
                settingsFile != null -> {
                    when (recognizeRikkaHubArchive(archivePaths, settingsPath)) {
                        RikkaHubArchiveKind.INVALID ->
                            ImportResult(errors = listOf(ctx.getString(R.string.import_error_parse_failed)))
                        RikkaHubArchiveKind.SETTINGS_ONLY ->
                            importRikkaSettings(ctx, settingsFile.readConfiguration(), settings, assistantRepo, review)
                        RikkaHubArchiveKind.HISTORY_PRESENT -> {
                            val historyImported = review != null && readRikkaConversationArchive(
                                ctx, requireNotNull(settingsPath), extracted, review,
                            )
                            importRikkaSettings(ctx, settingsFile.readConfiguration(), settings, assistantRepo, review).copy(rikkaHubHistoryNotImported = !historyImported)
                        }
                    }
                }
                review != null && byBaseName("data.json") != null ->
                    readDesktopConversationExport(ctx, requireNotNull(byBaseName("data.json")), review)
                        ?: ImportResult(errors = listOf(ctx.getString(R.string.import_error_unknown_format)))
                conversationFiles.isNotEmpty() -> importConversationFiles(
                    ctx,
                    conversationFiles,
                    assistantRepo,
                    sessionRepo,
                    review,
                )
                else -> ImportResult(
                    errors = listOf(context.getString(R.string.import_error_unknown_format)),
                )
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            Logger.w(TAG, "导入文件解析失败", error)
            ImportResult(errors = listOf(context.getString(R.string.import_error_parse_failed)))
        } finally {
            // 清理解压的临时文件
            extracted.values.forEach { it.delete() }
        }
    }

    private fun stableImportRecordId(record: JsonObject): String =
        java.util.UUID.nameUUIDFromBytes(record.toString().toByteArray(Charsets.UTF_8)).toString()

    private fun File.readConfiguration(): String {
        require(length() <= MAX_SETTINGS_BYTES) { "配置文件超过大小限制" }
        return readText().removePrefix("\uFEFF")
    }

    /** v1.0.74: 判断文件是否为 ZIP(PK 魔数)。 */
    private fun isZipFile(file: java.io.File): Boolean {
        return try {
            file.inputStream().use { input ->
                val head = ByteArray(4)
                val read = input.read(head)
                read == 4 && head[0] == 'P'.code.toByte() && head[1] == 'K'.code.toByte() &&
                    (head[2] == 3.toByte() || head[2] == 5.toByte() || head[2] == 7.toByte())
            }
        } catch (e: Exception) {
            false
        }
    }

    private suspend fun importJsonFile(
        context: Context,
        file: File,
        settings: SettingsRepository,
        assistantRepo: AssistantRepository,
        sessionRepo: SessionRepository,
        review: ThirdPartyImportCapture?,
    ): ImportResult {
        if (review != null) {
            val result = readDesktopConversationExport(context, file, review)
            if (result != null) return result
        }
        val conversations = importConversationFiles(context, listOf(file), assistantRepo, sessionRepo, review)
        if (conversations.conversationsImported > 0 || conversations.errors.isNotEmpty()) return conversations
        if (file.length() <= MAX_SETTINGS_BYTES) {
            val text = file.readConfiguration()
            val root = runCatching { AppJson.parseToJsonElement(text) }.getOrNull() as? JsonObject
            if (root != null && ("providers" in root || "assistants" in root)) {
                return importRikkaSettings(context, text, settings, assistantRepo, review)
            }
        }
        return ImportResult(errors = listOf(context.getString(R.string.import_error_unknown_format)))
    }

    private suspend fun importRikkaSettings(
        context: Context,
        text: String,
        settings: SettingsRepository,
        assistantRepo: AssistantRepository,
        review: ThirdPartyImportCapture?,
    ): ImportResult {
        review?.formats?.add(ConversationImportFormat.Rikka)
        val configuration = try {
            val root = AppJson.parseToJsonElement(text) as? JsonObject
            if (root == null) RikkaHubConfiguration.Malformed else validateRikkaHubConfiguration(root)
        } catch (error: IllegalArgumentException) {
            Logger.w(TAG, "Could not parse import settings")
            RikkaHubConfiguration.Malformed
        }
        return when (configuration) {
            RikkaHubConfiguration.Malformed -> ImportResult(
                errors = listOf(context.getString(R.string.import_review_malformed_configuration)),
                rikkaHubConfigurationMalformed = true,
            )
            RikkaHubConfiguration.Empty ->
                if (review == null) ImportResult(errors = listOf(context.getString(R.string.import_error_parse_failed))) else ImportResult()
            RikkaHubConfiguration.Unrecognized ->
                if (review == null) ImportResult(errors = listOf(context.getString(R.string.import_error_unknown_format))) else ImportResult()
            is RikkaHubConfiguration.Ready -> {
                if (review == null) {
                    importRikkaHub(context, configuration, settings, assistantRepo)
                } else {
                    review.configuration(configuration.kinds) { importRikkaHub(context, configuration, settings, assistantRepo) }
                    ImportResult()
                }
            }
        }
    }

    private suspend fun storeConversation(
        review: ThirdPartyImportCapture?,
        sessionRepo: SessionRepository,
        source: ConversationImportFormat,
        sourceId: String?,
        title: String,
        assistantId: String,
        messages: List<UIMessage>,
    ): Int {
        if (review != null) {
            review.conversation(source, sourceId, title, assistantId, messages)
            return messages.size
        }
        return sessionRepo.importConversations {
            val sessionId = sessionRepo.createSession(assistantId = assistantId, warmupPending = true)
            sessionRepo.renameSession(sessionId, title)
            messages.forEach { sessionRepo.appendMessage(sessionId, it) }
            messages.size
        }
    }

    // ── RikkaHub 导入 ──
    // RikkaHub 的 settings.json 是 Settings data class 的完整 JSON,含 providers 和 assistants

    private suspend fun importRikkaHub(
        context: Context,
        configuration: RikkaHubConfiguration.Ready,
        settings: SettingsRepository,
        assistantRepo: AssistantRepository,
    ): ImportResult {
        val errors = mutableListOf<String>()
        var providersCount = 0
        var assistantsCount = 0
        var configurationConflictsSkipped = 0

        try {
            // 导入 Provider
            val providersArr = configuration.providers
            if (providersArr != null) {
                for (providerElem in providersArr) {
                    try {
                        val providerObj = providerElem.jsonObject
                        val type = providerObj["type"]?.jsonPrimitive?.contentOrNull ?: "openai"
                        val providerType = when (type) {
                            "openai" -> ProviderType.OPENAI
                            "google" -> ProviderType.GEMINI
                            "claude" -> ProviderType.ANTHROPIC
                            else -> ProviderType.OPENAI
                        }
                        val sourceId = providerObj["id"]?.jsonPrimitive?.contentOrNull ?: stableImportRecordId(providerObj)
                        val id = "rikka_$sourceId"
                        val name = providerObj["name"]?.jsonPrimitive?.contentOrNull ?: context.getString(R.string.import_default_provider_name)
                        val apiKey = providerObj["apiKey"]?.jsonPrimitive?.contentOrNull ?: ""
                        val baseUrl = providerObj["baseUrl"]?.jsonPrimitive?.contentOrNull ?: ""
                        val enabled = providerObj["enabled"]?.jsonPrimitive?.booleanOrNull ?: true

                        // 解析模型列表
                        val models = mutableListOf<Model>()
                        val modelsArr = providerObj["models"]?.jsonArray
                        if (modelsArr != null) {
                            for (modelElem in modelsArr) {
                                val modelObj = modelElem.jsonObject
                                val modelId = modelObj["modelId"]?.jsonPrimitive?.contentOrNull ?: continue
                                val displayName = modelObj["displayName"]?.jsonPrimitive?.contentOrNull ?: modelId
                                val abilities = mutableSetOf<ModelAbility>()
                                modelObj["abilities"]?.jsonArray?.forEach { ab ->
                                    ab.jsonPrimitive.contentOrNull?.let { ability ->
                                        when (ability) {
                                            "tool" -> abilities.add(ModelAbility.TOOL)
                                            "reasoning" -> abilities.add(ModelAbility.REASONING)
                                        }
                                    }
                                }
                                val inputMods = mutableSetOf("text")
                                modelObj["inputModalities"]?.jsonArray?.forEach { m ->
                                    if (m.jsonPrimitive.contentOrNull == "image") inputMods.add("image")
                                }
                                models.add(
                                    Model(
                                        id = modelId,
                                        name = displayName,
                                        providerId = id,
                                        abilities = abilities,
                                        inputModalities = inputMods,
                                    ),
                                )
                            }
                        }

                        val config = ProviderConfig(
                            id = id,
                            displayName = name,
                            type = providerType,
                            baseUrl = baseUrl,
                            apiKey = apiKey,
                            models = models,
                            enabled = enabled,
                        )
                        if (settings.importProviderIfAbsent(config)) {
                            providersCount++
                        } else {
                            configurationConflictsSkipped++
                            errors.add(context.getString(R.string.backup_import_conflict, name))
                        }
                    } catch (ce: CancellationException) {
                        throw ce
                    } catch (e: Exception) {
                        errors.add(context.getString(R.string.import_error_provider_failed, e.message))
                    }
                }
            }

            // 导入助手
            val assistantsArr = configuration.assistants
            if (assistantsArr != null) {
                for (asstElem in assistantsArr) {
                    try {
                        val asstObj = asstElem.jsonObject
                        val name = asstObj["name"]?.jsonPrimitive?.contentOrNull ?: context.getString(R.string.import_default_assistant_name)
                        val systemPrompt = asstObj["systemPrompt"]?.jsonPrimitive?.contentOrNull ?: ""
                        val temperature = asstObj["temperature"]?.jsonPrimitive?.floatOrNull
                        val maxTokens = asstObj["maxTokens"]?.jsonPrimitive?.intOrNull
                        val contextMessageSize = asstObj["contextMessageSize"]?.jsonPrimitive?.intOrNull ?: 20

                        val sourceId = asstObj["id"]?.jsonPrimitive?.contentOrNull ?: stableImportRecordId(asstObj)
                        val entity = AssistantEntity(
                            id = "rikka_$sourceId",
                            name = name,
                            systemPrompt = systemPrompt,
                            temperature = temperature,
                            maxTokens = maxTokens,
                            contextMessageSize = contextMessageSize,
                        )
                        if (assistantRepo.importIfAbsent(entity)) {
                            assistantsCount++
                        } else {
                            configurationConflictsSkipped++
                            errors.add(context.getString(R.string.backup_import_conflict, name))
                        }
                    } catch (ce: CancellationException) {
                        throw ce
                    } catch (e: Exception) {
                        errors.add(context.getString(R.string.import_error_assistant_failed, e.message))
                    }
                }
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: Exception) {
            Logger.w(TAG, "RikkaHub 备份解析失败", e)
            errors.add(context.getString(R.string.import_error_rikka_parse_failed, e.message))
        }

        return ImportResult(
            providersImported = providersCount,
            configurationConflictsSkipped = configurationConflictsSkipped,
            assistantsImported = assistantsCount,
            errors = errors,
        )
    }

    // ── ChatGPT 导出导入 ──
    // ChatGPT 导出(settings → 邮箱 zip)的 conversations.json:
    // 顶层是数组,每项 {title, create_time, update_time, mapping: {nodeId: {message: {author:{role}, content:{parts:[...]}, create_time}}, parent, children}}, current_node}

    internal suspend fun importChatGPT(
        context: Context,
        conversationsJson: String,
        assistantRepo: AssistantRepository,
        sessionRepo: SessionRepository,
    ): ImportResult = ImportJsonRecords(StringReader(conversationsJson)).use {
        importChatGPT(context, it.array("conversations"), assistantRepo, sessionRepo)
    }

    private suspend fun importChatGPT(
        context: Context,
        convArr: Sequence<kotlinx.serialization.json.JsonElement>,
        assistantRepo: AssistantRepository,
        sessionRepo: SessionRepository,
        review: ThirdPartyImportCapture? = null,
    ): ImportResult {
        val errors = mutableListOf<String>()
        var conversationsCount = 0
        var messagesCount = 0
        var skippedMessages = 0

        try {
            // 默认助手(会话挂载用)
            val existingAssistantIds: Set<String> = assistantRepo.getAll().map { it.id }.toSet()
            val defaultAssistantId = existingAssistantIds.firstOrNull { it == "default" }
                ?: existingAssistantIds.firstOrNull()
                ?: "default"

            // v1.0.74: GPT 节点解析用的局部结构(移到循环外,避免循环内局部类推断问题)
            data class NodeMsg(
                val role: String,
                val content: String,
                val createTime: Long,
            )
            data class ParsedNode(
                val parent: String?,
                val msg: NodeMsg?,
            )

            for (convElem in convArr) {
                currentCoroutineContext().ensureActive()
                try {
                    val convObj = convElem.jsonObject
                    val title = convObj["title"]?.jsonPrimitive?.contentOrNull
                        ?.takeIf { it.isNotBlank() }
                        ?: context.getString(R.string.import_default_session_title)

                    val mapping = convObj["mapping"]?.jsonObject ?: continue

                    // v1.0.74 fix: 旧实现把 mapping 里所有节点(含废弃分支)平铺按时间排,
                    // 分支/编辑过的对话顺序错乱。改为从 current_node 沿 parent 链回溯主分支。
                    // 先解析所有节点(含 parent 映射)
                    val parsed = mutableMapOf<String, ParsedNode>()
                    for ((nodeId, nodeElem) in mapping) {
                        currentCoroutineContext().ensureActive()
                        try {
                            val node = nodeElem.jsonObject
                            // v1.0.74 fix: ChatGPT 导出大量字段是 JSON null(JsonNull 实例),
                            // JsonNull.jsonObject 会抛异常导致误判"解析失败";统一用类型检查。
                            val parent = (node["parent"] as? kotlinx.serialization.json.JsonPrimitive)
                                ?.contentOrNull
                            val msg = (node["message"] as? kotlinx.serialization.json.JsonObject)
                                ?: run {
                                    parsed[nodeId] = ParsedNode(parent, null)
                                    continue
                                }
                            val author = (msg["author"] as? kotlinx.serialization.json.JsonObject)
                                ?: run {
                                    parsed[nodeId] = ParsedNode(parent, null)
                                    continue
                                }
                            val role = (author["role"] as? kotlinx.serialization.json.JsonPrimitive)
                                ?.contentOrNull
                                ?: run {
                                    parsed[nodeId] = ParsedNode(parent, null)
                                    continue
                                }
                            // 只保留 user / assistant(跳过 system / tool 内部消息,但保留 parent 链)
                            if (role != "user" && role != "assistant") {
                                parsed[nodeId] = ParsedNode(parent, null)
                                continue
                            }
                            val contentObj = (msg["content"] as? kotlinx.serialization.json.JsonObject)
                                ?: run {
                                    parsed[nodeId] = ParsedNode(parent, null)
                                    continue
                                }
                            // 文本内容: parts 数组;其他类型(代码/多模态)取 text 字段或跳过
                            val parts = contentObj["parts"] as? kotlinx.serialization.json.JsonArray
                            val text = if (parts != null) {
                                parts.mapNotNull { p ->
                                    when {
                                        p is kotlinx.serialization.json.JsonPrimitive -> p.contentOrNull
                                        p is kotlinx.serialization.json.JsonObject ->
                                            (p["text"] as? kotlinx.serialization.json.JsonPrimitive)?.contentOrNull
                                        else -> null
                                    }
                                }.joinToString("\n")
                            } else {
                                (contentObj["text"] as? kotlinx.serialization.json.JsonPrimitive)
                                    ?.contentOrNull ?: ""
                            }
                            // v1.0.74 fix: 空白正文节点(thoughts/reasoning_recap 等)也存 parent,保持链完整
                            if (text.isBlank()) {
                                parsed[nodeId] = ParsedNode(parent, null)
                                continue
                            }
                            // IMP-FIX: ChatGPT create_time 是秒级浮点。旧实现用 float 解析,
                            // 2024+ 时间戳约 1.7e9 已超出 float 整数精确范围(2^24),多条消息会
                            // 被舍入成同一秒 → 导入后消息顺序抖动。改用 double 保留亚秒精度。
                            val rawTime = msg["create_time"]?.jsonPrimitive?.doubleOrNull ?: 0.0
                            // 统一转毫秒;0 值保持原序
                            val ts = if (rawTime > 0.0) (rawTime * 1000).toLong() else -1L
                            parsed[nodeId] = ParsedNode(
                                parent = parent,
                                msg = NodeMsg(role, text, ts),
                            )
                        } catch (ce: CancellationException) {
                            throw ce
                        } catch (e: Exception) {
                            skippedMessages++
                            Logger.w(TAG, "ChatGPT 消息节点解析失败: ${e.message}")
                        }
                    }

                    // 从 current_node 沿 parent 链回溯主分支(缺失时取 create_time 最大的叶节点)
                    var cursor = convObj["current_node"]?.jsonPrimitive?.contentOrNull
                    if (cursor == null || !parsed.containsKey(cursor)) {
                        // 无 current_node:取 create_time 最大的有消息节点
                        cursor = parsed.entries
                            .mapNotNull { (id, node) -> node.msg?.let { id to it.createTime } }
                            .maxByOrNull { it.second }
                            ?.first
                    }
                    val branchIds = mutableListOf<String>()
                    val seen = mutableSetOf<String>()
                    while (cursor != null && !seen.contains(cursor)) {
                        seen.add(cursor)
                        branchIds.add(cursor)
                        cursor = parsed[cursor]?.parent
                    }
                    branchIds.reverse() // 根 → 叶子

                    val nodes = branchIds.mapNotNull { parsed[it]?.msg }
                    if (nodes.isEmpty()) continue

                    // 0 时间戳节点保持相对顺序,其余按时间排序
                    val orderedNodes = nodes.sortedBy { it.createTime }

                    val messages = orderedNodes.map { node ->
                        UIMessage(
                            id = Uuid.random(),
                            role = if (node.role == "assistant") MessageRole.ASSISTANT else MessageRole.USER,
                            content = node.content,
                            createdAt = node.createTime,
                        )
                    }
                    val sourceId = convObj["id"]?.jsonPrimitive?.contentOrNull
                        ?: convObj["conversation_id"]?.jsonPrimitive?.contentOrNull
                    val count = storeConversation(review, sessionRepo, ConversationImportFormat.ChatGpt, sourceId, title, defaultAssistantId, messages)
                    conversationsCount++
                    messagesCount += count
                } catch (ce: CancellationException) {
                    throw ce
                } catch (e: Exception) {
                    errors.add(context.getString(R.string.import_error_session_failed, e.message))
                }
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: Exception) {
            Logger.w(TAG, "ChatGPT 导出解析失败", e)
            errors.add(context.getString(R.string.import_error_chatgpt_parse_failed, e.message))
        }

        if (skippedMessages > 0) {
            errors.add(context.getString(R.string.import_error_messages_skipped, skippedMessages))
        }

        return ImportResult(
            conversationsImported = conversationsCount,
            messagesImported = messagesCount,
            errors = errors,
        )
    }

    private suspend fun importConversationFiles(
        context: Context,
        files: List<File>,
        assistantRepo: AssistantRepository,
        sessionRepo: SessionRepository,
        review: ThirdPartyImportCapture?,
    ): ImportResult {
        var conversations = 0
        var messages = 0
        val errors = mutableListOf<String>()
        for (file in files) {
            currentCoroutineContext().ensureActive()
            try {
                val parsing = currentCoroutineContext()
                ImportJsonRecords(file.bufferedReader(), ensureActive = parsing::ensureActive).use { stream ->
                    val records = stream.array("conversations").iterator()
                    if (records.hasNext()) {
                        val first = records.next()
                        val all = sequenceOf(first) + records.asSequence()
                        val sample = first as? JsonObject
                        val result = if (sample != null && "chat_messages" in sample && "mapping" !in sample) {
                            review?.formats?.add(ConversationImportFormat.Claude)
                            importClaude(context, all, assistantRepo, sessionRepo, review)
                        } else {
                            if (sample != null && "mapping" in sample) review?.formats?.add(ConversationImportFormat.ChatGpt)
                            importChatGPT(context, all, assistantRepo, sessionRepo, review)
                        }
                        conversations += result.conversationsImported
                        messages += result.messagesImported
                        errors.addAll(result.errors.take((100 - errors.size).coerceAtLeast(0)))
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                Logger.w(TAG, "第三方会话分片解析失败", error)
                if (errors.size < 100) errors.add(context.getString(R.string.import_error_parse_failed))
            }
        }
        return ImportResult(conversationsImported = conversations, messagesImported = messages, errors = errors)
    }

    /** v1.0.90: 解析 ISO-8601 时间戳(Claude created_at，形如 2024-05-01T12:34:56.789012+00:00)，失败返回 0。 */
    private fun parseIsoEpochMillis(raw: String?): Long {
        if (raw.isNullOrBlank()) return 0L
        return try {
            java.time.OffsetDateTime.parse(raw).toInstant().toEpochMilli()
        } catch (e: Exception) {
            try {
                java.time.Instant.parse(raw).toEpochMilli()
            } catch (e2: Exception) {
                0L
            }
        }
    }

    /**
     * v1.0.90: Claude 官方导出(conversations.json)。
     *
     * 顶层数组，每条会话 { uuid, name, created_at, chat_messages: [...] }，
     * 消息为 { uuid, text, sender: "human"|"assistant", created_at }。
     * 与 ChatGPT 不同，Claude 没有 mapping 分支树，数组顺序即消息顺序。
     */
    private suspend fun importClaude(
        context: Context,
        convArr: Sequence<kotlinx.serialization.json.JsonElement>,
        assistantRepo: AssistantRepository,
        sessionRepo: SessionRepository,
        review: ThirdPartyImportCapture?,
    ): ImportResult {
        val errors = mutableListOf<String>()
        var conversationsCount = 0
        var messagesCount = 0
        var skippedMessages = 0

        data class ClaudeMsg(val role: String, val content: String, val createdAt: Long)

        try {
            val assistantIds = assistantRepo.getAll().map { it.id }
            val defaultAssistantId = assistantIds.firstOrNull { it == "default" }
                ?: assistantIds.firstOrNull()
                ?: "default"

            for (convElem in convArr) {
                currentCoroutineContext().ensureActive()
                try {
                    val convObj = convElem as? kotlinx.serialization.json.JsonObject ?: continue
                    val msgs = convObj["chat_messages"] as? kotlinx.serialization.json.JsonArray ?: continue
                    val title = convObj["name"]?.jsonPrimitive?.contentOrNull
                        ?.takeIf { it.isNotBlank() }
                        ?: context.getString(R.string.import_default_session_title)

                    val parsed = ArrayList<ClaudeMsg>(msgs.size)
                    for (msgElem in msgs) {
                        try {
                            val msgObj = msgElem as? kotlinx.serialization.json.JsonObject ?: continue
                            val sender = msgObj["sender"]?.jsonPrimitive?.contentOrNull ?: continue
                            val role = when (sender) {
                                "human" -> "user"
                                "assistant" -> "assistant"
                                else -> continue
                            }
                            val content = msgObj["text"]?.jsonPrimitive?.contentOrNull.orEmpty()
                            if (content.isBlank()) continue
                            val ts = parseIsoEpochMillis(msgObj["created_at"]?.jsonPrimitive?.contentOrNull)
                            parsed.add(ClaudeMsg(role, content, ts))
                        } catch (ce: CancellationException) {
                            throw ce
                        } catch (e: Exception) {
                            skippedMessages++
                            Logger.w(TAG, "Claude 消息解析失败: ${e.message}")
                        }
                    }
                    if (parsed.isEmpty()) continue

                    val messages = parsed.map { message ->
                        UIMessage(
                            id = Uuid.random(),
                            role = if (message.role == "assistant") MessageRole.ASSISTANT else MessageRole.USER,
                            content = message.content,
                            createdAt = message.createdAt,
                        )
                    }
                    val sourceId = convObj["uuid"]?.jsonPrimitive?.contentOrNull
                    val count = storeConversation(review, sessionRepo, ConversationImportFormat.Claude, sourceId, title, defaultAssistantId, messages)
                    conversationsCount++
                    messagesCount += count
                } catch (ce: CancellationException) {
                    throw ce
                } catch (e: Exception) {
                    errors.add(context.getString(R.string.import_error_session_failed, e.message))
                }
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: Exception) {
            Logger.w(TAG, "Claude 导出解析失败", e)
            errors.add(context.getString(R.string.import_error_chatgpt_parse_failed, e.message))
        }

        if (skippedMessages > 0) {
            errors.add(context.getString(R.string.import_error_messages_skipped, skippedMessages))
        }

        return ImportResult(
            conversationsImported = conversationsCount,
            messagesImported = messagesCount,
            errors = errors,
        )
    }

    // ── DeepSeek 官方导出 ──
    //
    // 结构（export_format_version 3）：
    //   manifest.json                    { "export_format_version": 3 }
    //   chat_session_index.json          [{ id, title, pinned, message_count, inserted_at, updated_at }]
    //   chat_sessions/<uuid>.json        { id, title, pinned, inserted_at, updated_at,
    //                                      messages: [{ id, parent_id, role, status,
    //                                                   inserted_at, fragments: [...] }] }
    //
    // fragment 的 type 有四种：REQUEST / RESPONSE / THINK / TOOL_SEARCH / TOOL_OPEN。
    // 只有前三种是「对话内容」：REQUEST 是用户说的，RESPONSE 是模型答的，THINK 是思考过程。
    // 搜索/打开网页是过程性记录，导入后没有对应展示位，丢弃——
    // 硬塞进正文会让历史消息里混进一堆与对话无关的检索片段。
    internal suspend fun importDeepSeek(
        context: Context,
        sessionFiles: List<java.io.File>,
        indexFile: java.io.File?,
        assistantRepo: AssistantRepository,
        sessionRepo: SessionRepository,
        review: ThirdPartyImportCapture? = null,
    ): ImportResult {
        review?.formats?.add(ConversationImportFormat.DeepSeek)
        val errors = mutableListOf<String>()
        var conversationsCount = 0
        var messagesCount = 0
        var skippedMessages = 0

        val assistantIds = assistantRepo.getAll().map { it.id }
        val defaultAssistantId = assistantIds.firstOrNull { it == "default" }
            ?: assistantIds.firstOrNull()
            ?: "default"

        // 索引里有标题与置顶，会话文件里也有；以会话文件为准（它是主体），
        // 索引只在会话文件缺标题时兜底。
        val indexById: Map<String, JsonObject> = runCatching {
            val file = indexFile ?: return@runCatching emptyMap()
            val arr = ImportJsonRecords(file.bufferedReader()).use { stream -> stream.array("sessions").toList() }
            arr.mapNotNull { it as? JsonObject }
                .mapNotNull { obj ->
                    val id = obj["id"]?.jsonPrimitive?.contentOrNull ?: return@mapNotNull null
                    id to obj
                }
                .toMap()
        }.getOrDefault(emptyMap())

        sessionFiles.forEach { file ->
            currentCoroutineContext().ensureActive()
            try {
                val text = file.readConfiguration()
                val root = AppJson.parseToJsonElement(text) as? JsonObject
                    ?: return@forEach
                val sessionId = root["id"]?.jsonPrimitive?.contentOrNull.orEmpty()
                val fromIndex = indexById[sessionId]
                val title = root["title"]?.jsonPrimitive?.contentOrNull
                    ?.takeIf { it.isNotBlank() }
                    ?: fromIndex?.get("title")?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
                    ?: context.getString(R.string.import_default_session_title)

                val messages = root["messages"] as? JsonArray ?: return@forEach
                val parsed = ArrayList<Pair<String, Pair<String, Long>>>(messages.size)
                for (msgElem in messages) {
                    try {
                        val msgObj = msgElem as? JsonObject ?: continue
                        val role = when (msgObj["role"]?.jsonPrimitive?.contentOrNull) {
                            "USER" -> "user"
                            "ASSISTANT" -> "assistant"
                            else -> continue
                        }
                        val fragments = msgObj["fragments"] as? JsonArray ?: continue
                        // 同一轮里 THINK 与 RESPONSE 是两个 fragment，只取正文拼成一条消息：
                        // Muse 的模型没有把思考与正文分开存，硬拆成两条会让历史看起来在自言自语。
                        //
                        // FILE 是用户发的图片/附件：跳过它会让「我发了张图」这段历史直接消失，
                        // 所以留一句占位，把文件名带上——历史读起来仍然连贯。
                        val response = StringBuilder()
                        for (fragElem in fragments) {
                            val frag = fragElem as? JsonObject ?: continue
                            val type = frag["type"]?.jsonPrimitive?.contentOrNull ?: continue
                            when (type) {
                                "REQUEST", "RESPONSE" -> {
                                    val content = frag["content"]?.jsonPrimitive?.contentOrNull.orEmpty()
                                    if (content.isBlank()) continue
                                    if (response.isNotEmpty()) response.append("\n\n")
                                    response.append(content)
                                }
                                "FILE" -> {
                                    val names = (frag["files"] as? JsonArray).orEmpty()
                                        .mapNotNull { fileElem ->
                                            val obj = fileElem as? JsonObject ?: return@mapNotNull null
                                            val fileName = obj["file_name"]?.jsonPrimitive?.contentOrNull
                                                ?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
                                            val isImage = obj["is_image"]?.jsonPrimitive?.booleanOrNull == true
                                            if (review != null) fileName else (if (isImage) "[图片] " else "[附件] ") + fileName
                                        }
                                    if (names.isEmpty()) continue
                                    if (response.isNotEmpty()) response.append("\n\n")
                                    response.append(names.joinToString("\n"))
                                }
                            }
                        }
                        if (response.isBlank()) {
                            skippedMessages++
                            continue
                        }
                        val ts = parseIsoEpochMillis(msgObj["inserted_at"]?.jsonPrimitive?.contentOrNull)
                        parsed.add(role to (response.toString() to ts))
                    } catch (e: Exception) {
                        skippedMessages++
                        Logger.w(TAG, "DeepSeek 消息解析失败: ${e.message}")
                    }
                }
                if (parsed.isEmpty()) return@forEach

                val normalized = parsed.map { (role, payload) ->
                    val (content, timestamp) = payload
                    UIMessage(
                        id = Uuid.random(),
                        role = if (role == "assistant") MessageRole.ASSISTANT else MessageRole.USER,
                        content = content,
                        createdAt = if (review == null && timestamp <= 0) System.currentTimeMillis() else timestamp,
                    )
                }
                val count = storeConversation(review, sessionRepo, ConversationImportFormat.DeepSeek, sessionId, title, defaultAssistantId, normalized)
                conversationsCount++
                messagesCount += count
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: Exception) {
                errors.add(context.getString(R.string.import_error_session_failed, e.message))
            }
        }

        if (skippedMessages > 0) {
            errors.add(context.getString(R.string.import_error_messages_skipped, skippedMessages))
        }

        return ImportResult(
            conversationsImported = conversationsCount,
            messagesImported = messagesCount,
            errors = errors,
        )
    }

    // ── Kelivo 导入 ──
    // Kelivo 的 settings.json 是 SharedPreferences 键值对 JSON
    // chats.json 包含 conversations 和 messages

    private fun JsonElement?.hasKelivoContent(): Boolean {
        if (this == null) return false
        val encoded = (this as? JsonPrimitive)?.contentOrNull ?: return this !is JsonPrimitive
        // Keep malformed sections visible so the existing writer can report the parse failure.
        val decoded = try {
            AppJson.parseToJsonElement(encoded)
        } catch (error: IllegalArgumentException) {
            Logger.w(TAG, "Could not read nested configuration while previewing")
            return true
        }
        return when (decoded) {
            is JsonArray -> decoded.isNotEmpty()
            is JsonObject -> decoded.isNotEmpty()
            is JsonPrimitive -> true
        }
    }

    private suspend fun importKelivo(
        context: Context,
        settingsJson: String?,
        chatsFile: File?,
        settings: SettingsRepository,
        assistantRepo: AssistantRepository,
        sessionRepo: SessionRepository,
        review: ThirdPartyImportCapture? = null,
    ): ImportResult {
        val errors = mutableListOf<String>()
        var providersCount = 0
        var assistantsCount = 0
        var configurationConflictsSkipped = 0
        var conversationsCount = 0
        var messagesCount = 0

        try {
            if (review != null) {
                review.formats += ConversationImportFormat.Kelivo
                if (chatsFile != null) readKelivoConversationExport(context, chatsFile, assistantRepo, review)
                if (settingsJson != null) {
                    val root = AppJson.parseToJsonElement(settingsJson) as? JsonObject
                    val kinds = setOfNotNull(
                        ImportConfigurationKind.Provider.takeIf { root?.get("provider_configs_v1").hasKelivoContent() },
                        ImportConfigurationKind.Assistant.takeIf { root?.get("assistants_v1").hasKelivoContent() },
                    )
                    if (kinds.isNotEmpty()) {
                        review.configuration(kinds) { importKelivo(context, settingsJson, null, settings, assistantRepo, sessionRepo) }
                    }
                }
                return ImportResult()
            }
            if (settingsJson != null) {
                val settingsRoot = AppJson.parseToJsonElement(settingsJson).jsonObject

                val providerConfigsRaw = settingsRoot["provider_configs_v1"]?.jsonPrimitive?.contentOrNull
                if (providerConfigsRaw != null) {
                    val providerConfigs = AppJson.parseToJsonElement(providerConfigsRaw).jsonObject
                    for ((providerKey, providerElem) in providerConfigs) {
                        try {
                            val providerObj = providerElem.jsonObject
                            val providerTypeStr = providerObj["providerType"]?.jsonPrimitive?.contentOrNull ?: "openai"
                            val providerType = when (providerTypeStr) {
                                "openai" -> ProviderType.OPENAI
                                "google" -> ProviderType.GEMINI
                                "claude" -> ProviderType.ANTHROPIC
                                else -> ProviderType.OPENAI
                            }
                            val apiKey = providerObj["apiKey"]?.jsonPrimitive?.contentOrNull ?: ""
                            val baseUrl = providerObj["baseUrl"]?.jsonPrimitive?.contentOrNull ?: ""
                            val enabled = providerObj["enabled"]?.jsonPrimitive?.booleanOrNull ?: true
                            val name = providerObj["name"]?.jsonPrimitive?.contentOrNull ?: providerKey

                            val providerId = "kelivo_$providerKey"
                            val models = mutableListOf<Model>()
                            val modelsArr = providerObj["models"]?.jsonArray
                            if (modelsArr != null) {
                                for (modelElem in modelsArr) {
                                    val modelObj = modelElem.jsonObject
                                    val modelId = modelObj["id"]?.jsonPrimitive?.contentOrNull ?: continue
                                    val displayName = modelObj["displayName"]?.jsonPrimitive?.contentOrNull ?: modelId
                                    models.add(
                                        Model(
                                            id = modelId,
                                            name = displayName,
                                            providerId = providerId,
                                        ),
                                    )
                                }
                            }

                            val config = ProviderConfig(
                                id = providerId,
                                displayName = name,
                                type = providerType,
                                baseUrl = baseUrl,
                                apiKey = apiKey,
                                models = models,
                                enabled = enabled,
                            )
                            if (settings.importProviderIfAbsent(config)) {
                                providersCount++
                            } else {
                                configurationConflictsSkipped++
                                errors.add(context.getString(R.string.backup_import_conflict, name))
                            }
                        } catch (ce: CancellationException) {
                            throw ce
                        } catch (e: Exception) {
                            errors.add(context.getString(R.string.import_error_provider_with_key_failed, providerKey, e.message))
                        }
                    }
                }

                val assistantsRaw = settingsRoot["assistants_v1"]?.jsonPrimitive?.contentOrNull
                if (assistantsRaw != null) {
                    val assistantsArr = AppJson.parseToJsonElement(assistantsRaw).jsonArray
                    for (asstElem in assistantsArr) {
                        try {
                            val asstObj = asstElem.jsonObject
                            val name = asstObj["name"]?.jsonPrimitive?.contentOrNull ?: context.getString(R.string.import_default_assistant_name)
                            val systemPrompt = asstObj["systemPrompt"]?.jsonPrimitive?.contentOrNull ?: ""
                            val temperature = asstObj["temperature"]?.jsonPrimitive?.floatOrNull
                            val maxTokens = asstObj["maxTokens"]?.jsonPrimitive?.intOrNull
                            val contextMessageSize = asstObj["contextMessageSize"]?.jsonPrimitive?.intOrNull ?: 20

                            val sourceId = asstObj["id"]?.jsonPrimitive?.contentOrNull ?: stableImportRecordId(asstObj)
                            val entity = AssistantEntity(
                                id = "kelivo_$sourceId",
                                name = name,
                                systemPrompt = systemPrompt,
                                temperature = temperature,
                                maxTokens = maxTokens,
                                contextMessageSize = contextMessageSize,
                            )
                            if (assistantRepo.importIfAbsent(entity)) {
                                assistantsCount++
                            } else {
                                configurationConflictsSkipped++
                                errors.add(context.getString(R.string.backup_import_conflict, name))
                            }
                        } catch (ce: CancellationException) {
                            throw ce
                        } catch (e: Exception) {
                            errors.add(context.getString(R.string.import_error_assistant_failed, e.message))
                        }
                    }
                }
            }

            if (chatsFile != null) {
                // 会话和消息分段存储，任一段失败时整批撤回。
                val counts = sessionRepo.importConversations {
                    var addedSessions = 0
                    var addedMessages = 0
                    val sessions = mutableMapOf<String, MutableList<String>>()
                    val importContext = currentCoroutineContext()
                    ImportJsonRecords(chatsFile.bufferedReader(), ensureActive = importContext::ensureActive).use { records ->
                        val conversationsArr = records.array("conversations")
                        // H-IMP3: 预取所有已存在的 assistantId,用于校验/重映射 Kelivo 的 assistantId,
                        // 避免会话引用到不存在的 assistant(悬空引用)。原导入逻辑直接透传 Kelivo
                        // 的 assistantId,但该 id 在本项目不存在,导致 UI 无法加载助手信息。
                        val existingAssistantIds: Set<String> = assistantRepo.getAll().map { it.id }.toSet()
                        val defaultAssistantId = existingAssistantIds.firstOrNull { it == "default" }
                            ?: existingAssistantIds.firstOrNull()
                            ?: "default"

                        for (convElem in conversationsArr) {
                            val convObj = convElem.jsonObject
                            val convId = convObj["id"]?.jsonPrimitive?.contentOrNull ?: continue
                            val title = convObj["title"]?.jsonPrimitive?.contentOrNull ?: context.getString(R.string.import_default_session_title)
                            val rawAssistantId = convObj["assistantId"]?.jsonPrimitive?.contentOrNull

                            // H-IMP3: 校验 assistantId,不存在则尝试映射到本批次导入的 Kelivo 助手,
                            // 仍不存在则回退到默认助手,杜绝悬空引用。
                            val mappedAssistantId = rawAssistantId?.let { id ->
                                when {
                                    existingAssistantIds.contains(id) -> id
                                    existingAssistantIds.contains("kelivo_$id") -> "kelivo_$id"
                                    else -> {
                                        Logger.w(TAG, "Kelivo 会话 assistantId '$id' 不存在,回退默认助手")
                                        defaultAssistantId
                                    }
                                }
                            } ?: defaultAssistantId

                            // v2.x 导入预热:首轮全量补历史
                            val sessionId = sessionRepo.createSession(assistantId = mappedAssistantId, warmupPending = true)
                            sessionRepo.renameSession(sessionId, title)
                            addedSessions++

                            sessions.getOrPut(convId) { mutableListOf() }.add(sessionId)
                        }
                    }
                    ImportJsonRecords(chatsFile.bufferedReader(), ensureActive = importContext::ensureActive).use { records ->
                        for (msgElem in records.array("messages")) {
                            currentCoroutineContext().ensureActive()
                            val msgObj = msgElem.jsonObject
                            val convId = msgObj["conversationId"]?.jsonPrimitive?.contentOrNull ?: continue
                            val roleStr = msgObj["role"]?.jsonPrimitive?.contentOrNull ?: "user"
                            val role = when (roleStr) {
                                "user" -> MessageRole.USER
                                "assistant" -> MessageRole.ASSISTANT
                                "system" -> MessageRole.SYSTEM
                                else -> MessageRole.USER
                            }
                            val content = msgObj["content"]?.jsonPrimitive?.contentOrNull ?: ""
                            val reasoning = msgObj["reasoningText"]?.jsonPrimitive?.contentOrNull
                            val timestamp = msgObj["timestamp"]?.jsonPrimitive?.contentOrNull?.toLongOrNull()
                                ?: System.currentTimeMillis()

                            val msg = UIMessage(
                                id = Uuid.random(),
                                role = role,
                                content = content,
                                reasoning = reasoning,
                                createdAt = timestamp,
                            )
                            for (sessionId in sessions[convId].orEmpty()) {
                                sessionRepo.appendMessage(sessionId, msg.copy(id = Uuid.random()))
                                addedMessages++
                            }
                        }
                    }
                    addedSessions to addedMessages
                }
                conversationsCount += counts.first
                messagesCount += counts.second
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: Exception) {
            Logger.w(TAG, "Kelivo 备份解析失败", e)
            errors.add(context.getString(R.string.import_error_kelivo_parse_failed, e.message))
        }

        return ImportResult(
            providersImported = providersCount,
            configurationConflictsSkipped = configurationConflictsSkipped,
            assistantsImported = assistantsCount,
            conversationsImported = conversationsCount,
            messagesImported = messagesCount,
            errors = errors,
        )
    }
}
