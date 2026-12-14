package io.zer0.muse.ui.quicknotes
import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import io.zer0.common.AppJson
import io.zer0.common.Logger
import io.zer0.common.resultOf
import io.zer0.muse.R
import io.zer0.muse.data.quicknote.NoteCipher
import io.zer0.muse.data.quicknote.QuickNoteConverters
import io.zer0.muse.data.quicknote.QuickNoteDao
import io.zer0.muse.data.quicknote.QuickNoteEntity
import io.zer0.muse.data.quicknote.decodeNoteAttachments
import io.zer0.muse.tools.reminder.ReminderAlarmScheduler
import io.zer0.muse.tools.reminder.ReminderStore
import io.zer0.muse.ui.common.feedback.MuseToast
import io.zer0.muse.ui.theme.MuseDateFormats
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.mapLatest
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString

/**
 * v1.0.17: 快速记录 UI 状态。
 *
 * @param notes 当前展示的快速记录列表(已应用搜索/标签/文件夹过滤,置顶在前)
 * @param searchKeyword 搜索关键字(空串表示不过滤)
 * @param selectedTag 当前选中的标签(null 表示不过滤)
 * @param selectedFolder 当前选中的文件夹(null 表示全部,空串表示未分类)
 * @param allTags 所有可用标签(从 activeNotes 派生,小写去重排序)
 * @param folders 所有非空文件夹列表(从 observeFolders 派生)
 * @param trashItems 回收站条目
 * @param showTrash 是否展示回收站面板
 * @param isInitialLoading 首次加载标志(避免闪空状态)
 * @param hasMore 是否还有更多记录可加载(分页)
 */
data class QuickNotesUiState(
    val notes: List<QuickNoteEntity> = emptyList(),
    val searchKeyword: String = "",
    val selectedTag: String? = null,
    val selectedFolder: String? = null,
    val allTags: List<String> = emptyList(),
    val folders: List<String> = emptyList(),
    val trashItems: List<QuickNoteEntity> = emptyList(),
    val showTrash: Boolean = false,
    val isInitialLoading: Boolean = true,
    val hasMore: Boolean = false,
    val hasPrevious: Boolean = false,
    val failedReminders: Map<String, Long> = emptyMap(),
    val hasActiveNotes: Boolean = false,
    /** ST-01: 列表加载失败信息(null=正常)。 */
    val error: String? = null,
)

/**
 * v1.0.17: 快速记录 ViewModel — 替代 QuickNotesScreen 直接持有 QuickNoteStore 的方式。
 *
 * 职责:
 *  - 从 [QuickNoteDao] 的 Flow 收集正常记录 + 回收站记录
 *  - 维护搜索关键字 / 标签 / 文件夹过滤状态,并派生 allTags / folders / notes 视图
 *  - 暴露 add / update / delete / restore / deletePermanent / setPinned / clearTrash 操作
 *  - v1.0.18: 增加 folder / contentType / 提醒 / 加密 / 导入导出 / 分页
 *
 * 数据源:Room(替代 JSON 文件存储),通过 [io.zer0.muse.tools.quicknote.QuickNoteStore.migrateToRoom]
 * 在 App 启动时一次性把旧 JSON 数据导入 Room,后续 Room 即唯一真源。
 *
 * v1.0.18: 构造增加 [context](用于 ReminderStore + AlarmManager 调度提醒)。
 */
