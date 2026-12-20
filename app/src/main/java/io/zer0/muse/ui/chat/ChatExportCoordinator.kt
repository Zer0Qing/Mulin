package io.zer0.muse.ui.chat

import io.zer0.common.VerificationPrivacy
import android.content.Context
import android.content.Intent
import androidx.annotation.StringRes
import io.zer0.ai.core.CallReceipt
import io.zer0.ai.core.MessageRole
import io.zer0.ai.core.UIMessage
import io.zer0.ai.core.withoutVerificationValues
import io.zer0.muse.R
import io.zer0.muse.data.SettingsRepository
import io.zer0.muse.data.ShareTemplateConfig
import io.zer0.muse.data.audit.AuditLogger
import io.zer0.muse.data.chat.ConversationTree
import io.zer0.muse.data.export.ConversationExporter
import io.zer0.muse.data.export.SessionShareField
import io.zer0.muse.data.session.SessionRepository
import io.zer0.muse.ui.theme.MuseDateFormats
import io.zer0.muse.util.ShareIntentHelper
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.util.Locale
import io.zer0.muse.data.export.ExportFormat as ShareFormat

private val ExportQuotePrefix = Regex("""^> """, RegexOption.MULTILINE)
private val ExportHeadingPrefix = Regex("""^# """, RegexOption.MULTILINE)
private val ExportSubheadingPrefix = Regex("""^### """, RegexOption.MULTILINE)
private val ExportMoodTag = Regex("""</?mood>""")
private val ExportSubheading = Regex("""^### (.+)$""", RegexOption.MULTILINE)
private val ExportHeading = Regex("""^# (.+)$""", RegexOption.MULTILINE)
private val ExportStrong = Regex("""\*\*(.+?)\*\*""")
private val ExportQuote = Regex("""^&gt; (.+)$""", RegexOption.MULTILINE)
private val ExportMoodBlock = Regex("""&lt;mood&gt;\n([\s\S]*?)\n&lt;/mood&gt;""")

internal fun auditStateString(
    localizeString: ((Int, Array<out Any>) -> String)?,
    @StringRes resourceId: Int,
    fallback: String,
    vararg args: Any,
): String = localizeString?.invoke(resourceId, args)
    ?: String.format(java.util.Locale.ROOT, fallback, *args)

enum class ExportFormat { MARKDOWN, PLAIN_TEXT, JSON }

@Serializable
data class ExportMessage(
    val role: String,
    val content: String,
    val mood: String? = null,
    val reasoning: String? = null,
    val createdAt: Long = 0,
    val callReceipt: CallReceipt? = null,
)

@Serializable
data class ExportSession(
    val title: String,
    val model: String = "",
    val exportedAt: String = "",
    val messages: List<ExportMessage> = emptyList(),
)

internal class ChatSessionSharePreview(
    val request: ChatSessionExportRequest,
    val format: ShareFormat,
    val sessionTitle: String,
    val exportTitle: String,
    val modelName: String?,
    val includesMood: Boolean,
    val includesReasoning: Boolean,
    val includesTimestamp: Boolean,
    val includesTokenCount: Boolean,
    val inlineImageCount: Int,
    val imageLinkCount: Int,
    val attachmentCount: Int,
    internal val sessionTitleValue: String,
    internal val template: ShareTemplateConfig,
    internal val reasoningVisible: Boolean,
    internal val sourceMessages: List<UIMessage>,
    internal val pdfMessages: List<UIMessage>,
    internal val locale: Locale,
    internal val renderedText: String?,
)

/**
 * v1.105 阶段 1: 从 ChatViewModel 抽离的会话导出 Coordinator。
 *
 * 职责:
 *  - exportSessionAsMarkdown: 导出当前会话为 Markdown / PlainText / HTML / JSON
 *  - exportSessionAsJson: 导出为 JSON 格式(完整数据结构)
 *  - exportSessionAsPlainText: 导出为纯文本格式
 *  - markdownToHtml: 极简 Markdown → HTML 转换(内部工具方法)
 *
 * 纯只读 + 写 StringBuilder,不持有 state,通过 [accessor] 读快照。
 */
