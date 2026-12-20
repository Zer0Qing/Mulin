package io.zer0.muse.ui.chat

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.zer0.muse.R
import io.zer0.muse.tools.BrowserManager
import io.zer0.muse.ui.common.MuseFloatingActionItem
import io.zer0.muse.ui.common.MuseFloatingActionMenu
import io.zer0.muse.ui.common.feedback.MuseToast
import io.zer0.muse.ui.common.form.MuseTactileButton
import io.zer0.muse.ui.common.icons.MuseIcons
import io.zer0.muse.ui.common.state.MuseSpinner
import io.zer0.muse.ui.common.surface.MuseDialogWindowEffect
import io.zer0.muse.ui.theme.MuseCornerRadius
import io.zer0.muse.ui.theme.MuseIconSizes
import io.zer0.muse.ui.theme.MuseShapes
import io.zer0.muse.ui.theme.MuseSpacing
import kotlinx.coroutines.launch

/**
 * 浏览器状态胶囊 + 全屏查看器。
 *
 * 当前会话拥有浏览器入口时,对话页标题下方始终显示状态胶囊(未启动 / 加载中 /
 * 当前页面)。点击胶囊进入全屏浏览器视图,实时看到 AI 正在操作的页面。
 *
 * v1.0.90: 查看器按真正的浏览器做 —— 可编辑地址栏(输网址/搜索)、前进后退、
 * 刷新、清除 Cookie、系统浏览器打开、复制链接。关键是**用户手动浏览和 AI 操作
 * 共用同一个 WebView 实例**:用户改完页面后 AI 接着就能读到并继续操作。
 */

internal enum class BrowserDisplayState {
    NOT_STARTED,
    BLANK_PAGE,
    LOADING,
    READY,
}

/** 纯逻辑状态映射,供 UI 与测试复用。 */
internal fun browserDisplayState(isActive: Boolean, isLoading: Boolean, url: String): BrowserDisplayState = when {
    isLoading -> BrowserDisplayState.LOADING
    !isActive || url.isBlank() -> BrowserDisplayState.NOT_STARTED
    url.equals("about:blank", ignoreCase = true) -> BrowserDisplayState.BLANK_PAGE
    else -> BrowserDisplayState.READY
}

/** 未启动时不占用聊天标题栏；浏览器真正开始工作后才显示入口。 */
internal fun shouldShowBrowserCapsule(state: BrowserDisplayState): Boolean = state != BrowserDisplayState.NOT_STARTED

/** 将页面标题/地址归一化为状态胶囊可展示的短标签。 */
internal fun browserPageLabel(title: String, url: String): String {
    title.trim().takeIf { it.isNotBlank() }?.let { return it }
    if (url.isBlank() || url.equals("about:blank", ignoreCase = true)) return ""
    return runCatching { java.net.URI(url).host }
        .getOrNull()
        ?.removePrefix("www.")
        ?.takeIf { it.isNotBlank() }
        ?: url.trim()
}

