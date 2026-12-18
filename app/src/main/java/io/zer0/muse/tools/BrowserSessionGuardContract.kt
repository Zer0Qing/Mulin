package io.zer0.muse.tools

/**
 * 接管预览：只能展示被接管那个明确标签的当前域名与截图时间，不跨标签借用。
 */
data class BrowserTakeoverPreview(
    val tabId: String,
    val url: String,
    val host: String,
    val capturedAtMs: Long,
)

/** 接管期间助手动作被拦下的原因。 */
sealed interface AssistantTakeoverBlock {
    /** 标签正在人工接管中，助手不能并行点击/输入。 */
    data class TakenOver(val tabId: String, val host: String) : AssistantTakeoverBlock

    /** 接管期间网页已跳转或切过账号，旧坐标/旧登录校验已失效。 */
    data class StaleCoordinate(val tabId: String, val reason: String) : AssistantTakeoverBlock
}

/**
 * 网页接管的标签级闸门。
 *
 * 核心不变量：
 * 1. 接管只绑定一个明确标签（[tabId]）；预览只能给出这个标签的域名和截图时间。
 * 2. 接管期间网页跳转或切账号都会递增坐标/账号版本，旧坐标立即失效。
 * 3. 接管未结束前，助手对该标签的点击/输入一律被拦，只能等用户点「交还」。
 */
class BrowserTakeoverSessionGuard(
    private val clock: () -> Long = { System.currentTimeMillis() },
) {
    private class Takeover(
        var preview: BrowserTakeoverPreview,
        var coordinateVersion: Long = 0L,
        var accountVersion: Long = 0L,
    ) {
        fun token(): Long = coordinateVersion * 31L + accountVersion
    }

    private val takeovers = LinkedHashMap<String, Takeover>()

    /** 对明确标签开始接管，返回它的预览（域名 + 截图时间）。 */
    fun begin(tabId: String, url: String, capturedAtMs: Long = clock()): BrowserTakeoverPreview? {
        if (tabId.isBlank()) return null
        val host = hostOf(url) ?: return null
        val preview = BrowserTakeoverPreview(tabId = tabId, url = url, host = host, capturedAtMs = capturedAtMs)
        takeovers[tabId] = Takeover(preview)
        return preview
    }

    /** 只有被接管标签才有预览；其他标签不借用。 */
    fun preview(tabId: String): BrowserTakeoverPreview? = takeovers[tabId]?.preview

    fun isTakenOver(tabId: String): Boolean = takeovers.containsKey(tabId)

    /** 接管期间网页跳转：更新预览域名/截图时间，同时让旧坐标失效。 */
    fun onPageChanged(tabId: String, url: String, capturedAtMs: Long = clock()): BrowserTakeoverPreview? {
        val current = takeovers[tabId] ?: return null
        val host = hostOf(url) ?: return null
        current.preview = current.preview.copy(url = url, host = host, capturedAtMs = capturedAtMs)
        current.coordinateVersion += 1L
        return current.preview
    }

    /** 接管期间切账号：旧登录校验与旧坐标一起失效。 */
    fun onAccountSwitched(tabId: String): Boolean {
        val current = takeovers[tabId] ?: return false
        current.coordinateVersion += 1L
        current.accountVersion += 1L
        return true
    }

    /** 当前坐标令牌；调用方取页面后保存，动作前回传比对。 */
    fun coordinateToken(tabId: String): Long? = takeovers[tabId]?.token()

    /** 助手能否在该标签上执行动作；接管中或坐标过期都返回拦截原因。 */
    fun assistantActionBlocked(tabId: String, expectedCoordinate: Long? = null): AssistantTakeoverBlock? {
        val current = takeovers[tabId] ?: return null
        if (expectedCoordinate != null && expectedCoordinate != current.token()) {
            return AssistantTakeoverBlock.StaleCoordinate(tabId, "页面已跳转或切过账号")
        }
        return AssistantTakeoverBlock.TakenOver(tabId, current.preview.host)
    }

    /** 用户点「交还」：结束接管并返回最后确认的页面；逾期/未接管返回 null。 */
    fun end(tabId: String, settledUrl: String? = null, capturedAtMs: Long = clock()): BrowserTakeoverPreview? {
        val current = takeovers.remove(tabId) ?: return null
        val host = settledUrl?.let(::hostOf) ?: return current.preview
        return current.preview.copy(url = settledUrl, host = host, capturedAtMs = capturedAtMs)
    }

    fun clear() {
        takeovers.clear()
    }

    private fun hostOf(url: String): String? =
        extractCanonicalOrigin(url)?.substringAfter("://")?.substringBefore('/')?.substringBefore(':')?.takeIf { it.isNotBlank() }
}