class ChatExportCoordinator(
    private val accessor: ChatStateAccessor,
    private val settings: SettingsRepository,
    private val sessionRepository: SessionRepository,
    /** P2-4: 审计日志记录器(导出完成时记录)。 */
    private val auditLogger: AuditLogger? = null,
    private val localizeString: ((Int, Array<out Any>) -> String)? = null,
) {

    private val json = Json {
        prettyPrint = true
        ignoreUnknownKeys = true
    }

    internal suspend fun previewSessionShare(
        request: ChatSessionExportRequest,
        state: ChatUiState,
        format: ShareFormat,
        template: ShareTemplateConfig,
    ): ChatSessionSharePreview? {
        if (resolveSessionId(state) != request.sessionId || settings.shareTemplateFlow.first() != template) return null
        val session = sessionRepository.getSessionById(request.sessionId)?.takeIf { it.deletedAt == null } ?: return null
        val messages = readShareMessages(request) ?: return null
        val sessionTitle = VerificationPrivacy.readable(session.title).ifBlank { defaultTitle() }
        val markdown = format == ShareFormat.MARKDOWN
        val html = format == ShareFormat.HTML
        val pdf = format == ShareFormat.PDF
        val reasoningVisible = state.chatPreferences.showReasoning
        val exportTitle = template.customTitle.takeIf { markdown && it.isNotBlank() }?.let(VerificationPrivacy::readable) ?: sessionTitle
        val modelName = shareModelName(state, format, template)
        val allowReasoning = SessionShareField.REASONING.isIncluded(format, template, reasoningVisible) &&
            settings.chatPreferencesFlow.first().showReasoning
        val projected = messages.map { source ->
            val message = source.withoutVerificationValues()
            message.copy(
                content = if ((html || pdf) && message.role != MessageRole.USER) {
                    chatShareBody(message.content, isUser = false)
                } else {
                    message.content
                },
                mood = message.mood?.takeIf { SessionShareField.MOOD.isIncluded(format, template) }
                    ?.let { chatShareBody(it, isUser = false).takeIf(String::isNotBlank) },
                reasoning = if (allowReasoning) {
                    VerificationPrivacy.readable(chatShareBody(messageReasoningCopyText(message), isUser = false)).takeIf(String::isNotBlank)
                } else {
                    null
                },
            )
        }
        val locale = Locale.getDefault()
        val text = when (format) {
            ShareFormat.MARKDOWN -> renderMarkdown(exportTitle, modelName, template, projected)
            ShareFormat.PLAIN_TEXT -> renderPlainText(exportTitle, projected)
            ShareFormat.HTML -> ConversationExporter.exportToHtml(projected, exportTitle, locale)
            ShareFormat.PDF -> null
        }
        val transfersFile = when (format) {
            ShareFormat.MARKDOWN, ShareFormat.PLAIN_TEXT ->
                ShareIntentHelper.requiresFileForText(checkNotNull(text).encodeToByteArray().size)
            ShareFormat.HTML, ShareFormat.PDF -> true
        }
        return ChatSessionSharePreview(
            request = request,
            format = format,
            sessionTitle = sessionTitle,
            exportTitle = exportTitle,
            modelName = modelName,
            includesMood = projected.any { !it.mood.isNullOrBlank() },
            includesReasoning = projected.any { !it.reasoning.isNullOrBlank() },
            includesTimestamp = SessionShareField.TIMESTAMP.isIncluded(format, template),
            includesTokenCount = SessionShareField.TOKEN_COUNT.isIncluded(format, template),
            inlineImageCount = if (html) projected.sumOf { it.imageBase64List.size } else 0,
            imageLinkCount = if (html) projected.sumOf { it.imageUrls.size } else 0,
            attachmentCount = if (transfersFile) 1 else 0,
            sessionTitleValue = session.title,
            template = template,
            reasoningVisible = reasoningVisible,
            sourceMessages = messages,
            pdfMessages = if (pdf) projected else emptyList(),
            locale = locale,
            renderedText = text,
        )
    }

    internal fun isSessionShareStateCurrent(preview: ChatSessionSharePreview, state: ChatUiState): Boolean =
        resolveSessionId(state) == preview.request.sessionId &&
            state.chatPreferences.showReasoning == preview.reasoningVisible &&
            shareModelName(state, preview.format, preview.template) == preview.modelName

    internal suspend fun prepareSessionShare(
        context: Context,
        preview: ChatSessionSharePreview,
        isCurrent: () -> Boolean,
        handOff: (Intent) -> Boolean,
    ): Boolean {
        var file: File? = null
        var handedOff = false
        try {
            val intent = withContext(Dispatchers.IO) {
                if (!isSharePreviewCurrent(preview, isCurrent)) return@withContext null
                val subject = context.getString(R.string.chat_share_subject)
                val (mime, extension) = when (preview.format) {
                    ShareFormat.MARKDOWN -> "text/markdown" to "md"
                    ShareFormat.PLAIN_TEXT -> "text/plain" to "txt"
                    ShareFormat.HTML -> "text/html" to "html"
                    ShareFormat.PDF -> "application/pdf" to "pdf"
                }
                val output = if (preview.format == ShareFormat.PDF) {
                    ConversationExporter.exportToPdf(context, preview.pdfMessages, preview.exportTitle, preview.locale)
                } else if (preview.attachmentCount > 0) {
                    val text = checkNotNull(preview.renderedText)
                    ShareIntentHelper.writeShareFile(context, "Mulin-chat", extension, text.encodeToByteArray())
                } else {
                    null
                }
                file = output
                val prepared = if (output != null) {
                    ShareIntentHelper.buildFileIntent(context, output, mime, subject)
                } else {
                    ShareIntentHelper.buildTextOrFileIntent(
                        context, mime, checkNotNull(preview.renderedText), subject, "Mulin-chat", extension,
                    )
                }
                // A large file can outlast edits or a change in sharing permission.
                prepared.takeIf { isSharePreviewCurrent(preview, isCurrent) }
            } ?: return false
            if (isCurrent()) {
                handedOff = handOff(intent)
                if (handedOff) recordSessionShare(preview)
            }
            return handedOff
        } finally {
            val output = file
            if (!handedOff && output != null) {
                withContext(Dispatchers.IO + NonCancellable) {
                    if (output.exists()) output.delete()
                }
            }
        }
    }

    internal suspend fun isSharePreviewCurrent(preview: ChatSessionSharePreview, isCurrent: () -> Boolean): Boolean {
        if (!isCurrent()) return false
        val session = sessionRepository.getSessionById(preview.request.sessionId) ?: return false
        if (session.deletedAt != null || session.title != preview.sessionTitleValue) return false
        if (readShareMessages(preview.request) != preview.sourceMessages) return false
        if (preview.includesReasoning && !settings.chatPreferencesFlow.first().showReasoning) return false
        return settings.shareTemplateFlow.first() == preview.template && isCurrent()
    }

    private fun recordSessionShare(preview: ChatSessionSharePreview) {
        auditLogger?.log(
            category = "user_action",
            action = "export_session",
            target = preview.request.sessionId,
            detail = mapOf("format" to preview.format.name.lowercase(Locale.ROOT)),
        )
    }

    private suspend fun readShareMessages(request: ChatSessionExportRequest): List<UIMessage>? =
        selectExportMessages(sessionRepository.readMessagesForExport(request.sessionId), request.selection)

    private fun shareModelName(state: ChatUiState, format: ShareFormat, template: ShareTemplateConfig): String? =
        if (SessionShareField.MODEL.isIncluded(format, template)) modelName(state) else null

    private fun modelName(state: ChatUiState): String {
        val model = state.providers.firstOrNull { it.id == state.activeProviderId }
            ?.models?.firstOrNull { it.id == state.selectedModelId }
        val name = model?.name ?: model?.id ?: auditStateString(localizeString, R.string.stats_unknown_model, "未知模型")
        return VerificationPrivacy.readable(name)
    }

    /**
     * v0.29 P0-3: 导出当前会话为 Markdown 文本(用于分享/导出)。
     */
    suspend fun exportSessionAsMarkdown(
        state: ChatUiState = accessor.snapshot,
        honorTemplateFormat: Boolean = true,
        selection: ConversationTree? = null,
        plainText: Boolean = false,
    ): String {
        val tpl = settings.shareTemplateFlow.first()
        val title = if (tpl.customTitle.isNotBlank()) {
            VerificationPrivacy.readable(tpl.customTitle)
        } else {
            resolveTitle(state)
        }
        val md = renderMarkdown(title, if (tpl.includeModelName) modelName(state) else null, tpl, loadAllMessages(state, selection))

        val output = when (if (plainText) "plain_text" else tpl.format.takeIf { honorTemplateFormat }) {
            "plain_text" ->
                md
                    .replace("**", "")
                    .replace(ExportQuotePrefix, "")
                    .replace(ExportHeadingPrefix, "")
                    .replace(ExportSubheadingPrefix, "")
                    .replace(ExportMoodTag, "")
            "html" -> markdownToHtml(md)
            else -> md
        }
        auditLogger?.log(
            category = "user_action",
            action = "export_session",
            target = resolveSessionId(state).orEmpty(),
            detail = mapOf("format" to if (plainText) "plain_text" else "markdown"),
        )
        return output
    }

    private fun renderMarkdown(title: String, modelName: String?, tpl: ShareTemplateConfig, messages: List<UIMessage>): String =
        buildString {
            append("# ").append(title).append("\n\n")
            val includeTimestamp = SessionShareField.TIMESTAMP.isIncluded(ShareFormat.MARKDOWN, tpl)
            if (includeTimestamp) {
                val now = java.text.SimpleDateFormat(MuseDateFormats.DATE_TIME_FULL, Locale.getDefault()).format(java.util.Date())
                append("> ").append(auditStateString(localizeString, R.string.audit_export_time, "导出时间: %1\$s", now)).append("  \n")
            }
            if (modelName != null) {
                append("> ").append(auditStateString(localizeString, R.string.audit_export_model, "模型: %1\$s", modelName)).append("  \n")
            }
            if (includeTimestamp || modelName != null) append("\n")

            var totalChars = 0
            messages.forEach { msg ->
                val body = exportBody(msg)
                append("**").append(exportRole(msg)).append("**: ").append(body).append("\n\n")
                totalChars += body.length
                if (tpl.includeMoodBlock && !msg.mood.isNullOrBlank()) {
                    append("<mood>\n").append(msg.mood).append("\n</mood>\n\n")
                }
                if (tpl.includeReasoning && !msg.reasoning.isNullOrBlank()) {
                    append("### ").append(auditStateString(localizeString, R.string.chat_reasoning_title, "思考过程"))
                        .append("\n\n").append(msg.reasoning).append("\n\n")
                }
            }
            if (SessionShareField.TOKEN_COUNT.isIncluded(ShareFormat.MARKDOWN, tpl)) {
                append(
                    "> ",
                ).append(auditStateString(localizeString, R.string.audit_export_estimated_tokens, "估算 Token: ~%1\$d", totalChars / 3))
                    .append("  \n\n")
            }
        }

    /**
     * 功能4: 导出当前会话为 JSON 格式。
     */
    suspend fun exportSessionAsJson(): String {
        val state = accessor.snapshot
        val title = resolveTitle(state)
        val model = state.providers.firstOrNull { it.id == state.activeProviderId }
            ?.models?.firstOrNull { it.id == state.selectedModelId }
        val modelName = VerificationPrivacy.readable(model?.name ?: model?.id ?: "")
        val now = java.text.SimpleDateFormat(MuseDateFormats.DATE_TIME_FULL, java.util.Locale.getDefault())
            .format(java.util.Date())

        val allMessages = loadAllMessages(state)
        val exportMessages = allMessages.map { msg ->
            ExportMessage(
                role = msg.role.name,
                content = msg.content,
                mood = msg.mood,
                reasoning = msg.reasoning,
                createdAt = msg.createdAt,
                callReceipt = msg.callReceipt,
            )
        }

        val export = ExportSession(
            title = title,
            model = modelName,
            exportedAt = now,
            messages = exportMessages,
        )
        val output = json.encodeToString(export)
        auditLogger?.log(
            category = "user_action",
            action = "export_session",
            target = resolveSessionId(state).orEmpty(),
            detail = mapOf("format" to "json"),
        )
        return output
    }

    /**
     * 功能4: 导出当前会话为纯文本格式。
     */
    suspend fun exportSessionAsPlainText(state: ChatUiState = accessor.snapshot, selection: ConversationTree? = null): String {
        val output = renderPlainText(resolveTitle(state), loadAllMessages(state, selection))
        auditLogger?.log(
            category = "user_action",
            action = "export_session",
            target = resolveSessionId(state).orEmpty(),
            detail = mapOf("format" to "plain_text"),
        )
        return output
    }

    private fun renderPlainText(title: String, messages: List<UIMessage>): String = buildString {
        append(title).append("\n")
        append("=".repeat(title.length)).append("\n\n")
        messages.forEach { msg ->
            append("[").append(exportRole(msg)).append("]\n").append(exportBody(msg)).append("\n\n")
        }
    }

    /**
     * 功能4: 统一导出入口 — 根据 format 返回对应内容的 MIME 类型和文本。
     */
    suspend fun exportSession(format: ExportFormat): Pair<String, String> {
        return when (format) {
            ExportFormat.MARKDOWN -> "text/markdown" to exportSessionAsMarkdown()
            ExportFormat.PLAIN_TEXT -> "text/plain" to exportSessionAsPlainText()
            ExportFormat.JSON -> "application/json" to exportSessionAsJson()
        }
    }

    /**
     * 导出当前会话为单文件 HTML(内联 CSS + base64 图片,无外链;CDN 已移除)。
     *
     * 委托至 [io.zer0.muse.data.export.ConversationExporter.exportToHtml],
     * 消息列表与标题的加载逻辑与 [exportSessionAsMarkdown] 一致。
     */
    suspend fun exportSessionAsHtml(state: ChatUiState = accessor.snapshot, selection: ConversationTree? = null): String {
        val title = resolveTitle(state)
        val messages = loadAllMessages(state, selection)
        // C-24: HTML 路径无 Context 可取应用 locale,用系统默认 locale 决定导出文案语言。
        val locale = java.util.Locale.getDefault()
        val output = io.zer0.muse.data.export.ConversationExporter.exportToHtml(messages, title, locale)
        auditLogger?.log(
            category = "user_action",
            action = "export_session",
            target = resolveSessionId(state).orEmpty(),
            detail = mapOf("format" to "html"),
        )
        return output
    }

    /**
     * 导出当前会话为 PDF 文件(Android 原生 PdfDocument 渲染,A4 分页)。
     *
     * 委托至 [io.zer0.muse.data.export.ConversationExporter.exportToPdf],
     * 返回的文件位于 cacheDir/export/,通过 FileProvider 暴露给分享 Intent。
     */
    suspend fun exportSessionAsPdf(
        context: android.content.Context,
        state: ChatUiState = accessor.snapshot,
        selection: ConversationTree? = null,
    ): java.io.File {
        val title = resolveTitle(state)
        val messages = loadAllMessages(state, selection)
        // C-24: 用系统默认 locale 决定 PDF 内角色标签/日期等文案语言。
        val locale = java.util.Locale.getDefault()
        val output = io.zer0.muse.data.export.ConversationExporter.exportToPdf(context, messages, title, locale)
        auditLogger?.log(
            category = "user_action",
            action = "export_session",
            target = resolveSessionId(state).orEmpty(),
            detail = mapOf("format" to "pdf"),
        )
        return output
    }

    /** 解析当前会话标题(空标题回退为 "muse 对话")。 */
    private fun resolveTitle(state: ChatUiState): String {
        val sessionId = resolveSessionId(state)
        return state.sessions.find {
            it.id == sessionId
        }?.title?.takeIf { it.isNotBlank() }?.let(VerificationPrivacy::readable) ?: defaultTitle()
    }

    private fun defaultTitle(): String = auditStateString(localizeString, R.string.audit_export_default_title, "沐聆对话")

    private fun exportRole(message: UIMessage): String {
        message.callReceipt?.let { return ConversationExporter.callLabel(it, Locale.getDefault()) }
        val isUser = message.role == MessageRole.USER
        return auditStateString(
            localizeString,
            if (isUser) R.string.worldbook_inject_target_user else R.string.worldbook_inject_target_assistant,
            if (isUser) "用户" else "助手",
        )
    }

    private fun exportBody(message: UIMessage): String = message.callReceipt?.let { ConversationExporter.callBody(it, Locale.getDefault()) }
        ?: chatShareBody(message.content, message.role == MessageRole.USER)

    private suspend fun loadAllMessages(state: ChatUiState, selection: ConversationTree? = null): List<UIMessage> {
        val sessionId = resolveSessionId(state)
        val messages = if (sessionId != null) {
            val persisted = sessionRepository.readMessagesForExport(sessionId)
            // Archive callers keep the full history. A share request supplies the branch captured when the menu opened.
            if (selection == null) persisted else checkNotNull(selectExportMessages(persisted, selection))
        } else {
            accessor.messagesSnapshot
        }
        return messages.map(UIMessage::withoutVerificationValues)
    }

    private fun selectExportMessages(persisted: List<UIMessage>, selection: ConversationTree): List<UIMessage>? {
        val full = ConversationTree.build(persisted, selection)
        val anchor = selection.lastDisplayedQuestion?.id
        val branch = if (anchor == null) full else full.selectMessageVersion(anchor) ?: return null
        val selected = branch.displayMessages
        // The selected branch may extend beyond the loaded page, but a missing selection cannot fall back.
        val selectedIds = selected.mapTo(HashSet()) { it.id }
        return selected.takeIf { selection.displayMessages.all { it.id in selectedIds } }
    }

    private fun resolveSessionId(state: ChatUiState): String? = if (state.isAgentMode) state.agentSessionId else state.currentSessionId

    /**
     * v0.32: 极简 Markdown → HTML 转换(分享模板 html 格式用,不引入额外依赖)。
     *
     * C-09: 消息正文来自用户/LLM(不可信),原实现把 md 原文直接插入 body,
     * 可被 `<script>`/`</...>` 注入。这里先对 `& < >` 做 HTML 转义再去掉标记语法,
     * 既防注入又保留 markdown 渲染效果;`<mood>` 块是内部约定标签,转义后形如
     * `&lt;mood&gt;`,对应正则匹配转义形态(内容仍按原样进 <pre> 展示)。
     */
    private fun markdownToHtml(md: String): String {
        val body = md
            .replace("&", "&amp;")
            .replace("<", "&lt;")
            .replace(">", "&gt;")
            .replace(ExportSubheading, "<h3>$1</h3>")
            .replace(ExportHeading, "<h1>$1</h1>")
            .replace(ExportStrong, "<strong>$1</strong>")
            .replace(ExportQuote, "<blockquote>$1</blockquote>")
            .replace(ExportMoodBlock, "<pre><code>mood\n$1\n</code></pre>")
            .replace("\n\n", "</p><p>")
        return "<!DOCTYPE html><html><body><p>$body</p></body></html>"
    }
}
