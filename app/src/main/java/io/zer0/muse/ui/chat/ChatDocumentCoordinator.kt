package io.zer0.muse.ui.chat

import android.content.Context
import android.net.Uri
import io.zer0.common.AppDispatchers
import io.zer0.common.FileSizeFormatter
import io.zer0.common.Hashing
import io.zer0.common.Logger
import io.zer0.common.ProcessWriteGate
import io.zer0.common.resultOf
import io.zer0.muse.R
import io.zer0.muse.data.SettingsRepository
import io.zer0.muse.doc.DocumentParser
import io.zer0.muse.intent.hasExternalShareGrant
import io.zer0.muse.rag.SessionAttachmentService
import io.zer0.muse.ui.theme.MuseDateFormats
import io.zer0.muse.workspace.WorkspaceManager
import io.zer0.muse.workspace.copyWorkspaceStream
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.koin.core.context.GlobalContext
import java.io.File

/**
 * v1.105 阶段 1: 从 ChatViewModel 抽离的文档解析 Coordinator。
 *
 * v2.6.13: 附件改为「原件落工作区 + 消息里只留引用」。
 *
 * 旧链路是「解压/解析 → 全文塞进 prompt」：zip 直接吐乱码，docx/xlsx 解压后
 * 几千字进消息体，用户看到的是一坨文本气泡，模型看到的是被截断的残篇。
 * 现在的链路：
 *  1. 原件（字节原样）导入工作区 `attachments/` 下，文件名冲突自动加序号；
 *  2. 消息里只放一行引用（相对路径 + 大小），模型要用就用文件工具按需读取；
 *  3. 压缩包/二进制**不解压**，也不再往上下文里塞任何提取文本；
 *  4. 纯文本类附件仍会读一次正文，但只用于芯片字数与会话附件检索索引，
 *     **不进 prompt**（这两件事都不再依赖「把正文写进消息」）。
 *
 * 职责:
 *  - pickDocument: 选取文件后落盘 + 生成引用行，存入 pendingDocuments
 *  - addPastedText: 大段粘贴文本同样落工作区，走同一条引用路径
 *
 * 不持有 state,通过 [accessor] 读写。
 */
/** 视频附件自动抽帧的帧数：三帧足够看出「这是什么」，再多就是白蝬 token。 */
private const val VIDEO_KEY_FRAME_COUNT = 3