/**
 * 浏览器会话内单个标签页的快照与草稿状态。
 */
data class BrowserTabSnapshot(
    val tabId: String,
    val sessionId: String,
    val currentUrl: String,
    val currentOrigin: String?,
    val title: String,
    val snapshotVersion: Long,
    val hasUnsavedFormDraft: Boolean = false,
    val formDraftSummary: String? = null,
)

/**
 * Agent 请求打开页面时的标签决策结果。
 */
sealed interface AgentTabOpenResult {
    /** 当前活动标签有未保存表单草稿，强制在新标签打开以保护原表单。 */
    data class OpenedInNewTabPreservingDraft(
        val newTab: BrowserTabSnapshot,
        val preservedDraftTab: BrowserTabSnapshot,
    ) : AgentTabOpenResult

    /** 当前活动标签无未保存草稿，在当前标签内导航并递增快照版本。 */
    data class NavigatedInActiveTab(
        val updatedTab: BrowserTabSnapshot,
    ) : AgentTabOpenResult

    /** 会话尚无活动标签，创建首个标签。 */
    data class OpenedInitialTab(
        val newTab: BrowserTabSnapshot,
    ) : AgentTabOpenResult
}

/**
 * 基于快照版本的页面控件操作校验结果。
 */
sealed interface ElementActionValidation {
    data class Valid(
        val tab: BrowserTabSnapshot,
        val elementRef: String,
    ) : ElementActionValidation

    data class RejectedTabNotFound(
        val sessionId: String,
        val tabId: String,
    ) : ElementActionValidation

    /** DOM 重绘或页面导航导致快照版本过期，必须重新读取页面结构。 */
    data class RejectedStaleSnapshot(
        val sessionId: String,
        val tabId: String,
        val expectedVersion: Long,
        val actualVersion: Long,
        val requiresResnapshot: Boolean = true,
    ) : ElementActionValidation
}

/**
 * 浏览器数据清理作用域，确保清理单个会话或单个站点不影响其他独立会话的登录态。
 */
enum class BrowserDataClearScope {
    SINGLE_SITE_IN_SESSION,
    SESSION_ONLY,
    ALL_SESSIONS,
}

/**
 * 按会话隔离的浏览器标签页与快照版本账本。
 *
 * 核心不变量：
 * 1. 会话 A 的标签创建、导航、关闭与数据清理绝不影响会话 B。
 * 2. 每次 DOM 重绘或页面导航都会单调递增 [BrowserTabSnapshot.snapshotVersion]，
 *    使用旧快照版本提交控件交互会被拒绝并要求重读。
 * 3. 当用户当前活动标签存在未保存表单草稿时，Agent 触发的新页面必须在独立新标签中打开。
 */
class BrowserSessionTabGuard {
    private val tabsBySession = LinkedHashMap<String, MutableList<BrowserTabSnapshot>>()
    private val activeTabIdBySession = LinkedHashMap<String, String>()
    private val loggedInOriginsBySession = LinkedHashMap<String, MutableSet<String>>()
    private var nextTabSeq: Long = 1L

    fun openUserTab(
        sessionId: String,
        url: String,
        title: String = "",
        hasUnsavedFormDraft: Boolean = false,
        formDraftSummary: String? = null,
    ): BrowserTabSnapshot {
        require(sessionId.isNotBlank()) { "sessionId must not be blank" }
        val tab = BrowserTabSnapshot(
            tabId = "tab-${nextTabSeq++}",
            sessionId = sessionId,
            currentUrl = url,
            currentOrigin = extractCanonicalOrigin(url),
            title = title,
            snapshotVersion = 1L,
            hasUnsavedFormDraft = hasUnsavedFormDraft,
            formDraftSummary = formDraftSummary,
        )
        tabsBySession.getOrPut(sessionId) { mutableListOf() }.add(tab)
        activeTabIdBySession[sessionId] = tab.tabId
        return tab
    }

