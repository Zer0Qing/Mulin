package io.zer0.muse.ui.chat

import androidx.annotation.StringRes
import io.zer0.ai.core.CallReceipt
import io.zer0.ai.core.MessageRole
import io.zer0.ai.core.UIMessage
import io.zer0.muse.R
import io.zer0.muse.data.SettingsRepository
import io.zer0.muse.data.audit.AuditLogger
import io.zer0.muse.data.export.ConversationExporter
import io.zer0.muse.data.session.SessionRepository
import io.zer0.muse.ui.theme.MuseDateFormats
import kotlinx.coroutines.flow.first
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.util.Locale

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

    /**
     * v0.29 P0-3: 导出当前会话为 Markdown 文本(用于分享/导出)。
     */
    suspend fun exportSessionAsMarkdown(state: ChatUiState = accessor.snapshot, honorTemplateFormat: Boolean = true): String {
        val tpl = settings.shareTemplateFlow.first()
        val title = if (tpl.customTitle.isNotBlank()) {
            tpl.customTitle
        } else {
            resolveTitle(state)
        }
        val sb = StringBuilder()
        sb.append("# ").append(title).append("\n\n")

        val meta = mutableListOf<String>()
        if (tpl.includeTimestamp) {
            val now = java.text.SimpleDateFormat(MuseDateFormats.DATE_TIME_FULL, java.util.Locale.getDefault())
                .format(java.util.Date())
            meta.add(auditStateString(localizeString, R.string.audit_export_time, "导出时间: %1\$s", now))
        }
        if (tpl.includeModelName) {
            val model = state.providers.firstOrNull { it.id == state.activeProviderId }
                ?.models?.firstOrNull { it.id == state.selectedModelId }
            val modelName = model?.name ?: model?.id ?: auditStateString(localizeString, R.string.stats_unknown_model, "未知模型")
            meta.add(auditStateString(localizeString, R.string.audit_export_model, "模型: %1\$s", modelName))
        }
        meta.forEach { sb.append("> ").append(it).append("  \n") }
        if (meta.isNotEmpty()) sb.append("\n")

        val allMessages = loadAllMessages(state)

        var totalChars = 0
        allMessages.forEach { msg ->
            val role = exportRole(msg)
            val body = exportBody(msg)
            sb.append("**").append(role).append("**: ").append(body).append("\n\n")
            totalChars += body.length
            if (tpl.includeMoodBlock && !msg.mood.isNullOrBlank()) {
                sb.append("<mood>\n").append(msg.mood).append("\n</mood>\n\n")
            }
            if (tpl.includeReasoning && !msg.reasoning.isNullOrBlank()) {
                sb.append("### ").append(auditStateString(localizeString, R.string.chat_reasoning_title, "思考过程"))
                    .append("\n\n").append(msg.reasoning).append("\n\n")
            }
        }

        if (tpl.includeTokenCount) {
            val estTokens = totalChars / 3
            sb.append("> ").append(auditStateString(localizeString, R.string.audit_export_estimated_tokens, "估算 Token: ~%1\$d", estTokens))
                .append("  \n\n")
        }

        val output = when (tpl.format.takeIf { honorTemplateFormat }) {
            "plain_text" -> sb.toString()
                .replace("**", "")
                .replace(ExportQuotePrefix, "")
                .replace(ExportHeadingPrefix, "")
                .replace(ExportSubheadingPrefix, "")
                .replace(ExportMoodTag, "")
            "html" -> markdownToHtml(sb.toString())
            else -> sb.toString()
        }
        auditLogger?.log(
            category = "user_action",
            action = "export_session",
            target = resolveSessionId(state).orEmpty(),
            detail = mapOf("format" to "markdown"),
        )
        return output
    }

    /**
     * 功能4: 导出当前会话为 JSON 格式。
     */
    suspend fun exportSessionAsJson(): String {
        val state = accessor.snapshot
        val title = resolveTitle(state)
        val model = state.providers.firstOrNull { it.id == state.activeProviderId }
            ?.models?.firstOrNull { it.id == state.selectedModelId }
        val modelName = model?.name ?: model?.id ?: ""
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
    suspend fun exportSessionAsPlainText(): String {
        val state = accessor.snapshot
        val title = resolveTitle(state)
        val sb = StringBuilder()
        sb.append(title).append("\n")
        sb.append("=".repeat(title.length)).append("\n\n")

        val allMessages = loadAllMessages(state)
        allMessages.forEach { msg ->
            sb.append("[").append(exportRole(msg)).append("]\n").append(exportBody(msg)).append("\n\n")
        }
        val output = sb.toString()
        auditLogger?.log(
            category = "user_action",
            action = "export_session",
            target = resolveSessionId(state).orEmpty(),
            detail = mapOf("format" to "plain_text"),
        )
        return output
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
    suspend fun exportSessionAsHtml(state: ChatUiState = accessor.snapshot): String {
        val title = resolveTitle(state)
        val messages = loadAllMessages(state)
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
    suspend fun exportSessionAsPdf(context: android.content.Context, state: ChatUiState = accessor.snapshot): java.io.File {
        val title = resolveTitle(state)
        val messages = loadAllMessages(state)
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
        }?.title?.takeIf { it.isNotBlank() } ?: auditStateString(localizeString, R.string.audit_export_default_title, "沐聆对话")
    }

    private fun exportRole(message: UIMessage): String {
        message.callReceipt?.let { return ConversationExporter.callLabel(it, Locale.getDefault()) }
        val isUser = message.role == MessageRole.USER
        return auditStateString(
            localizeString,
            if (isUser) R.string.worldbook_inject_target_user else R.string.worldbook_inject_target_assistant,
            if (isUser) "用户" else "助手",
        )
    }

    private fun exportBody(message: UIMessage): String =
        message.callReceipt?.let { ConversationExporter.callBody(it, Locale.getDefault()) }
            ?: chatShareBody(message.content, message.role == MessageRole.USER)

    private suspend fun loadAllMessages(state: ChatUiState): List<UIMessage> {
        val sessionId = resolveSessionId(state)
        return if (sessionId != null) {
            sessionRepository.readMessagesForExport(sessionId)
        } else {
            accessor.messagesSnapshot
        }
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