class ChatDocumentCoordinator(
    private val accessor: ChatStateAccessor,
    private val documentParser: DocumentParser,
    private val settings: SettingsRepository,
    private val workspaceProvider: () -> WorkspaceManager? = {
        runCatching { GlobalContext.get().get<WorkspaceManager>() }.getOrNull()
    },
) {

    private val tag = "ChatVM"

    companion object {
        /**
         * 文档解析结果最大字符数(避免输入框爆炸和超长消息)。
         * v1.136 T10: 从 4000 提升到 32000,适配现代 LLM 更大的上下文窗口。
         * v2.6.13: 仅用于「粘贴文本落盘」的长度上限与会话检索索引的截断,
         * 不再用作消息正文长度。
         */
        const val DOC_MAX_CHARS = 32000

        /** 附件在工作区内的落盘目录（相对工作区根）。 */
        const val ATTACHMENT_DIR = "attachments"

        /**
         * 会读正文做字数/检索的纯文本扩展名。
         *
         * 只有这些走 [DocumentParser] 的读文本分支；docx/xlsx/pptx/pdf/epub/zip
         * 一律不解压不解析 —— 原件已在工作区，模型要内容自己去读。
         */
        private val PLAIN_TEXT_EXTENSIONS = setOf(
            "txt", "md", "markdown", "csv", "tsv", "json", "jsonl", "xml",
            "yaml", "yml", "log", "ini", "toml", "html", "htm", "kt", "py", "js", "ts",
        )
    }

    /**
     * 选取文件后：原件导入工作区，消息里只留一行引用。
     *
     * 音视频保存原件供重新打开。视频额外附上可发给模型的关键帧。
     */
    internal fun pickDocument(
        uri: Uri,
        context: Context,
        isRecipientCurrent: () -> Boolean,
        reportError: (String) -> Unit,
        onComposerChanged: () -> Unit,
    ) {
        val sessionId = effectiveChatSessionId(accessor.snapshot)
        accessor.coroutineScope.launch {
            resultOf {
                importAttachment(uri, context, reportError, sessionId, isRecipientCurrent, onComposerChanged)
            }.onError { message, error ->
                Logger.e(tag, "Attachment import failed", error)
                if (isRecipientCurrent()) reportError(context.getString(R.string.chat_attachment_import_failed, message))
            }
        }
    }

    internal suspend fun importSharedDraft(text: String, uris: List<Uri>, context: Context, mayPublish: () -> Boolean): SharedChatDraft =
        withContext(AppDispatchers.io) {
            val workspace = workspaceProvider()
            val documents = uris.mapNotNull { uri ->
                if (workspace == null || !mayPublish()) {
                    return@mapNotNull null
                }
                resultOf {
                    if (!context.hasExternalShareGrant(uri)) return@resultOf null
                    val displayName = queryDisplayName(context, uri) ?: context.getString(R.string.chat_doc_default_name)
                    val mimeType = resultOf { context.contentResolver.getType(uri) }
                        .onError { _, error -> Logger.w(tag, "Could not read shared file type", error) }
                        .getOrNull().orEmpty()
                    val stored = withSharedAttachmentStage(
                        context.noBackupFilesDir,
                        openSource = { context.contentResolver.openInputStream(uri) },
                    ) { stage ->
                        if (!mayPublish()) return@withSharedAttachmentStage null
                        storeOriginal(workspace, Uri.fromFile(stage), displayName, context) {
                            Logger.w(tag, "Could not publish a shared attachment")
                        }
                    } ?: return@resultOf null
                    PendingDocument(
                        name = stored.relativePath.substringAfterLast('/'),
                        content = context.getString(
                            R.string.chat_attachment_workspace_ref,
                            stored.relativePath,
                            FileSizeFormatter.format(stored.bytes),
                        ),
                        charCount = 0,
                        mimeType = mimeType,
                        sizeBytes = stored.bytes,
                        workspacePath = stored.relativePath,
                        persistWithDraft = true,
                    )
                }.onError { _, error ->
                    Logger.w(tag, "Could not read shared attachment: " + error?.javaClass?.simpleName)
                }.getOrNull()
            }
            SharedChatDraft(ChatInputDraft(text, documents), failedFiles = uris.size - documents.size)
        }

    private data class PreparedAttachment(
        val document: PendingDocument,
        val frames: List<Pair<String, String>>,
        val indexedText: String?,
    )

    internal suspend fun importAttachment(
        uri: Uri,
        context: Context,
        reportError: (String) -> Unit,
        sessionId: String? = effectiveChatSessionId(accessor.snapshot),
        isRecipientCurrent: () -> Boolean = { effectiveChatSessionId(accessor.snapshot) == sessionId },
        onComposerChanged: () -> Unit = {},
    ) {
        val generation = ProcessWriteGate.generation
        fun canAttach(): Boolean = !ProcessWriteGate.restoring && ProcessWriteGate.generation == generation &&
            isRecipientCurrent() && !accessor.snapshot.isStreaming && !accessor.snapshot.isSwitchingSession
        if (!canAttach()) return
        val workspace = workspaceProvider()
        if (workspace == null) {
            reportError(context.getString(R.string.chat_attachment_import_failed, "workspace unavailable"))
            return
        }

        var copied: WorkspaceManager.FileImportResult.Success? = null
        var attached = false
        try {
            val prepared = withContext(AppDispatchers.io) {
                val fileName = queryDisplayName(context, uri) ?: context.getString(R.string.chat_doc_default_name)
                val mime = context.contentResolver.getType(uri).orEmpty()
                val stored = storeOriginal(workspace, uri, fileName, context) { message ->
                    if (canAttach()) reportError(message)
                }
                    ?.also { copied = it } ?: return@withContext null
                val reference = context.getString(
                    R.string.chat_attachment_workspace_ref,
                    stored.relativePath,
                    FileSizeFormatter.format(stored.bytes),
                )
                val video = mime.startsWith("video/")
                val frames = if (video) VideoAttachmentHandler().extractKeyFrames(uri, context, VIDEO_KEY_FRAME_COUNT) else emptyList()
                val extracted = if (isPlainText(mime, fileName)) documentParser.parseResult(uri, context).getOrNull() else null
                PreparedAttachment(
                    document = PendingDocument(
                        name = fileName,
                        content = reference,
                        charCount = extracted?.length ?: 0,
                        uri = uri.toString().takeIf { video || mime.startsWith("audio/") },
                        mimeType = mime,
                        sizeBytes = stored.bytes,
                        workspacePath = stored.relativePath,
                        persistWithDraft = true,
                    ),
                    frames = frames.map { it to Hashing.sha256Hex(it) },
                    indexedText = extracted,
                )
            } ?: return
            if (!canAttach()) return
            val indexId = indexForSessionSearch(sessionId, prepared.document.name, prepared.indexedText, generation)
            accessor.update { state ->
                attached = canAttach()
                if (!attached) {
                    state
                } else {
                    val frames = prepared.frames
                    state.copy(
                        pendingImages = state.pendingImages + frames.map { it.first },
                        pendingDocuments = state.pendingDocuments + prepared.document.copy(
                            indexedAttachmentId = indexId,
                            videoFrames = frames.mapIndexed { index, frame -> PendingVideoFrame(state.pendingImages.size + index, frame.second) },
                        ),
                    )
                }
            }
            if (attached) {
                onComposerChanged()
            }
        } finally {
            val abandoned = copied?.takeUnless { attached }
            if (abandoned != null && !ProcessWriteGate.restoring && ProcessWriteGate.generation == generation) {
                discardUnattachedFile(workspace, abandoned.relativePath, generation)
            }
        }
    }

    private suspend fun discardUnattachedFile(workspace: WorkspaceManager, path: String, generation: Long) {
        withContext(NonCancellable) {
            if (ProcessWriteGate.restoring || ProcessWriteGate.generation != generation) return@withContext
            resultOf { workspace.delete(path) }
                .onError { _, error -> Logger.w(tag, "Could not clear an unused attachment", error) }
                .getOrNull()?.let { result ->
                    if (result is WorkspaceManager.OpResult.Error) Logger.w(tag, "Could not clear an unused attachment")
                }
        }
    }

    /** 把原件写入工作区 `attachments/`；失败时报错并返回 null。 */
    private suspend fun storeOriginal(
        workspace: WorkspaceManager,
        uri: Uri,
        fileName: String,
        context: Context,
        reportError: (String) -> Unit,
    ): WorkspaceManager.FileImportResult.Success? {
        // 落盘目录按需创建（importFile 要求目标目录已存在）。
        if (workspace.mkdir(ATTACHMENT_DIR) is WorkspaceManager.OpResult.Error) {
            reportError(context.getString(R.string.chat_attachment_import_failed, ATTACHMENT_DIR))
            return null
        }
        return when (val imported = workspace.importFile(uri, ATTACHMENT_DIR, fileName)) {
            is WorkspaceManager.FileImportResult.Success -> imported
            is WorkspaceManager.FileImportResult.Error -> {
                reportError(context.getString(R.string.chat_attachment_import_failed, imported.message))
                null
            }
        }
    }

    /**
     * v1.0.92: 会话附件检索（设置 → 知识库检索 → 会话附件检索，默认开）。
     *
     * v2.6.13: 只有拿到纯文本正文时才索引；压缩包/办公文档不再解压取全文。
     * 任何失败都只记日志 —— 绝不能因为检索索引而影响「发送附件」本身。
     */
    private suspend fun indexForSessionSearch(sessionId: String?, fileName: String, extracted: String?, generation: Long): String? {
        val text = extracted?.take(DOC_MAX_CHARS)
        if (sessionId.isNullOrBlank() || text.isNullOrBlank()) return null
        return resultOf {
            if (!settings.ragConfigFlow.first().sessionAttachmentEnabled ||
                ProcessWriteGate.restoring || ProcessWriteGate.generation != generation
            ) {
                return@resultOf null
            }
            GlobalContext.get().get<SessionAttachmentService>()
                .indexSessionAttachment(sessionId = sessionId, name = fileName, content = text)
        }.onError { _, error -> Logger.w(tag, "Could not index a chat attachment", error) }.getOrNull()
    }

    /**
     * v2.6.13: 大段粘贴文本作为附件 —— 同样落工作区，消息里只留引用。
     *
     * 与 [pickDocument] 共用一条通道：先写工作区 `attachments/`，再把引用行放进
     * pendingDocuments。这样「粘贴成长文」与「上传 txt」对模型是同一件事：
     * 都能通过 workspace_read 读到原文，而不是把几千字塞进这一轮上下文。
     */
    internal suspend fun addPastedText(
        text: String,
        context: Context,
        isRecipientCurrent: () -> Boolean,
        onComposerChanged: () -> Unit,
    ): Boolean {
        val generation = ProcessWriteGate.generation
        fun isCurrent() = isRecipientCurrent() && !ProcessWriteGate.restoring && ProcessWriteGate.generation == generation
        if (text.isEmpty() || !isCurrent()) return false
        val workspace = workspaceProvider() ?: return false
        val stamp = java.text.SimpleDateFormat(MuseDateFormats.FILE_TIMESTAMP_COMPACT, java.util.Locale.getDefault())
            .format(java.util.Date())
        val fileName = context.getString(R.string.chat_pasted_doc_name, "$stamp-${java.util.UUID.randomUUID().toString().take(8)}")
        val path = "$ATTACHMENT_DIR/$fileName"
        var writeAttempted = false
        var attached = false
        try {
            if (workspace.mkdir(ATTACHMENT_DIR) is WorkspaceManager.OpResult.Error) {
                Logger.w(tag, "Could not create the directory for pasted text attachments")
                return false
            }
            if (!isCurrent()) return false
            writeAttempted = true
            if (workspace.writeFile(path, text) is WorkspaceManager.OpResult.Error) {
                Logger.w(tag, "Could not save pasted text as an attachment")
                return false
            }
            val bytes = withContext(AppDispatchers.io) { text.encodeToByteArray().size.toLong() }
            val document = PendingDocument(
                name = fileName,
                content = context.getString(R.string.chat_attachment_workspace_ref, path, FileSizeFormatter.format(bytes)),
                charCount = text.length,
                workspacePath = path,
                mimeType = "text/plain",
                sizeBytes = bytes,
                persistWithDraft = true,
            )
            accessor.update { state ->
                attached = isCurrent()
                if (attached) state.copy(pendingDocuments = state.pendingDocuments + document) else state
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            Logger.e(tag, "Pasted text import failed", error)
            return false
        } finally {
            if (writeAttempted && !attached) discardUnattachedFile(workspace, path, generation)
        }
        if (attached) onComposerChanged()
        return attached
    }

    /** 是否纯文本类附件（决定要不要读正文做字数与检索）。 */
    private fun isPlainText(mime: String, fileName: String): Boolean {
        if (mime.startsWith("text/")) return true
        val ext = fileName.substringAfterLast('.', "").lowercase()
        return ext in PLAIN_TEXT_EXTENSIONS
    }

    private fun queryDisplayName(context: Context, uri: Uri): String? {
        return runCatching {
            context.contentResolver.query(uri, null, null, null, null)?.use { cursor ->
                val nameIndex = cursor.getColumnIndex(android.provider.OpenableColumns.DISPLAY_NAME)
                if (nameIndex >= 0 && cursor.moveToFirst()) cursor.getString(nameIndex) else null
            }
        }.getOrNull()
    }
}

internal suspend fun <T> withSharedAttachmentStage(
    directory: File,
    openSource: () -> java.io.InputStream?,
    publish: suspend (File) -> T?,
): T? {
    val source = openSource() ?: return null
    var stage: File? = null
    try {
        source.use { input ->
            val target = File.createTempFile("shared-draft-", ".part", directory)
            stage = target
            val operation = currentCoroutineContext()
            target.outputStream().use { output ->
                copyWorkspaceStream(input, output, WorkspaceManager.MAX_IMPORT_BYTES) { operation.ensureActive() }
            }
        }
        currentCoroutineContext().ensureActive()
        return publish(requireNotNull(stage))
    } finally {
        // Workspace copies can already be referenced. Only the private staging file belongs to this call.
        stage?.let { if (!it.delete() && it.exists()) Logger.w("SharedDraft", "Could not remove private attachment staging") }
    }
}

internal data class SharedChatDraft(val input: ChatInputDraft, val failedFiles: Int)

/**
 * v1.136 T10: 待发送附件。
 *
 * v2.6.13: [content] 对普通附件不再是文件正文，而是一行引用
 * （「附件已存入工作区：attachments/x.zip（12.3 MB）」）。模型要看内容就用文件工具
 * 去读 [workspacePath]；压缩包不会被解压，二进制不会被当文本灌进上下文。
 *
 * @param name 文件名(如 "report.pdf")
 * @param content 发送时拼进消息的工作区引用或文本回退。
 * @param charCount 纯文本附件的字符数（仅展示；未读正文时为 0）
 * @param uri 选择音视频时收到的原始 Uri。跨进程读取使用 [workspacePath]。
 * @param mimeType MIME 类型。未知时为空串。
 * @param sizeBytes 原始文件字节数；未知时为 0。
 * @param workspacePath 原件在工作区内的相对路径。
 */
@kotlinx.serialization.Serializable
data class PendingDocument(
    val name: String,
    val content: String,
    val charCount: Int,
    val uri: String? = null,
    val mimeType: String = "",
    val sizeBytes: Long = 0L,
    val workspacePath: String? = null,
    val persistWithDraft: Boolean = false,
    val videoFrames: List<PendingVideoFrame> = emptyList(),
    val indexedAttachmentId: String? = null,
) {
    /** 音视频原件可从工作区打开。 */
    val isBinary: Boolean
        get() = mimeType.startsWith("audio/") || mimeType.startsWith("video/")
}

@kotlinx.serialization.Serializable
data class PendingVideoFrame(val index: Int, val digest: String)

internal fun ChatUiState.withoutPendingImages(indices: Set<Int>): ChatUiState {
    if (indices.isEmpty()) return this
    return copy(
        pendingImages = pendingImages.filterIndexed { index, _ -> index !in indices },
        pendingDocuments = pendingDocuments.map { document ->
            if (document.videoFrames.isEmpty()) {
                document
            } else {
                document.copy(
                    videoFrames = document.videoFrames.filterNot { it.index in indices }.map { frame ->
                        frame.copy(index = frame.index - indices.count { it < frame.index })
                    },
                )
            }
        },
    )
}

internal fun ChatUiState.withoutPendingDocument(document: PendingDocument): ChatUiState {
    if (document !in pendingDocuments) return this
    val frameIndices = document.videoFrames.mapNotNull { frame ->
        val image = pendingImages.getOrNull(frame.index) ?: return@mapNotNull null
        frame.index.takeIf { Hashing.sha256Hex(image) == frame.digest }
    }.toSet()
    val updated = copy(pendingDocuments = pendingDocuments - document).withoutPendingImages(frameIndices)
    return updated.copy(
        hasDraft = hasDraft && (updated.pendingImages.isNotEmpty() || ChatInputDraft.capture(updated).hasContent),
    )
}

internal fun PendingDocument.toAttachmentRef() = io.zer0.ai.core.AttachmentRef(
    id = indexedAttachmentId ?: kotlin.uuid.Uuid.random().toString(),
    name = name,
    mimeType = mimeType.ifBlank { "application/octet-stream" },
    size = sizeBytes,
    workspacePath = workspacePath,
)
