package io.zer0.muse.ui.terminal

import android.annotation.SuppressLint
import android.os.Handler
import android.os.Looper
import android.util.Base64
import android.webkit.ConsoleMessage
import android.webkit.JavascriptInterface
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.viewinterop.AndroidView
import io.zer0.common.Logger
import io.zer0.muse.R
import io.zer0.muse.terminal.TerminalChatTarget
import io.zer0.muse.terminal.TerminalReceipt
import io.zer0.muse.terminal.TerminalReconnectSummary
import io.zer0.muse.terminal.TerminalSendPreview
import io.zer0.muse.terminal.TerminalSessionManager
import io.zer0.muse.terminal.TerminalSessionStore
import io.zer0.muse.terminal.TerminalSnapshot
import io.zer0.muse.terminal.TerminalWriteResult
import io.zer0.muse.ui.common.form.MuseTactileButton
import io.zer0.muse.ui.common.icons.MuseIcons
import io.zer0.muse.ui.common.navigation.MuseTopBar
import io.zer0.muse.ui.theme.MuseMonoFontFamily
import io.zer0.muse.ui.theme.MusePaddings
import io.zer0.muse.ui.theme.MuseShapes
import java.util.ArrayDeque
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private const val TAG = "TerminalScreen"

/** 终页诊断探针开关:黑屏之谜已收敛,默认关闭;排查时置 true 重新启用。 */
private const val TERMINAL_PROBES_ENABLED = false

/** 本页面自己写出的提示文本不属于某个观察者,独立于 attachment 标识。 */
private const val LOCAL_OUTPUT_OWNER = 0L

private data class PendingTerminalJs(val ownerId: Long, val generation: Long, val js: String)

/**
 * v2.x 终端一期:应用沙盒终端页。
 *
 * - 显示:xterm.js(assets/terminal)运行在 WebView 中,ANSI 颜色与 UTF-8 完整支持;
 * - 会话:[TerminalSessionStore] 进程级单例,离开页面只 detach 观察者、不杀进程,回来重新 attach;
 *   重连时先收到有界输出快照,再接增量;
 * - 输入:底部 Compose 输入行(IME 友好),本地回显后写入当前观察者的 stdin;离开或换代后旧观察者不能写,
 *   尚未写入的排队输入被撤销且不会重发;
 * - 进程自然退出、退出状态未知和用户主动停止是不同状态,任何结束都不会自动重启或重跑命令。
 */