@OptIn(ExperimentalCoroutinesApi::class)
class QuickNotesViewModel(
    private val dao: QuickNoteDao,
    private val context: Context,
    private val reminderStore: ReminderStore = ReminderStore(context, dao),
) : ViewModel() {
    private val noteCipher by lazy { NoteCipher() }

    private val attachmentStore = io.zer0.muse.data.quicknote.NoteAttachmentStore(context)

    private data class Query(
        val keyword: String = "",
        val tag: String? = null,
        val folder: String? = null,
        val limit: Int = DEFAULT_LIMIT,
        val offset: Int = 0,
        val reminderTarget: String? = null,
    )

    private val query = MutableStateFlow(Query())
    private val _showTrash = MutableStateFlow(false)

    // ST-01: 列表加载失败信息 + 重试触发源。
    // DAO Flow 收集失败时写入 _loadError,由 retryLoad() 清空并递增触发源
    // 使 flatMapLatest 重新订阅 Room Flow,实现重试。
    private val _loadError = MutableStateFlow<String?>(null)
    private val retryTrigger = MutableStateFlow(0)

    private val activeNotesFlow = retryTrigger.flatMapLatest {
        combine(query, dao.observeActiveTags()) { request, tags -> request to tags }
            .mapLatest { (request, tags) ->
                val rows = if (request.offset > 0) {
                    dao.activePage(null, request.limit + 1, request.offset)
                } else {
                    dao.search(request.keyword, request.tag, request.limit + 1, request.folder, rank = true)
                }
                if (request.offset > 0 && rows.isEmpty()) query.compareAndSet(request, Query())
                val converter = QuickNoteConverters()
                QuickNotesUiState(
                    notes = withReminderTarget(
                        rows.take(request.limit),
                        request.reminderTarget?.takeUnless { id -> rows.take(request.limit).any { it.id == id } }?.let { dao.getById(it) },
                    ),
                    allTags = tags.flatMap { converter.toStringList(it) }.map { it.lowercase() }.distinct().sorted(),
                    hasMore = rows.size > request.limit,
                    hasPrevious = request.offset > 0,
                    hasActiveNotes = tags.isNotEmpty(),
                    isInitialLoading = false,
                )
            }.flowOn(Dispatchers.IO).catch { e ->
                if (e is kotlinx.coroutines.CancellationException) throw e
                Logger.w(TAG, "加载快速记录失败", e)
                _loadError.value = context.getString(R.string.common_load_failed)
                emit(QuickNotesUiState(isInitialLoading = false))
            }
    }

    /** 回收站记录(deleted=1),按 deletedAt 降序。 */
    private val trashFlow: Flow<List<QuickNoteEntity>> = retryTrigger.flatMapLatest {
        dao.observeTrash().catch { e ->
            if (e is kotlinx.coroutines.CancellationException) throw e
            Logger.w(TAG, "加载回收站失败: ${e.message}")
            _loadError.value = e.message ?: context.getString(R.string.common_load_failed)
            emit(emptyList())
        }
    }

    /** v1.0.18: 所有非空文件夹。 */
    private val foldersFlow: Flow<List<String>> = retryTrigger.flatMapLatest {
        dao.observeFolders().catch { e ->
            if (e is kotlinx.coroutines.CancellationException) throw e
            Logger.w(TAG, "加载文件夹失败: ${e.message}")
            _loadError.value = e.message ?: context.getString(R.string.common_load_failed)
            emit(emptyList())
        }
    }

    private val failedReminders = reminderStore.failedNoteReminders().catch { error ->
        Logger.w(TAG, "提醒状态不可用，继续显示记录", error)
        emit(emptyMap())
    }

    private val page = combine(activeNotesFlow, trashFlow, foldersFlow, failedReminders) { active, trash, folders, failed ->
        active.copy(trashItems = trash, folders = folders, failedReminders = failed)
    }

    val state: StateFlow<QuickNotesUiState> =
        combine(page, query, _showTrash, _loadError) { current, request, trash, error ->
            current.copy(
                searchKeyword = request.keyword,
                selectedTag = request.tag,
                selectedFolder = request.folder,
                showTrash = trash,
                error = error,
            )
        }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), QuickNotesUiState())

    internal fun observeActiveNote(id: String): Flow<QuickNoteEntity?> = retryTrigger.flatMapLatest {
        dao.observeReminderTarget(id).catch { error ->
            Logger.w(TAG, "加载笔记详情失败", error)
            _loadError.value = context.getString(R.string.common_load_failed)
            emit(null)
        }
    }

    fun onSearchKeywordChange(keyword: String) {
        val current = query.value
        query.value = Query(keyword, current.tag, current.folder)
    }

    fun onTagSelected(tag: String) {
        val current = query.value
        query.value = Query(current.keyword, tag.takeUnless { it == current.tag }, current.folder)
    }

    fun onFolderSelected(folder: String?) {
        val current = query.value
        query.value = Query(current.keyword, current.tag, folder.takeUnless { it == current.folder })
    }

    fun clearFilters() {
        query.value = Query()
    }

    /** 切换回收站面板显示/隐藏。 */
    fun toggleTrash(show: Boolean) {
        _showTrash.value = show
    }

    /**
     * v1.0.18: 加载更多(分页)。
     * 到达列表底部时调用,递增 limit 后刷新视图。
     */
    fun loadMore() {
        val current = query.value
        query.value = current.copy(limit = current.limit + DEFAULT_LIMIT)
    }

    fun loadPrevious() {
        val current = query.value
        val count = minOf(current.offset, DEFAULT_LIMIT)
        query.value = current.copy(offset = current.offset - count, limit = current.limit + count)
    }

    /**
     * ST-01: 列表加载失败后的重试入口。
     * 清空错误信息并递增触发源,flatMapLatest 会重新订阅 Room Flow 重新加载。
     */
    fun retryLoad() {
        _loadError.value = null
        retryTrigger.value++
    }

    /** 深链接只加载目标附近一页，两端仍可继续翻页。 */
    fun revealNote(noteId: String) {
        viewModelScope.launch {
            resultOf { dao.positionOfActive(noteId) }.onSuccess { position ->
                if (position > 0) {
                    query.value = Query(
                        offset = (position - 1 - DEFAULT_LIMIT / 2).coerceAtLeast(0),
                        reminderTarget = noteId,
                    )
                } else {
                    MuseToast.show(context.getString(R.string.notes_target_missing))
                }
            }.onError { _, cause ->
                Logger.w(TAG, "定位记录失败", cause)
                _loadError.value = context.getString(R.string.common_load_failed)
            }
        }
    }

    /** 同一份草稿重试时复用标识，避免写入成功后收不到结果而重复新增。 */
    fun add(id: String, title: String, content: String, tags: List<String>, folder: String = "", onSaved: (Boolean) -> Unit) {
        writeNote(R.string.common_save_failed, onSaved) {
            val now = System.currentTimeMillis()
            dao.insertMissing(
                listOf(
                    QuickNoteEntity(
                        id = id,
                        title = title,
                        content = content,
                        tags = tags,
                        pinned = false,
                        deleted = false,
                        deletedAt = 0,
                        createdAt = now,
                        updatedAt = now,
                        folder = folder,
                    ),
                ),
            )
        }
    }

    fun edit(
        existing: QuickNoteEntity,
        title: String,
        content: String,
        tags: List<String>,
        contentType: String,
        onSaved: (Boolean) -> Unit,
    ) {
        writeNote(R.string.common_save_failed, onSaved) {
            check(dao.editIfUnchanged(existing, title, if (existing.encrypted) "" else content, tags, contentType))
        }
    }

    private fun writeNote(error: Int, complete: (Boolean) -> Unit = {}, write: suspend () -> Unit) {
        viewModelScope.launch {
            val outcome = resultOf { write() }.onError { _, cause ->
                Logger.w(TAG, "保存笔记变更失败", cause)
                MuseToast.show(context.getString(error))
            }
            complete(outcome.isSuccess)
        }
    }

    /** 移入回收站(soft delete)。 */
    fun delete(id: String) {
        writeNote(R.string.common_save_failed) {
            withContext(Dispatchers.IO + NonCancellable) {
                check(dao.moveToTrash(id) == 1)
                reminderStore.discardNoteAlarms(setOf(id))
            }
        }
    }

    /** 从回收站恢复。 */
    fun restore(id: String) {
        writeNote(R.string.common_save_failed) { dao.restore(id) }
    }

    /** 永久删除单条记录(不可恢复)。 */
    fun deletePermanent(confirmed: List<QuickNoteEntity>) {
        writeNote(R.string.common_save_failed) {
            val (count, failed) = withContext(Dispatchers.IO + NonCancellable) {
                val deleted = dao.deleteConfirmedTrash(confirmed)
                val failed = attachmentStore.deleteAll(deleted.flatMap { parseAttachments(it.attachmentsJson) })
                reminderStore.discardNoteAlarms(deleted.mapTo(mutableSetOf()) { it.id })
                deleted.size to failed
            }
            if (failed.isNotEmpty()) MuseToast.show(context.getString(R.string.notes_attachment_cleanup_failed))
            if (count != confirmed.size) MuseToast.show(context.getString(R.string.quick_notes_trash_changed))
        }
    }

    /** 切换置顶状态。 */
    fun setPinned(id: String, pinned: Boolean) {
        writeNote(R.string.common_save_failed) { check(dao.setPinned(id, pinned) == 1) }
    }

    /**
     * v1.0.18: 设置文件夹。
     * folder 传空串表示移出文件夹(未分类)。
     */
    fun setFolder(id: String, folder: String) {
        writeNote(R.string.common_save_failed) { dao.setFolder(id, folder) }
    }

    /**
     * v1.0.18: 切换内容类型(plain ↔ markdown)。
     */
    fun setContentType(id: String, contentType: String) {
        writeNote(R.string.common_save_failed) { dao.setContentType(id, contentType) }
    }

    fun setReminder(id: String, reminderAt: Long) {
        if (reminderAt <= System.currentTimeMillis()) {
            MuseToast.show(context.getString(R.string.tool_reminder_past_time))
            return
        }
        writeNote(R.string.tool_reminder_schedule_failed) {
            val result = withContext(Dispatchers.IO) { reminderStore.armNote(id, reminderAt) }
            check(result.scheduled)
            if (result.needsExactPermission) {
                val opened = ReminderAlarmScheduler.requestExactAlarmPermission(context)
                MuseToast.show(
                    context.getString(
                        if (opened) {
                            R.string.reminder_exact_permission_toast
                        } else {
                            R.string.notif_listener_open_settings_failed
                        },
                    ),
                )
            }
        }
    }

    fun cancelReminder(id: String, expected: Long) {
        writeNote(R.string.common_save_failed) {
            withContext(Dispatchers.IO) { check(reminderStore.cancelNote(id, expected)) }
        }
    }

    fun setEncrypted(id: String, encrypted: Boolean) {
        writeNote(if (encrypted) R.string.code_gap_note_encrypt_failed else R.string.code_gap_note_decrypt_failed) {
            val existing = checkNotNull(dao.getById(id))
            check(!existing.deleted && existing.encrypted != encrypted)
            if (encrypted && existing.content.isBlank()) {
                MuseToast.show(context.getString(R.string.code_gap_note_encrypt_empty))
                return@writeNote
            }
            if (encrypted && context.getSystemService(android.app.KeyguardManager::class.java)?.isDeviceSecure != true) {
                MuseToast.show(context.getString(R.string.code_gap_note_encrypt_requires_lock))
                return@writeNote
            }
            withContext(Dispatchers.IO) {
                val result = if (encrypted) {
                    noteCipher.encrypt(existing.content)
                } else {
                    existing.decryptedBody { noteCipher.decrypt(it) }
                }
                reminderStore.commitEncryption(existing, encrypted, result)
            }
            MuseToast.show(context.getString(if (encrypted) R.string.code_gap_note_encrypted else R.string.code_gap_note_decrypted))
        }
    }

    fun attachImage(id: String, uri: android.net.Uri, onResult: (Boolean) -> Unit = {}) {
        writeNote(R.string.quick_notes_attachment_failed, onResult) {
            importAttachment(id, uri)
        }
    }

    internal suspend fun importAttachment(id: String, uri: android.net.Uri) = withContext(Dispatchers.IO + NonCancellable) {
        val path = checkNotNull(attachmentStore.importOne(uri))
        var committed = false
        try {
            committed = dao.changeAttachment(id, path, add = true)
            check(committed)
        } finally {
            if (!committed && !attachmentStore.delete(path)) Logger.w(TAG, "无法清理未关联的图片")
        }
    }

    fun removeAttachment(id: String, uriString: String) {
        writeNote(R.string.common_save_failed) {
            val removed = withContext(Dispatchers.IO + NonCancellable) {
                check(dao.changeAttachment(id, uriString, add = false))
                attachmentStore.delete(uriString)
            }
            if (!removed) MuseToast.show(context.getString(R.string.notes_attachment_cleanup_failed))
        }
    }

    // ── v1.0.18: 导出 / 导入 ──────────────────────────────────────────────────

    /**
     * v1.0.18: 导出全部正常记录为 Markdown 字符串。
     *
     * 每条记录格式:
     * ```
     * # 标题
     *
     * 正文
     *
     * > 标签: #tag1 #tag2 | 文件夹: folder | 更新时间: yyyy-MM-dd HH:mm
     * ---
     * ```
     */
    suspend fun exportToMarkdown(): String {
        val notes = dao.getActiveForExport()
        if (notes.isEmpty()) return ""
        val fmt = java.text.SimpleDateFormat(MuseDateFormats.DATE_TIME_FULL, java.util.Locale.getDefault())
        return buildString {
            notes.forEach { note ->
                if (note.title.isNotBlank()) {
                    appendLine("# ${note.title}")
                    appendLine()
                }
                if (!note.encrypted && note.content.isNotBlank()) {
                    appendLine(note.content)
                    appendLine()
                }
                val meta = buildList {
                    if (note.tags.isNotEmpty()) {
                        add(
                            context.getString(R.string.quick_notes_export_tags, note.tags.joinToString(" ") { "#$it" }),
                        )
                    }
                    if (note.folder.isNotBlank()) add(context.getString(R.string.quick_notes_export_folder, note.folder))
                    add(context.getString(R.string.quick_notes_export_updated_at, fmt.format(java.util.Date(note.updatedAt))))
                }.joinToString(" | ")
                appendLine("> $meta")
                appendLine("---")
                appendLine()
            }
        }.trimEnd()
    }

    /**
     * v1.0.18: 导出全部正常记录为 JSON 字符串。
     * 包含完整字段(folder / contentType / tags / 时间戳等),可用于跨设备迁移。
     */
    suspend fun exportToJson(): String {
        val notes = dao.getActiveForExport()
        if (notes.any { it.encrypted && it.content.isNotEmpty() }) throw NoteExportConflict()
        val dtos = notes.map { it.toExportDto() }
        return AppJson.encodeToString(ListSerializer(QuickNoteExportDto.serializer()), dtos)
    }

    internal suspend fun importFromJson(json: String): ImportSummary = withContext(Dispatchers.IO) {
        val dtos = AppJson.decodeFromString(ListSerializer(QuickNoteExportDto.serializer()), json)
        require(dtos.all { it.id.isNotBlank() }) { "An imported note is missing its ID" }
        val inserted = dao.insertMissing(dtos.map { it.toEntity() })
        var failed = 0
        inserted.forEachIndexed { index, row ->
            val dto = dtos[index]
            if (row != -1L && dto.reminderAt > System.currentTimeMillis()) {
                val scheduled = resultOf { reminderStore.armNote(dto.id, dto.reminderAt) }
                    .onError { _, error -> Logger.w(TAG, "导入的提醒未能排期", error) }.getOrNull()
                if (scheduled?.scheduled != true) failed++
            }
        }
        val added = inserted.count { it != -1L }
        ImportSummary(added, dtos.size - added, failed)
    }

    internal data class ImportSummary(val added: Int, val alreadyPresent: Int, val failedReminders: Int = 0)

    companion object {
        private const val TAG = "QuickNotesViewModel"

        /** v1.0.18: 首次加载条数(分页起始 limit)。 */
        private const val DEFAULT_LIMIT = 50

        fun parseAttachments(json: String): List<String> = runCatching { decodeNoteAttachments(json) }
            .onFailure { Logger.w(TAG, "附件清单无法显示，保留原始数据") }.getOrDefault(emptyList())
    }
}