    fun markFormDraftState(
        sessionId: String,
        tabId: String,
        hasUnsavedDraft: Boolean,
        summary: String? = null,
    ): BrowserTabSnapshot? {
        return updateTab(sessionId, tabId) { existing ->
            existing.copy(
                hasUnsavedFormDraft = hasUnsavedDraft,
                formDraftSummary = if (hasUnsavedDraft) summary else null,
            )
        }
    }

    /**
     * Agent 触发打开网页：若当前活动标签存在未保存表单草稿，则强制在新标签打开，
     * 完整保留原标签 URL、快照版本与表单草稿状态。
     */
    fun openAgentPage(
        sessionId: String,
        url: String,
        title: String = "",
    ): AgentTabOpenResult {
        require(sessionId.isNotBlank()) { "sessionId must not be blank" }
        val activeTab = getActiveTab(sessionId)
            ?: return AgentTabOpenResult.OpenedInitialTab(openUserTab(sessionId, url, title))

        if (activeTab.hasUnsavedFormDraft) {
            val newTab = openUserTab(sessionId = sessionId, url = url, title = title)
            return AgentTabOpenResult.OpenedInNewTabPreservingDraft(
                newTab = newTab,
                preservedDraftTab = activeTab,
            )
        }

        val updated = recordNavigation(sessionId, activeTab.tabId, url, title)
            ?: return AgentTabOpenResult.OpenedInitialTab(openUserTab(sessionId, url, title))
        return AgentTabOpenResult.NavigatedInActiveTab(updated)
    }

    /** 记录 DOM 重绘，递增快照版本以使旧控件引用失效。 */
    fun recordDomRepaint(sessionId: String, tabId: String): BrowserTabSnapshot? {
        return updateTab(sessionId, tabId) { existing ->
            existing.copy(snapshotVersion = existing.snapshotVersion + 1L)
        }
    }

    /** 记录页面导航，更新 URL/源并递增快照版本。 */
    fun recordNavigation(
        sessionId: String,
        tabId: String,
        newUrl: String,
        newTitle: String? = null,
    ): BrowserTabSnapshot? {
        return updateTab(sessionId, tabId) { existing ->
            val newOrigin = extractCanonicalOrigin(newUrl)
            val originChanged = newOrigin != existing.currentOrigin
            existing.copy(
                currentUrl = newUrl,
                currentOrigin = newOrigin,
                title = newTitle ?: existing.title,
                snapshotVersion = existing.snapshotVersion + 1L,
                hasUnsavedFormDraft = if (originChanged) false else existing.hasUnsavedFormDraft,
                formDraftSummary = if (originChanged) null else existing.formDraftSummary,
            )
        }
    }

    /** 校验控件操作所使用的快照版本是否与当前标签一致。 */
    fun validateElementAction(
        sessionId: String,
        tabId: String,
        expectedSnapshotVersion: Long,
        elementRef: String,
    ): ElementActionValidation {
        val tab = findTab(sessionId, tabId)
            ?: return ElementActionValidation.RejectedTabNotFound(sessionId = sessionId, tabId = tabId)
        if (tab.snapshotVersion != expectedSnapshotVersion) {
            return ElementActionValidation.RejectedStaleSnapshot(
                sessionId = sessionId,
                tabId = tabId,
                expectedVersion = expectedSnapshotVersion,
                actualVersion = tab.snapshotVersion,
            )
        }
        return ElementActionValidation.Valid(tab = tab, elementRef = elementRef)
    }

    /** 仅关闭指定会话内的单个标签，绝不影响其他会话。 */
    fun closeTab(sessionId: String, tabId: String): Boolean {
        val list = tabsBySession[sessionId] ?: return false
        val removed = list.removeAll { it.tabId == tabId }
        if (!removed) return false
        if (activeTabIdBySession[sessionId] == tabId) {
            val replacement = list.lastOrNull()?.tabId
            if (replacement != null) {
                activeTabIdBySession[sessionId] = replacement
            } else {
                activeTabIdBySession.remove(sessionId)
            }
        }
        if (list.isEmpty()) {
            tabsBySession.remove(sessionId)
        }
        return true
    }

    /** 仅关闭指定会话的全部标签，其他会话保持原样。 */
    fun closeSession(sessionId: String) {
        tabsBySession.remove(sessionId)
        activeTabIdBySession.remove(sessionId)
    }

    fun recordSessionLogin(sessionId: String, siteUrl: String): Boolean {
        val origin = extractCanonicalOrigin(siteUrl) ?: return false
        loggedInOriginsBySession.getOrPut(sessionId) { linkedSetOf() }.add(origin)
        return true
    }