@Composable
fun BrowserStatusCapsule(manager: BrowserManager?, modifier: Modifier = Modifier) {
    if (manager == null) return
    val isActive by manager.isActive.collectAsStateWithLifecycle()
    val isLoading by manager.isLoading.collectAsStateWithLifecycle()
    val url by manager.currentUrl.collectAsStateWithLifecycle()
    val title by manager.currentTitle.collectAsStateWithLifecycle()
    var showViewer by remember(manager) { mutableStateOf(false) }
    val displayState = browserDisplayState(isActive, isLoading, url)
    if (!shouldShowBrowserCapsule(displayState) && !showViewer) return
    val pageLabel = remember(title, url) { browserPageLabel(title, url) }
    val label = when (displayState) {
        BrowserDisplayState.NOT_STARTED -> stringResource(R.string.browser_status_not_started)
        BrowserDisplayState.BLANK_PAGE -> stringResource(R.string.browser_status_blank)
        BrowserDisplayState.LOADING -> stringResource(R.string.browser_status_loading)
        BrowserDisplayState.READY -> pageLabel.ifBlank {
            stringResource(R.string.browser_status_ready)
        }
    }.take(28)
    val capsuleDescription = stringResource(R.string.browser_status_cd, label)

    // v2.6.10: 原先用 onBackground.copy(alpha=0.9) 当底色 —— 那是「正文反色」，
    // 深色主题下等于一块 90% 白，滚过消息时像糊了片脏白。改成主题表面色 + 细描边：
    // 它就该是一枚浮在内容上的控件，而不是一块反色块。
    val capsuleContainer = MaterialTheme.colorScheme.surfaceContainerHigh
    val capsuleBorder = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f)
    Surface(
        onClick = { showViewer = true },
        shape = RoundedCornerShape(MuseCornerRadius.PILL.dp),
        color = capsuleContainer,
        contentColor = MaterialTheme.colorScheme.onSurface,
        border = androidx.compose.foundation.BorderStroke(1.dp, capsuleBorder),
        modifier = modifier.semantics { contentDescription = capsuleDescription },
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
        ) {
            if (displayState == BrowserDisplayState.LOADING) {
                MuseSpinner(
                    size = 12.dp,
                    strokeWidth = 1.5.dp,
                    color = MaterialTheme.colorScheme.primary,
                )
            } else {
                Icon(
                    imageVector = MuseIcons.globe,
                    contentDescription = null,
                    modifier = Modifier.size(12.dp),
                )
            }
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(horizontal = 6.dp),
            )
            Icon(
                imageVector = MuseIcons.externalLink,
                contentDescription = null,
                modifier = Modifier.size(11.dp),
            )
        }
    }

    if (showViewer) {
        BrowserViewerDialog(
            manager = manager,
            onDismiss = { showViewer = false },
        )
    }
}