internal class NoteExportConflict : IllegalStateException()

/** 旧工具可能在密文之外另写过正文，解密时两份都保留。 */
internal fun QuickNoteEntity.decryptedBody(decrypt: (String) -> String): String {
    if (encryptedContent.isEmpty()) return content.also { check(it.isNotEmpty()) }
    val original = decrypt(encryptedContent)
    return if (content.isEmpty() || original == content) original else "$original\n\n$content"
}

/**
 * v1.0.18: 快速记录导出/导入 DTO(JSON 序列化格式)。
 * 与 [QuickNoteEntity] 字段对齐,但不含 Room 注解,便于跨设备迁移。
 */
@Serializable
data class QuickNoteExportDto(
    @SerialName("id") val id: String,
    @SerialName("title") val title: String,
    @SerialName("content") val content: String,
    @SerialName("tags") val tags: List<String>,
    @SerialName("pinned") val pinned: Boolean,
    @SerialName("folder") val folder: String = "",
    @SerialName("content_type") val contentType: String = "plain",
    @SerialName("attachments_json") val attachmentsJson: String = "",
    @SerialName("reminder_at") val reminderAt: Long = 0,
    @SerialName("created_at") val createdAt: Long,
    @SerialName("updated_at") val updatedAt: Long,
    @SerialName("encrypted") val encrypted: Boolean = false,
    @SerialName("encrypted_content") val encryptedContent: String = "",
)