    fun isSiteLoggedIn(sessionId: String, siteUrl: String): Boolean {
        val origin = extractCanonicalOrigin(siteUrl) ?: return false
        return loggedInOriginsBySession[sessionId]?.contains(origin) == true
    }

    /** 按显式作用域清理站点/会话登录数据，保证跨会话隔离。 */
    fun clearBrowsingData(
        scope: BrowserDataClearScope,
        sessionId: String? = null,
        siteUrl: String? = null,
    ): Int {
        return when (scope) {
            BrowserDataClearScope.SINGLE_SITE_IN_SESSION -> {
                val sid = sessionId ?: return 0
                val origin = siteUrl?.let(::extractCanonicalOrigin) ?: return 0
                val set = loggedInOriginsBySession[sid] ?: return 0
                if (set.remove(origin)) 1 else 0
            }
            BrowserDataClearScope.SESSION_ONLY -> {
                val sid = sessionId ?: return 0
                val removedCount = loggedInOriginsBySession.remove(sid)?.size ?: 0
                removedCount
            }
            BrowserDataClearScope.ALL_SESSIONS -> {
                val total = loggedInOriginsBySession.values.sumOf { it.size }
                loggedInOriginsBySession.clear()
                total
            }
        }
    }

    fun tabsForSession(sessionId: String): List<BrowserTabSnapshot> =
        tabsBySession[sessionId]?.toList().orEmpty()

    fun getActiveTab(sessionId: String): BrowserTabSnapshot? {
        val activeId = activeTabIdBySession[sessionId] ?: return null
        return findTab(sessionId, activeId)
    }

    fun findTab(sessionId: String, tabId: String): BrowserTabSnapshot? =
        tabsBySession[sessionId]?.firstOrNull { it.tabId == tabId }

    private fun updateTab(
        sessionId: String,
        tabId: String,
        transform: (BrowserTabSnapshot) -> BrowserTabSnapshot,
    ): BrowserTabSnapshot? {
        val list = tabsBySession[sessionId] ?: return null
        val idx = list.indexOfFirst { it.tabId == tabId }
        if (idx < 0) return null
        val updated = transform(list[idx])
        list[idx] = updated
        return updated
    }
}

/**
 * 需要绑定原始审批站点的高敏浏览器动作类型。
 */
enum class BrowserSensitiveActionType {
    LOCAL_FILE_UPLOAD,
    SENSITIVE_FORM_SUBMIT,
    CREDENTIAL_SUBMISSION,
    PAGE_SCRIPT_EXECUTION,
}

data class BrowserOriginCheckRequest(
    val actionType: BrowserSensitiveActionType,
    val approvedUrl: String,
    val currentPageUrl: String,
    val approvedViaSystemPicker: Boolean = false,
    val approvedFileUri: String? = null,
    val currentFileUri: String? = null,
)

sealed interface BrowserOriginVerdict {
    data class Allowed(
        val origin: String,
        val actionType: BrowserSensitiveActionType,
    ) : BrowserOriginVerdict

    /** 审批后页面发生跨源跳转，阻止动作执行并明确标记未送出。 */
    data class BlockedCrossOriginRedirect(
        val approvedOrigin: String,
        val actualOrigin: String,
        val actionType: BrowserSensitiveActionType,
        val delivered: Boolean = false,
    ) : BrowserOriginVerdict

    /** URL 格式非法或协议不受信任（如 javascript:/data:/file:），一律保守拦截。 */
    data class BlockedInvalidOrUntrustedOrigin(
        val reason: String,
        val delivered: Boolean = false,
    ) : BrowserOriginVerdict

    /** 本地文件上传缺少系统选择器授权或审批文件 URI 发生变更。 */
    data class BlockedUnverifiedFileUpload(
        val reason: String,
        val delivered: Boolean = false,
    ) : BrowserOriginVerdict
}

/**
 * 跨源重定向与本地文件上传核验闸门：
 * 审批时绑定规范源（scheme + host + 非默认端口），执行前必须与当前页面源完全一致。
 * 本地文件上传额外要求来自系统选择器授权且文件 URI 未被替换。
 */