/** 全屏浏览器查看器:顶部浏览器工具条(地址栏/刷新/更多) + WebView 实时画面。 */
@Composable
fun BrowserViewerDialog(manager: BrowserManager, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val url by manager.currentUrl.collectAsStateWithLifecycle()
    val isLoading by manager.isLoading.collectAsStateWithLifecycle()
    val canGoBack by manager.canGoBack.collectAsStateWithLifecycle()
    val canGoForward by manager.canGoForward.collectAsStateWithLifecycle()
    // 地址栏在页面切换时更新，提交失败时仍可编辑原输入。
    var displayedUrl by remember(manager) { mutableStateOf(url) }
    var addressInput by remember(manager) { mutableStateOf(browserAddressText(url)) }
    var addressFocused by remember(manager) { mutableStateOf(false) }
    var confirmClear by remember(manager) { mutableStateOf(false) }
    var manual by remember(manager) { mutableStateOf(false) }
    val release = remember(manager) { kotlinx.coroutines.CompletableDeferred<Boolean>() }
    val paused = stringResource(R.string.bot_live_browser_paused)
    var navigation by remember(manager) { mutableStateOf<kotlinx.coroutines.Job?>(null) }
    if (confirmClear) io.zer0.muse.ui.settings.BrowserSiteDataDialog { confirmClear = false }
    var showMenu by remember(manager) { mutableStateOf(false) }
    LaunchedEffect(url, addressFocused) {
        if (!addressFocused && url != displayedUrl) {
            displayedUrl = url
            addressInput = browserAddressText(url)
        }
    }

    fun submitAddress(target: String) {
        displayedUrl = url
        navigation?.cancel()
        navigation = scope.launch {
            manager.navigateManually(target).onFailure {
                MuseToast.show(
                    context.getString(
                        if (it is SecurityException) R.string.web_navigation_denied else R.string.web_navigation_failed,
                    ),
                )
            }
        }
    }

    // 显式入口首次打开时创建 WebView 并准备 about:blank。若 AI 已经开始导航,
    // showBlankPageIfNeeded 会保留现有加载,不会覆盖其页面或 SSRF 防护链路。
    LaunchedEffect(manager) {
        manager.withManualPage {
            manager.showBlankPageIfNeeded()
            manual = true
            try {
                release.await()
            } finally {
                manager.detachFromDisplay()
                manual = false
            }
        }
        onDismiss()
    }
    if (!manual) {
        io.zer0.muse.ui.common.feedback.MuseDialog(
            onDismissRequest = onDismiss,
            content = { Text(stringResource(R.string.bot_live_browser_draining)) },
            onDismiss = onDismiss,
        )
        return
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(
            securePolicy = androidx.compose.ui.window.SecureFlagPolicy.SecureOn,
            usePlatformDefaultWidth = false,
            // 铺满整屏(含状态栏)：否则浏览器全屏层的底色/遮罩从状态栏下方开始。
            decorFitsSystemWindows = false,
        ),
    ) {
        MuseDialogWindowEffect(forceFullScreen = true)
        val focus = LocalFocusManager.current
        val addressLabel = stringResource(R.string.browser_address_bar)
        val loadingLabel = stringResource(R.string.browser_status_loading)
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(MaterialTheme.colorScheme.background),
        ) {
            Column(modifier = Modifier.fillMaxSize()) {
                // 工具条
                Surface(
                    shape = MuseShapes.large,
                    color = MaterialTheme.colorScheme.surface,
                    modifier = Modifier
                        .fillMaxWidth()
                        .statusBarsPadding(),
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 4.dp, vertical = 4.dp),
                    ) {
                        // 收起时保留暂停，只有确认交还才能重新自动操作
                        // ST-06: 38dp → MuseIconSizes.touchTarget(48dp,MD3 触控目标红线)
                        MuseTactileButton(
                            icon = MuseIcons.arrowLeft,
                            onClick = onDismiss,
                            contentDescription = stringResource(R.string.browser_viewer_collapse),
                            size = MuseIconSizes.touchTarget,
                            iconSize = 20.dp,
                        )
                        // 地址栏:可输入网址或搜索词。提交后走 manager.navigate,
                        // 手动操作期间助手不能读取页面。
                        Surface(
                            shape = RoundedCornerShape(MuseCornerRadius.PILL.dp),
                            color = MaterialTheme.colorScheme.surfaceVariant,
                            modifier = Modifier.weight(1f),
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier.padding(start = MuseSpacing.md),
                            ) {
                                Box(
                                    modifier = Modifier.semantics {
                                        liveRegion = LiveRegionMode.Polite
                                        if (isLoading) contentDescription = loadingLabel
                                    },
                                    contentAlignment = Alignment.Center,
                                ) {
                                    if (isLoading) {
                                        MuseSpinner(size = MuseIconSizes.iconTiny)
                                    } else {
                                        Icon(
                                            imageVector = MuseIcons.globe,
                                            contentDescription = null,
                                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                            modifier = Modifier.size(MuseIconSizes.iconTiny),
                                        )
                                    }
                                }
                                BasicTextField(
                                    value = addressInput,
                                    onValueChange = { addressInput = it },
                                    singleLine = true,
                                    textStyle = MaterialTheme.typography.bodySmall.copy(
                                        color = MaterialTheme.colorScheme.onSurface,
                                    ),
                                    cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                                    keyboardOptions = KeyboardOptions(
                                        keyboardType = KeyboardType.Uri,
                                        imeAction = ImeAction.Go,
                                    ),
                                    keyboardActions = KeyboardActions(onGo = {
                                        val target = addressInput.trim()
                                        if (target.isNotEmpty()) {
                                            submitAddress(target)
                                            focus.clearFocus()
                                        }
                                    }),
                                    modifier = Modifier
                                        .weight(1f)
                                        .heightIn(min = MuseIconSizes.touchTarget)
                                        .onFocusChanged { addressFocused = it.isFocused }
                                        .semantics { contentDescription = addressLabel },
                                    decorationBox = { innerTextField ->
                                        Box(
                                            modifier = Modifier.padding(horizontal = MuseSpacing.sm, vertical = MuseSpacing.xs),
                                            contentAlignment = Alignment.CenterStart,
                                        ) {
                                            if (addressInput.isBlank()) {
                                                Text(
                                                    text = addressLabel,
                                                    style = MaterialTheme.typography.bodySmall,
                                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis,
                                                    modifier = Modifier.clearAndSetSemantics {},
                                                )
                                            }
                                            innerTextField()
                                        }
                                    },
                                )
                            }
                        }
                        MuseTactileButton(
                            icon = MuseIcons.refresh,
                            onClick = { runCatching { manager.reload() } },
                            contentDescription = stringResource(R.string.browser_viewer_refresh),
                            size = MuseIconSizes.touchTarget,
                            iconSize = 19.dp,
                        )
                        // 更多:前进后退 / 关闭 / 清除 Cookie / 系统浏览器打开 / 复制链接
                        Box {
                            MuseTactileButton(
                                icon = MuseIcons.moreVertical,
                                onClick = { showMenu = true },
                                contentDescription = stringResource(R.string.chat_top_menu_cd),
                                size = MuseIconSizes.touchTarget,
                                iconSize = 20.dp,
                            )
                            if (showMenu) {
                                val openExternalFailed = stringResource(R.string.web_open_external_failed)
                                val copyLinkFailed = stringResource(R.string.chat_copy_failed)
                                MuseFloatingActionMenu(
                                    items = listOf(
                                        MuseFloatingActionItem(
                                            key = "back",
                                            icon = MuseIcons.arrowLeft,
                                            label = stringResource(R.string.browser_back),
                                            enabled = canGoBack,
                                            onClick = { manager.goBack() },
                                        ),
                                        MuseFloatingActionItem(
                                            key = "forward",
                                            icon = MuseIcons.arrowRight,
                                            label = stringResource(R.string.browser_forward),
                                            enabled = canGoForward,
                                            onClick = { manager.goForward() },
                                        ),
                                        MuseFloatingActionItem(
                                            key = "clear_cookies",
                                            icon = MuseIcons.trash,
                                            label = stringResource(R.string.settings_browser_clear),
                                            onClick = { confirmClear = true },
                                        ),
                                        MuseFloatingActionItem(
                                            key = "external",
                                            icon = MuseIcons.externalLink,
                                            label = stringResource(R.string.browser_menu_open_external),
                                            enabled = canShareBrowserPage(url),
                                            onClick = {
                                                runCatching {
                                                    check(io.zer0.muse.mcp.launchMcpBrowser(context, url))
                                                }.onFailure { MuseToast.show(openExternalFailed) }
                                            },
                                        ),
                                        MuseFloatingActionItem(
                                            key = "copy",
                                            icon = MuseIcons.copy,
                                            label = stringResource(R.string.browser_menu_copy_link),
                                            enabled = canShareBrowserPage(url),
                                            onClick = {
                                                runCatching {
                                                    checkNotNull(context.getSystemService(android.content.ClipboardManager::class.java))
                                                        .setPrimaryClip(
                                                            android.content.ClipData.newPlainText("muse-browser", url),
                                                        )
                                                }.onFailure { MuseToast.show(copyLinkFailed) }
                                            },
                                        ),
                                        // 关闭浏览器:销毁 WebView + 收起查看器,聊天页入口回到"未启动"状态
                                        MuseFloatingActionItem(
                                            key = "close",
                                            icon = MuseIcons.x,
                                            label = stringResource(R.string.browser_viewer_close),
                                            onClick = {
                                                manager.close()
                                                release.complete(true)
                                            },
                                        ),
                                    ),
                                    onDismiss = { showMenu = false },
                                )
                            }
                        }
                    }
                }
                Text(
                    text = stringResource(R.string.mcp_login_takeover),
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.padding(horizontal = MuseSpacing.md),
                )
                io.zer0.muse.ui.common.form.MuseCapsuleButton(
                    text = stringResource(R.string.bot_live_browser_return),
                    enabled = !isLoading && !release.isCompleted,
                    modifier = Modifier.padding(horizontal = MuseSpacing.md),
                    labelMaxLines = 2,
                    onClick = {
                        scope.launch {
                            if (manager.confirmHandBack()) release.complete(true) else MuseToast.show(paused)
                        }
                    },
                )
                // WebView 内容
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .weight(1f),
                ) {
                    AndroidView(
                        factory = { ctx ->
                            android.widget.FrameLayout(ctx).also { fl ->
                                manager.attachToDisplay(fl)
                            }
                        },
                        update = { fl ->
                            // 渲染进程崩溃重建后 WebView 实例变化,重新挂载
                            manager.attachToDisplay(fl)
                        },
                        modifier = Modifier.fillMaxSize(),
                    )
                }
            }
        }
    }
}

internal fun browserAddressText(url: String): String =
    url.takeUnless { it.equals("about:blank", ignoreCase = true) }.orEmpty()

internal fun canShareBrowserPage(url: String): Boolean = runCatching {
    val uri = java.net.URI(url)
    uri.scheme?.lowercase() in setOf("http", "https") && !uri.host.isNullOrBlank() &&
        uri.rawQuery == null && uri.rawFragment == null && uri.rawUserInfo == null
}.getOrDefault(false)