/** 把 [QuickNoteEntity] 转换为导出 DTO。 */
private fun QuickNoteEntity.toExportDto(): QuickNoteExportDto = QuickNoteExportDto(
    id = id,
    title = title,
    content = content,
    tags = tags,
    pinned = pinned,
    folder = folder,
    contentType = contentType,
    attachmentsJson = attachmentsJson,
    reminderAt = reminderAt,
    createdAt = createdAt,
    updatedAt = updatedAt,
    encrypted = encrypted,
    encryptedContent = if (encrypted) encryptedContent else "",
)

/** 本机附件路径不能随文本导入，否则可能指向其他笔记的文件。 */
private fun QuickNoteExportDto.toEntity(): QuickNoteEntity = QuickNoteEntity(
    id = id,
    title = title,
    content = content,
    tags = tags,
    pinned = pinned,
    deleted = false,
    deletedAt = 0,
    createdAt = createdAt,
    updatedAt = updatedAt,
    folder = folder,
    contentType = contentType,
    reminderAt = 0,
    encrypted = encrypted,
    encryptedContent = if (encrypted) encryptedContent else "",
)

internal fun withReminderTarget(notes: List<QuickNoteEntity>, target: QuickNoteEntity?): List<QuickNoteEntity> {
    if (target == null || target.deleted || notes.any { it.id == target.id }) return notes
    // 单独观察较早的提醒，不让一次跳转拉取全部历史。
    return notes + target
}