fun verifyBrowserActionOrigin(request: BrowserOriginCheckRequest): BrowserOriginVerdict {
    val approvedOrigin = extractCanonicalOrigin(request.approvedUrl)
        ?: return BrowserOriginVerdict.BlockedInvalidOrUntrustedOrigin("APPROVED_URL_INVALID_OR_UNTRUSTED")
    val currentOrigin = extractCanonicalOrigin(request.currentPageUrl)
        ?: return BrowserOriginVerdict.BlockedInvalidOrUntrustedOrigin("CURRENT_URL_INVALID_OR_UNTRUSTED")

    if (approvedOrigin != currentOrigin) {
        return BrowserOriginVerdict.BlockedCrossOriginRedirect(
            approvedOrigin = approvedOrigin,
            actualOrigin = currentOrigin,
            actionType = request.actionType,
            delivered = false,
        )
    }

    if (request.actionType == BrowserSensitiveActionType.LOCAL_FILE_UPLOAD) {
        if (!request.approvedViaSystemPicker) {
            return BrowserOriginVerdict.BlockedUnverifiedFileUpload("SYSTEM_PICKER_CONSENT_REQUIRED")
        }
        val approvedFile = request.approvedFileUri?.trim().orEmpty()
        val currentFile = request.currentFileUri?.trim().orEmpty()
        if (approvedFile.isEmpty() || approvedFile != currentFile) {
            return BrowserOriginVerdict.BlockedUnverifiedFileUpload("APPROVED_FILE_URI_MISMATCH")
        }
    }

    return BrowserOriginVerdict.Allowed(
        origin = currentOrigin,
        actionType = request.actionType,
    )
}

/**
 * 纯 Kotlin 规范源提取器，仅接受 http/https，规范化小写与默认端口（http:80 / https:443），
 * 拒绝含 userinfo、空白字符、非 HTTP 协议或畸形主机名的输入。
 */
fun extractCanonicalOrigin(rawUrl: String): String? {
    val trimmed = rawUrl.trim()
    if (trimmed.isEmpty() || trimmed.any { it.isWhitespace() || it.isISOControl() }) return null
    val schemeSep = trimmed.indexOf("://")
    if (schemeSep <= 0) return null

    val scheme = trimmed.substring(0, schemeSep).lowercase()
    if (scheme != "http" && scheme != "https") return null

    val afterScheme = trimmed.substring(schemeSep + 3)
    if (afterScheme.isEmpty()) return null
    val authorityEnd = afterScheme.indexOfFirst { it == '/' || it == '?' || it == '#' }
    val authority = if (authorityEnd < 0) afterScheme else afterScheme.substring(0, authorityEnd)
    if (authority.isEmpty() || '@' in authority) return null

    val host: String
    val port: Int?
    if (authority.startsWith("[")) {
        val closeBracket = authority.indexOf(']')
        if (closeBracket <= 1) return null
        host = authority.substring(0, closeBracket + 1).lowercase()
        val rest = authority.substring(closeBracket + 1)
        port = when {
            rest.isEmpty() -> null
            rest.startsWith(":") -> rest.substring(1).toIntOrNull()?.takeIf { it in 1..65535 } ?: return null
            else -> return null
        }
    } else {
        val colonIdx = authority.lastIndexOf(':')
        if (colonIdx >= 0) {
            host = authority.substring(0, colonIdx).lowercase()
            val portStr = authority.substring(colonIdx + 1)
            if (portStr.isEmpty()) return null
            port = portStr.toIntOrNull()?.takeIf { it in 1..65535 } ?: return null
        } else {
            host = authority.lowercase()
            port = null
        }
    }

    if (host.isEmpty() || host.startsWith(".") || host.endsWith(".") || ".." in host) return null
    val defaultPort = if (scheme == "https") 443 else 80
    val normalizedPort = if (port == null || port == defaultPort) null else port
    return if (normalizedPort != null) "$scheme://$host:$normalizedPort" else "$scheme://$host"
}

/**
 * 浏览器控制语义分离：关闭预览面板不等于停止运行中的浏览器进程。
 */
enum class BrowserControlAction {
    STOP_BROWSER,
    CLOSE_PANEL,
}

enum class BrowserPreviewStatus {
    STATIC_SCREENSHOT,
    LIVE_RUNNING,
    STOPPED,
}

data class BrowserPanelRuntimeState(
    val sessionId: String,
    val panelVisible: Boolean,
    val browserRunning: Boolean,
    val previewStatus: BrowserPreviewStatus,
)