@SuppressLint("SetJavaScriptEnabled", "JavascriptInterface")
@Composable
internal fun TerminalScreen(
    onBack: () -> Unit,
    chatTarget: () -> TerminalChatTarget?,
    onSendToAi: (TerminalChatTarget, String) -> Boolean,
) {
    val context = LocalContext.current
    val resources = LocalResources.current
    val probeResources by rememberUpdatedState(resources)
    val notSent = stringResource(R.string.runtime_terminal_input_not_sent)
    val sendUnconfirmed = stringResource(R.string.runtime_terminal_input_unconfirmed)
    val session = remember { TerminalSessionStore.get(context) }
    val mainHandler = remember { Handler(Looper.getMainLooper()) }
    val scope = rememberCoroutineScope()
    val terminalState by session.state.collectAsState()

    var input by remember { mutableStateOf("") }
    var inputRevision by remember { mutableLongStateOf(0L) }
    var pendingSend by remember { mutableStateOf<TerminalReceipt?>(null) }
    val sending = pendingSend?.generation == terminalState.generation
    val collecting = remember { AtomicReference<TerminalReceipt?>(null) }
    var shareable by remember { mutableStateOf<TerminalReceipt?>(null) }
    fun clearReceipt() {
        collecting.set(null)
        shareable = null
    }
    var webViewRef by remember { mutableStateOf<WebView?>(null) }
    var webReady by remember { mutableStateOf(false) }
    // 未就绪时的输出先入队,ready 后一次性冲刷(主线程访问,无并发问题)
    val pendingJs = remember { ArrayDeque<PendingTerminalJs>() }
    val attachmentRef = remember { AtomicReference<TerminalSessionManager.Attachment?>(null) }
    var attachment by remember { mutableStateOf<TerminalSessionManager.Attachment?>(null) }
    var restartNotice by remember { mutableStateOf(false) }
    var showActions by remember { mutableStateOf(false) }
    var restarting by remember { mutableStateOf(false) }
    var webFailed by remember { mutableStateOf(false) }
    val moreLabel = stringResource(R.string.agent_screen_more_actions)

    /** 把一段 JS 投递到当前页面;旧观察者的任务在换代后直接丢弃。 */
    fun pushJs(ownerId: Long, generation: Long, js: String) {
        mainHandler.post {
            if (session.state.value.generation != generation) return@post
            if (ownerId != LOCAL_OUTPUT_OWNER && attachmentRef.get()?.id != ownerId) return@post
            val wv = webViewRef
            if (wv != null && webReady) {
                wv.evaluateJavascript(js, null)
            } else {
                pendingJs.addLast(PendingTerminalJs(ownerId, generation, js))
            }
        }
    }

    fun pushOutput(ownerId: Long, generation: Long, bytes: ByteArray) {
        val b64 = Base64.encodeToString(bytes, Base64.NO_WRAP)
        pushJs(ownerId, generation, "window.MuseTerm && window.MuseTerm.writeB64('$b64');")
    }

    /** 重连/重启后的第一帧:清空屏幕并写入有界快照,后续增量再由 onOutput 接上。 */
    fun pushSnapshot(attached: TerminalSessionManager.Attachment, snapshot: TerminalSnapshot) {
        val b64 = Base64.encodeToString(snapshot.bytes, Base64.NO_WRAP)
        val script = buildString {
            append("window.MuseTerm && window.MuseTerm.clearTerm();")
            if (snapshot.truncated) {
                val notice = Base64.encodeToString(
                    (context.getString(R.string.terminal_reconnect_snapshot_truncated) + "\r\n").toByteArray(Charsets.UTF_8),
                    Base64.NO_WRAP,
                )
                append("window.MuseTerm && window.MuseTerm.writeB64('$notice');")
            }
            if (snapshot.bytes.isNotEmpty()) {
                append("window.MuseTerm && window.MuseTerm.writeB64('$b64');")
            }
        }
        pushJs(attached.id, snapshot.generation, script)
    }

    fun pushLocalText(text: String, generation: Long = session.state.value.generation) {
        val b64 = Base64.encodeToString(text.toByteArray(Charsets.UTF_8), Base64.NO_WRAP)
        pushJs(LOCAL_OUTPUT_OWNER, generation, "window.MuseTerm && window.MuseTerm.writeB64('$b64');")
    }

    // 调试探针:回读 WebView 内 xterm 真实状态(尺寸/行列/字元/写入计数/JS 错误)
    fun runProbe(wv: WebView, tag: String) {
        val probe =
            "(function(){try{var t=window.__t;var q=document.querySelector('.xterm');" +
                "var cell=(t&&t._core&&t._core._renderService)?t._core._renderService.dimensions.css.cell:null;" +
                "var te=document.getElementById('term');" +
                "return 'rows='+(t?t.rows:'?')+' cols='+(t?t.cols:'?')+' ih='+window.innerHeight" +
                "+' iw='+window.innerWidth+' termH='+(te?te.offsetHeight:'?')+' xtermH='+(q?q.offsetHeight:'?')" +
                "+' cellW='+(cell?cell.width:'?')+' cellH='+(cell?cell.height:'?')" +
                "+' pos='+(te?getComputedStyle(te).position:'?')+' ch='+(te?getComputedStyle(te).height:'?')" +
                "+' writes='+(window.__writes||0)+' err='+(window.__lastErr||'none')}catch(e){return 'PROBE_ERR:'+e}})()"
        wv.evaluateJavascript(probe) { r -> Logger.i(TAG, "probe($tag): $r") }
    }

    DisposableEffect(Unit) {
        // v2.2.1: ensureStarted 含进程启动/文件 IO,移到 IO 线程执行(消除 StrictMode 主线程告警)
        val startJob = scope.launch(Dispatchers.IO) { session.ensureStarted() }
        onDispose {
            startJob.cancel()
            // 离开页面只释放观察者与输入权,shell 进程继续运行;再次进入重新 attach 取有界快照。
            attachmentRef.getAndSet(null)?.detach()
            // 会话保留(进程级单例),仅回收 WebView,避免泄漏;下次进入重载缓冲
            webViewRef?.destroy()
            webViewRef = null
        }
    }

    LaunchedEffect(terminalState.generation, terminalState.running) {
        if (!terminalState.running) {
            // 进程已结束：释放本地观察者引用，界面不再保留可写句柄。
            attachmentRef.getAndSet(null)?.detach()
            attachment = null
            return@LaunchedEffect
        }
        val existing = attachmentRef.get()
        if (existing != null && existing.generation == terminalState.generation) return@LaunchedEffect
        existing?.detach()
        attachmentRef.set(null)
        attachment = null
        val listener = object : TerminalSessionManager.Listener {
            override fun onSnapshot(attachment: TerminalSessionManager.Attachment, snapshot: TerminalSnapshot) {
                // attach 内同步回调：先登记当前观察者，后续增量投递才能通过所有权校验。
                attachmentRef.set(attachment)
                pushSnapshot(attachment, snapshot)
            }

            override fun onOutput(attachmentId: Long, generation: Long, sequence: Long, bytes: ByteArray) {
                collecting.get()?.takeIf { it.generation == generation }?.append(bytes)
                pushOutput(attachmentId, generation, bytes)
            }
        }
        val attached = session.attach(listener)
        attachmentRef.set(attached)
        if (attached != null) attachment = attached
        if (attached != null && restartNotice) {
            restartNotice = false
            val message = "\r\n" + context.getString(R.string.terminal_session_restarted) + "\r\n"
            pushOutput(attached.id, attached.generation, message.toByteArray(Charsets.UTF_8))
        }
    }

    LaunchedEffect(terminalState.generation, terminalState.end) {
        val end = terminalState.end ?: return@LaunchedEffect
        val message = when (end) {
            TerminalSessionManager.End.EXITED ->
                context.getString(R.string.terminal_session_exited, terminalState.exitCode ?: -1)
            TerminalSessionManager.End.STOPPED_BY_USER -> context.getString(R.string.terminal_reconnect_exited_stopped)
            TerminalSessionManager.End.EXIT_UNKNOWN -> context.getString(R.string.terminal_reconnect_exited_unknown)
            TerminalSessionManager.End.START_FAILED -> context.getString(R.string.terminal_reconnect_start_failed)
        }
        val notice = if (end == TerminalSessionManager.End.EXITED) message else "[$message]"
        collecting.get()?.takeIf { it.generation == terminalState.generation }?.append("\n$notice\n".toByteArray(Charsets.UTF_8))
        pushLocalText("\r\n$notice\r\n", terminalState.generation)
    }

    fun restart() {
        if (restarting) return
        restarting = true
        clearReceipt()
        restartNotice = true
        scope.launch {
            try {
                withContext(Dispatchers.IO) { session.restart() }
                if (!session.state.value.running) restartNotice = false
            } finally {
                restarting = false
            }
        }
    }

    fun stopProcess() {
        scope.launch {
            withContext(Dispatchers.IO) { session.stop() }
        }
    }

    fun interrupt() {
        if (attachmentRef.get()?.interrupt() != true) {
            Toast.makeText(context, R.string.runtime_terminal_interrupt_failed, Toast.LENGTH_SHORT).show()
        }
    }

    fun sendCommand() {
        val current = session.state.value
        val owner = attachmentRef.get()
        if (restarting || owner == null || !current.running || owner.generation != current.generation ||
            pendingSend?.generation == current.generation || input.isBlank()
        ) {
            return
        }
        val draft = input
        val revision = inputRevision
        val generation = current.generation
        val isPty = current.isPty
        val candidate = TerminalReceipt(generation, draft, chatTarget()?.origin)
        shareable = null
        collecting.set(candidate)
        val receipt = owner.write(draft + "\n")
        pendingSend = candidate
        scope.launch {
            val result = receipt?.await() ?: TerminalWriteResult.NOT_WRITTEN
            if (pendingSend !== candidate) return@launch
            pendingSend = null
            if (attachmentRef.get() !== owner || session.state.value.generation != generation) {
                collecting.compareAndSet(candidate, null)
                return@launch
            }
            when (result) {
                TerminalWriteResult.WRITTEN -> {
                    if (inputRevision == revision) input = ""
                    if (collecting.get() === candidate) {
                        shareable = candidate
                        if (!isPty) pushOutput(owner.id, generation, "❯ $draft\r\n".toByteArray(Charsets.UTF_8))
                    }
                }
                TerminalWriteResult.NOT_WRITTEN, TerminalWriteResult.UNCONFIRMED -> {
                    collecting.compareAndSet(candidate, null)
                    val message = if (result == TerminalWriteResult.NOT_WRITTEN) notSent else sendUnconfirmed
                    pushOutput(owner.id, generation, "\r\n$message\r\n".toByteArray(Charsets.UTF_8))
                }
            }
        }
    }

    Column(
        modifier = Modifier.fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .navigationBarsPadding()
            .imePadding(),
    ) {
        MuseTopBar(
            title = stringResource(R.string.terminal_title),
            onBack = onBack,
            actions = {
                if (terminalState.isPty && terminalState.running) {
                    MuseTactileButton(
                        icon = MuseIcons.power,
                        contentDescription = stringResource(R.string.terminal_interrupt_cd),
                        onClick = ::interrupt,
                    )
                } else if (terminalState.end != null) {
                    MuseTactileButton(
                        icon = MuseIcons.refresh,
                        contentDescription = stringResource(R.string.terminal_restart_cd),
                        onClick = ::restart,
                        enabled = !restarting,
                    )
                }
                MuseTactileButton(
                    icon = MuseIcons.moreHorizontal,
                    contentDescription = moreLabel,
                    onClick = { showActions = true },
                )
            },
        )
        val end = terminalState.end
        val reconnect = TerminalReconnectSummary.from(
            state = terminalState,
            snapshot = attachment?.snapshot,
        )
        val unreadLine = when {
            reconnect.detachedSince <= 0L -> null
            reconnect.unreadBytes > 0L ->
                stringResource(R.string.audit14_terminal_unread, reconnect.unreadBytes)
            else -> stringResource(R.string.audit14_terminal_no_unread)
        }
        val status = when {
            restarting -> stringResource(R.string.ui106_system_terminal_restarting)
            webFailed -> stringResource(R.string.ui106_system_terminal_output_failed)
            end == TerminalSessionManager.End.EXITED ->
                stringResource(R.string.ui106_system_terminal_stopped, terminalState.exitCode ?: -1)
            end == TerminalSessionManager.End.STOPPED_BY_USER ->
                stringResource(R.string.terminal_reconnect_exited_stopped)
            end == TerminalSessionManager.End.EXIT_UNKNOWN ->
                stringResource(R.string.terminal_reconnect_exited_unknown)
            end == TerminalSessionManager.End.START_FAILED ->
                stringResource(R.string.terminal_reconnect_start_failed)
            terminalState.running && webReady -> stringResource(R.string.ui106_system_terminal_running)
            terminalState.running -> stringResource(R.string.ui106_system_terminal_output_loading)
            else -> stringResource(R.string.ui106_system_terminal_starting)
        }
        Text(
            text = status,
            style = MaterialTheme.typography.bodySmall,
            color = if (end != null || webFailed) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.fillMaxWidth()
                .padding(horizontal = MusePaddings.screen, vertical = MusePaddings.tightGap)
                .semantics { liveRegion = LiveRegionMode.Polite },
        )
        if (unreadLine != null) {
            Text(
                text = unreadLine,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.fillMaxWidth()
                    .padding(horizontal = MusePaddings.screen)
                    .semantics { liveRegion = LiveRegionMode.Polite },
            )
        }
        if (reconnect.lastOutputAt > 0L) {
            val lastOutputText = remember(reconnect.lastOutputAt) {
                android.text.format.DateFormat.getTimeFormat(context).format(java.util.Date(reconnect.lastOutputAt))
            }
            Text(
                text = stringResource(R.string.audit14_terminal_last_output, lastOutputText),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.fillMaxWidth().padding(horizontal = MusePaddings.screen),
            )
        }

        val outputBackground = MaterialTheme.colorScheme.surface.toArgb()
        AndroidView(
            factory = { ctx ->
                WebView(ctx).apply {
                    settings.javaScriptEnabled = true
                    settings.allowFileAccess = true
                    settings.domStorageEnabled = true
                    isVerticalScrollBarEnabled = false
                    setBackgroundColor(outputBackground)
                    // 首次布局/尺寸变化时重算终端行列(fit 在加载时可能测到 0 高度,导致 rows=1)
                    addOnLayoutChangeListener { _, left, top, right, bottom, oldLeft, oldTop, oldRight, oldBottom ->
                        val changed =
                            (right - left) != (oldRight - oldLeft) ||
                                (bottom - top) != (oldBottom - oldTop)
                        if (changed) {
                            evaluateJavascript(
                                "window.MuseTerm && window.MuseTerm.refit && window.MuseTerm.refit();",
                                null,
                            )
                        }
                    }
                    webViewClient =
                        object : WebViewClient() {
                            override fun onPageFinished(view: WebView?, url: String?) {
                                Logger.i(TAG, "WebView 加载完成: $url")
                            }

                            override fun onReceivedError(view: WebView?, request: WebResourceRequest?, error: WebResourceError?) {
                                if (request?.isForMainFrame == true) webFailed = true
                                Logger.w(TAG, "WebView 加载错误: ${error?.errorCode} ${error?.description} ${request?.url}")
                            }
                        }
                    webChromeClient =
                        object : WebChromeClient() {
                            override fun onConsoleMessage(consoleMessage: ConsoleMessage): Boolean {
                                Logger.w(
                                    TAG,
                                    "WebView console[${consoleMessage.messageLevel()}]: ${consoleMessage.message()} " +
                                        "@${consoleMessage.sourceId()}:${consoleMessage.lineNumber()}",
                                )
                                return true
                            }
                        }
                    addJavascriptInterface(
                        object {
                            @JavascriptInterface
                            fun onReady() {
                                mainHandler.post {
                                    webFailed = false
                                    webReady = true
                                    Logger.i(TAG, "WebView onReady 到达:pending=${pendingJs.size}")
                                    val wv = webViewRef
                                    if (wv != null) {
                                        val generation = session.state.value.generation
                                        val ownerId = attachmentRef.get()?.id
                                        while (pendingJs.isNotEmpty()) {
                                            val pending = pendingJs.removeFirst()
                                            if (pending.generation != generation) continue
                                            if (pending.ownerId != LOCAL_OUTPUT_OWNER && pending.ownerId != ownerId) continue
                                            wv.evaluateJavascript(pending.js, null)
                                        }
                                        if (TERMINAL_PROBES_ENABLED) {
                                            runProbe(wv, "onReady")
                                            val after3 = probeResources.getString(R.string.terminal_probe_after_seconds, 3)
                                            val after8 = probeResources.getString(R.string.terminal_probe_after_seconds, 8)
                                            mainHandler.postDelayed({ webViewRef?.let { runProbe(it, after3) } }, 3000)
                                            mainHandler.postDelayed({ webViewRef?.let { runProbe(it, after8) } }, 8000)
                                        }
                                    }
                                }
                            }

                            @JavascriptInterface
                            fun onResize(rows: Int, cols: Int) {
                                attachmentRef.get()?.resize(rows, cols)
                            }
                        },
                        "MuseBridge",
                    )
                    loadUrl("file:///android_asset/terminal/terminal.html?t=" + System.currentTimeMillis())
                }.also { webViewRef = it }
            },
            modifier =
            Modifier
                .fillMaxWidth()
                .weight(1f),
        )

        Surface(
            color = MaterialTheme.colorScheme.surface,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth()
                    .padding(horizontal = MusePaddings.screen, vertical = MusePaddings.labelVerticalGap),
                horizontalArrangement = Arrangement.spacedBy(MusePaddings.tightGap),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Surface(
                    shape = MuseShapes.small,
                    color = MaterialTheme.colorScheme.surfaceContainer,
                    modifier = Modifier.weight(1f),
                ) {
                    val hint = stringResource(R.string.terminal_input_hint)
                    BasicTextField(
                        value = input,
                        onValueChange = {
                            input = it
                            inputRevision++
                        },
                        singleLine = true,
                        textStyle = MaterialTheme.typography.bodyMedium.copy(
                            color = MaterialTheme.colorScheme.onSurface,
                            fontFamily = MuseMonoFontFamily,
                        ),
                        cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                        keyboardActions = KeyboardActions(onSend = { sendCommand() }),
                        modifier = Modifier.semantics { contentDescription = hint },
                        decorationBox = { inner ->
                            Box(
                                modifier = Modifier.fillMaxWidth()
                                    .heightIn(min = MusePaddings.touchTarget)
                                    .padding(horizontal = MusePaddings.inputPadding),
                                contentAlignment = Alignment.CenterStart,
                            ) {
                                if (input.isEmpty()) {
                                    Text(hint, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                                inner()
                            }
                        },
                    )
                }
                MuseTactileButton(
                    icon = MuseIcons.send,
                    contentDescription = stringResource(
                        if (sending) R.string.ui106_system_terminal_sending else R.string.terminal_send_cd,
                    ),
                    enabled = terminalState.running && attachment != null && !restarting && !sending && input.isNotBlank(),
                    onClick = ::sendCommand,
                )
            }
        }
    }

    var showWorkspaceOutput by remember { mutableStateOf(false) }
    if (showWorkspaceOutput) TerminalWorkspaceOutput { showWorkspaceOutput = false }

    TerminalActions(
        showActions = showActions,
        onDismissActions = { showActions = false },
        canPreview = shareable?.generation == terminalState.generation && !restarting && !sending,
        capturePreview = {
            val receipt = shareable?.takeIf { collecting.get() === it && !restarting }
            TerminalSendPreview.capture(receipt, session.state.value.generation, chatTarget())
        },
        onSendToAi = onSendToAi,
        onWorkspaceOutput = { showWorkspaceOutput = true },
        onClear = {
            clearReceipt()
            webViewRef?.evaluateJavascript("window.MuseTerm && window.MuseTerm.clearTerm();", null)
        },
        onRestart = if (restarting) null else ::restart,
        onStopProcess = if (terminalState.running && !restarting) ::stopProcess else null,
    )
}