fun applyBrowserControlAction(
    state: BrowserPanelRuntimeState,
    action: BrowserControlAction,
): BrowserPanelRuntimeState {
    return when (action) {
        BrowserControlAction.CLOSE_PANEL -> state.copy(
            panelVisible = false,
        )
        BrowserControlAction.STOP_BROWSER -> state.copy(
            panelVisible = false,
            browserRunning = false,
            previewStatus = BrowserPreviewStatus.STOPPED,
        )
    }
}

/**
 * 按站点维度的卡片外链白名单，默认需确认，支持持久化放行与随时撤销。
 */
sealed interface ExternalLinkDecision {
    data class AllowedBySiteGrant(val origin: String) : ExternalLinkDecision
    data class RequireConfirmation(val origin: String?) : ExternalLinkDecision
}

class ExternalLinkAllowlistGuard {
    private val allowedOrigins = linkedSetOf<String>()

    fun grantSite(url: String): String? {
        val origin = extractCanonicalOrigin(url) ?: return null
        allowedOrigins.add(origin)
        return origin
    }

    fun revokeSite(url: String): Boolean {
        val origin = extractCanonicalOrigin(url) ?: return false
        return allowedOrigins.remove(origin)
    }

    fun checkLink(url: String): ExternalLinkDecision {
        val origin = extractCanonicalOrigin(url)
        return if (origin != null && origin in allowedOrigins) {
            ExternalLinkDecision.AllowedBySiteGrant(origin)
        } else {
            ExternalLinkDecision.RequireConfirmation(origin)
        }
    }

    fun listGrantedOrigins(): Set<String> = allowedOrigins.toSet()
}

/**
 * 浏览器控制台与网络诊断条目的脱敏导出结构。
 */
data class BrowserDiagnosticRecord(
    val category: BrowserDiagnosticCategory,
    val timestampMs: Long,
    val level: String,
    val url: String?,
    val statusCode: Int?,
    val message: String,
    val headers: Map<String, String> = emptyMap(),
    val inputValues: Map<String, String> = emptyMap(),
)

enum class BrowserDiagnosticCategory {
    CONSOLE,
    NETWORK,
}

data class RedactedBrowserDiagnostic(
    val category: BrowserDiagnosticCategory,
    val timestampMs: Long,
    val level: String,
    val sanitizedUrl: String?,
    val statusCode: Int?,
    val sanitizedMessage: String,
    val sanitizedHeaders: Map<String, String>,
    val redactedInputFieldNames: List<String>,
)

private const val REDACTED_PLACEHOLDER = "[REDACTED]"

private val SENSITIVE_HEADER_KEYS = setOf(
    "authorization",
    "proxy-authorization",
    "cookie",
    "set-cookie",
    "x-api-key",
    "x-auth-token",
    "x-csrf-token",
    "x-session-token",
)

private val SENSITIVE_PARAM_PATTERN = Regex(
    pattern = "(?i)([?&](?:token|access_token|refresh_token|api_key|apikey|key|secret|password|passwd|pwd|auth|session|session_id|cookie|sig|signature)=)([^&#]*)",
)

private val BEARER_OR_BASIC_PATTERN = Regex(
    pattern = "(?i)\\b(Bearer|Basic)\\s+[A-Za-z0-9._~+/=-]+",
)

private val INLINE_CREDENTIAL_PATTERN = Regex(
    pattern = "(?i)\\b(password|passwd|secret|token|api_key|apikey|cookie|authorization)\\s*[:=]\\s*[^\\s,;\"']+",
)

/**
 * 脱敏导出浏览器诊断日志：保留错误级别、状态码与路径便于排障，
 * 抹除认证头、Cookie、URL 敏感查询参数、消息中的凭据片段以及表单输入正文。
 */
fun redactBrowserDiagnostics(
    records: List<BrowserDiagnosticRecord>,
): List<RedactedBrowserDiagnostic> {
    return records.map { record ->
        val sanitizedUrl = record.url?.let(::sanitizeDiagnosticUrl)
        val sanitizedHeaders = record.headers.entries.associate { (k, v) ->
            val lower = k.trim().lowercase()
            if (lower in SENSITIVE_HEADER_KEYS || lower.contains("token") || lower.contains("secret") || lower.contains("auth")) {
                k to REDACTED_PLACEHOLDER
            } else {
                k to sanitizeDiagnosticText(v)
            }
        }
        val sanitizedMessage = sanitizeDiagnosticText(record.message)
        RedactedBrowserDiagnostic(
            category = record.category,
            timestampMs = record.timestampMs,
            level = record.level,
            sanitizedUrl = sanitizedUrl,
            statusCode = record.statusCode,
            sanitizedMessage = sanitizedMessage,
            sanitizedHeaders = sanitizedHeaders,
            redactedInputFieldNames = record.inputValues.keys.sorted(),
        )
    }
}

private fun sanitizeDiagnosticUrl(rawUrl: String): String {
    val withoutUserInfo = rawUrl.replace(Regex("://[^/@\\s]+@"), "://$REDACTED_PLACEHOLDER@")
    return SENSITIVE_PARAM_PATTERN.replace(withoutUserInfo) { match ->
        "${match.groupValues[1]}$REDACTED_PLACEHOLDER"
    }
}

private fun sanitizeDiagnosticText(raw: String): String {
    val afterBearer = BEARER_OR_BASIC_PATTERN.replace(raw) { match ->
        "${match.groupValues[1]} $REDACTED_PLACEHOLDER"
    }
    return INLINE_CREDENTIAL_PATTERN.replace(afterBearer) { match ->
        "${match.groupValues[1]}=$REDACTED_PLACEHOLDER"
    }
}

/**
 * 地址栏搜索引擎与助手联网搜索作用域分离，以及隐私场景禁用外部回退策略。
 */
data class SearchScopeConfig(
    val addressBarEngineId: String,
    val assistantWebSearchProviderId: String,
    val assistantFallbackProviderId: String? = null,
    val allowExternalFallback: Boolean = true,
)

data class WebSearchRouteResult(
    val requestedProviderId: String,
    val actualProviderId: String?,
    val usedFallback: Boolean,
    val blockedByPrivacyPolicy: Boolean,
)

fun resolveAssistantWebSearchRoute(
    config: SearchScopeConfig,
    primaryAvailable: Boolean,
    fallbackAvailable: Boolean,
): WebSearchRouteResult {
    if (primaryAvailable) {
        return WebSearchRouteResult(
            requestedProviderId = config.assistantWebSearchProviderId,
            actualProviderId = config.assistantWebSearchProviderId,
            usedFallback = false,
            blockedByPrivacyPolicy = false,
        )
    }
    val fallback = config.assistantFallbackProviderId
    if (!config.allowExternalFallback) {
        return WebSearchRouteResult(
            requestedProviderId = config.assistantWebSearchProviderId,
            actualProviderId = null,
            usedFallback = false,
            blockedByPrivacyPolicy = true,
        )
    }
    return if (fallback != null && fallbackAvailable) {
        WebSearchRouteResult(
            requestedProviderId = config.assistantWebSearchProviderId,
            actualProviderId = fallback,
            usedFallback = true,
            blockedByPrivacyPolicy = false,
        )
    } else {
        WebSearchRouteResult(
            requestedProviderId = config.assistantWebSearchProviderId,
            actualProviderId = null,
            usedFallback = false,
            blockedByPrivacyPolicy = false,
        )
    }
}

/** 站点级动作类别：外链、点击、输入、上传、脚本、读本机文件彼此独立，不互相推导。 */
enum class SiteAction {
    OPEN_EXTERNAL_LINK,
    CLICK_PAGE_ELEMENT,
    TYPE_PAGE_TEXT,
    UPLOAD_LOCAL_FILE,
    RUN_PAGE_SCRIPT,
    READ_LOCAL_FILE,
}

/** 只记住「域名 + 动作」，不记住域名下所有动作，也不记整站放行。 */
data class SiteActionKey(
    val origin: String,
    val action: SiteAction,
)

/** 上传前要给人看到的具体文件。 */
data class LocalUploadPreview(
    val fileName: String,
    val sizeBytes: Long,
    val mimeType: String? = null,
)

enum class SiteActionRecheckReason {
    NEVER_GRANTED,
    /** 换站：当前源与批准时不一致。 */
    SITE_CHANGED,
    /** 重定向后落到另一个源。 */
    REDIRECTED,
    /** 授权已撤回。 */
    REVOKED,
    /** 重新连接（换网络/重开页）后必须重新判定。 */
    RECONNECTED,
    /** 打开过网页不等于允许读本机文件。 */
    PAGE_VISIT_IS_NOT_FILE_ACCESS,
}

sealed interface SiteActionDecision {
    data class Allowed(val key: SiteActionKey) : SiteActionDecision

    data class NeedsConfirmation(
        val origin: String,
        val action: SiteAction,
        val reason: SiteActionRecheckReason,
        val uploadPreview: LocalUploadPreview? = null,
    ) : SiteActionDecision

    data class BlockedUntrusted(val reason: String) : SiteActionDecision

    data class BlockedMissingUploadPreview(val reason: String) : SiteActionDecision
}

/**
 * 外链 / 上传 / 脚本 / 本机文件读取的分动作授权账本。
 *
 * 约束：
 * 1. 只记住「选择的域名 + 选择的动作」，同一域名下其他动作不跟着放行。
 * 2. 换站、重定向、撤权、重新连接每次都重新判定，不沿用上次结论。
 * 3. 打开过网页（[recordPageVisit]）从不等于允许读本机文件；上传必须先给文件预览。
 */
class SiteActionGrantStore(
    private val clock: () -> Long = { System.currentTimeMillis() },
) {
    private val grants = LinkedHashMap<SiteActionKey, Long>()
    private val grantedEpoch = HashMap<SiteActionKey, Long>()
    private var epoch = 0L
    private var lastRevoked: SiteActionKey? = null
    private var visitedOrigins = LinkedHashSet<String>()

    fun grant(url: String, action: SiteAction): SiteActionKey? {
        val origin = extractCanonicalOrigin(url) ?: return null
        val key = SiteActionKey(origin, action)
        grants[key] = clock()
        grantedEpoch[key] = epoch
        return key
    }

    fun revoke(url: String, action: SiteAction): Boolean {
        val origin = extractCanonicalOrigin(url) ?: return false
        val key = SiteActionKey(origin, action)
        val removed = grants.remove(key) != null
        grantedEpoch.remove(key)
        if (removed) lastRevoked = key
        return removed
    }

    fun revokeAll(url: String): Int {
        val origin = extractCanonicalOrigin(url) ?: return 0
        val keys = grants.keys.filter { it.origin == origin }
        keys.forEach {
            grants.remove(it)
            grantedEpoch.remove(it)
        }
        return keys.size
    }

    /** 重新连接 / 重开页面：之前的放行全部失效，必须重新判定。 */
    fun reconnect() {
        epoch += 1L
    }

    /** 只记录「打开过该站网页」，不产生任何动作授权。 */
    fun recordPageVisit(url: String): String? {
        val origin = extractCanonicalOrigin(url) ?: return null
        visitedOrigins += origin
        return origin
    }

    fun grantedKeys(): Set<SiteActionKey> = grants.keys.toSet()

    fun check(
        currentUrl: String,
        action: SiteAction,
        approvedOrigin: String? = null,
        redirect: Boolean = false,
        upload: LocalUploadPreview? = null,
    ): SiteActionDecision {
        val origin = extractCanonicalOrigin(currentUrl)
            ?: return SiteActionDecision.BlockedUntrusted("URL_INVALID_OR_UNTRUSTED")
        if (action == SiteAction.UPLOAD_LOCAL_FILE) {
            if (upload == null || upload.fileName.isBlank() || upload.sizeBytes < 0L) {
                return SiteActionDecision.BlockedMissingUploadPreview("UPLOAD_PREVIEW_REQUIRED")
            }
        }
        if (approvedOrigin != null && approvedOrigin != origin) {
            return SiteActionDecision.NeedsConfirmation(
                origin = origin,
                action = action,
                reason = if (redirect) SiteActionRecheckReason.REDIRECTED else SiteActionRecheckReason.SITE_CHANGED,
                uploadPreview = upload,
            )
        }
        val key = SiteActionKey(origin, action)
        if (key !in grants) {
            val reason = when {
                lastRevoked == key -> SiteActionRecheckReason.REVOKED
                action == SiteAction.READ_LOCAL_FILE && origin in visitedOrigins ->
                    SiteActionRecheckReason.PAGE_VISIT_IS_NOT_FILE_ACCESS
                else -> SiteActionRecheckReason.NEVER_GRANTED
            }
            return SiteActionDecision.NeedsConfirmation(
                origin = origin,
                action = action,
                reason = reason,
                uploadPreview = upload,
            )
        }
        if (grantedEpoch[key] != epoch) {
            return SiteActionDecision.NeedsConfirmation(
                origin = origin,
                action = action,
                reason = SiteActionRecheckReason.RECONNECTED,
                uploadPreview = upload,
            )
        }
        return SiteActionDecision.Allowed(key)
    }
}
