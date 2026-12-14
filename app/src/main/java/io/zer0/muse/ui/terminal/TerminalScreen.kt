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
import io.zer0.muse.terminal.TerminalSendPreview
import io.zer0.muse.terminal.TerminalSessionManager
import io.zer0.muse.terminal.TerminalSessionStore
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

/**
 * v2.x 终端一期:应用沙盒终端页。
 *
 * - 显示:xterm.js(assets/terminal)运行在 WebView 中,ANSI 颜色与 UTF-8 完整支持;
 * - 会话:[TerminalSessionStore] 进程级单例,离开页面会话不杀,回来继续;
 * - 输入:底部 Compose 输入行(IME 友好),本地回显后写入会话 stdin;
 * - 后续:PTY 引擎接入后,交互式程序与 Ctrl-C 信号在此页直接可用,UI 无需改动。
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
    val pendingJs = remember { ArrayDeque<Pair<Long, String>>() }

    fun pushToTerminal(bytes: ByteArray, generation: Long = session.state.value.generation) {
        val b64 = Base64.encodeToString(bytes, Base64.NO_WRAP)
        val js = "window.MuseTerm && window.MuseTerm.writeB64('$b64');"
        mainHandler.post {
            if (session.state.value.generation != generation) return@post
            val wv = webViewRef
            if (wv != null && webReady) {
                wv.evaluateJavascript(js, null)
            } else {
                pendingJs.addLast(generation to js)
            }
        }
    }

    fun pushText(text: String) = pushToTerminal(text.toByteArray(Charsets.UTF_8))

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
        session.setListener(
            TerminalSessionManager.Listener { generation, bytes ->
                collecting.get()?.takeIf { it.generation == generation }?.append(bytes)
                pushToTerminal(bytes, generation)
            },
        )
        // v2.2.1: ensureStarted 含进程启动/文件 IO,移到 IO 线程执行(消除 StrictMode 主线程告警)
        val startJob = scope.launch(Dispatchers.IO) { session.ensureStarted() }
        onDispose {
            startJob.cancel()
            session.setListener(null)
            // 会话保留(进程级单例),仅回收 WebView,避免泄漏;下次进入重载缓冲
            webViewRef?.destroy()
            webViewRef = null
        }
    }
    LaunchedEffect(terminalState) {
        terminalState.exitCode?.let { code ->
            collecting.get()?.takeIf { it.generation == terminalState.generation }
                ?.append("\n[exit=$code]\n".toByteArray())
            pushText("\r\n" + context.getString(R.string.terminal_session_exited, code) + "\r\n")
        }
    }

    var showActions by remember { mutableStateOf(false) }
    var restarting by remember { mutableStateOf(false) }
    var webFailed by remember { mutableStateOf(false) }
    val moreLabel = stringResource(R.string.agent_screen_more_actions)

    fun restart() {
        if (restarting) return
        restarting = true
        clearReceipt()
        scope.launch {
            try {
                withContext(Dispatchers.IO) { session.restart() }
                if (session.state.value.running) {
                    pushText("\r\n" + context.getString(R.string.terminal_session_restarted) + "\r\n")
                }
            } finally {
                restarting = false
            }
        }
    }

    fun interrupt() {
        if (!session.sendInterrupt()) {
            Toast.makeText(context, R.string.runtime_terminal_interrupt_failed, Toast.LENGTH_SHORT).show()
        }
    }

    fun sendCommand() {
        val current = session.state.value
        if (restarting || !current.running || current.generation != terminalState.generation ||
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
        val receipt = session.write(generation, draft + "\n")
        pendingSend = candidate
        scope.launch {
            val result = receipt?.await() ?: TerminalWriteResult.NOT_WRITTEN
            if (pendingSend !== candidate) return@launch
            pendingSend = null
            if (session.state.value.generation != generation) {
                collecting.compareAndSet(candidate, null)
                return@launch
            }
            when (result) {
                TerminalWriteResult.WRITTEN -> {
                    if (inputRevision == revision) input = ""
                    if (collecting.get() === candidate) {
                        shareable = candidate
                        if (!isPty) pushToTerminal("❯ $draft\r\n".toByteArray(), generation)
                    }
                }
                TerminalWriteResult.NOT_WRITTEN, TerminalWriteResult.UNCONFIRMED -> {
                    collecting.compareAndSet(candidate, null)
                    val message = if (result == TerminalWriteResult.NOT_WRITTEN) notSent else sendUnconfirmed
                    pushToTerminal("\r\n$message\r\n".toByteArray(), generation)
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
                } else if (terminalState.exitCode != null) {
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
        val exitCode = terminalState.exitCode
        val status = when {
            restarting -> stringResource(R.string.ui106_system_terminal_restarting)
            webFailed -> stringResource(R.string.ui106_system_terminal_output_failed)
            exitCode != null -> stringResource(R.string.ui106_system_terminal_stopped, exitCode)
            terminalState.running && webReady -> stringResource(R.string.ui106_system_terminal_running)
            terminalState.running -> stringResource(R.string.ui106_system_terminal_output_loading)
            else -> stringResource(R.string.ui106_system_terminal_starting)
        }
        Text(
            text = status,
            style = MaterialTheme.typography.bodySmall,
            color = if (exitCode != null || webFailed) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.fillMaxWidth()
                .padding(horizontal = MusePaddings.screen, vertical = MusePaddings.tightGap)
                .semantics { liveRegion = LiveRegionMode.Polite },
        )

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
                                        while (pendingJs.isNotEmpty()) {
                                            val (generation, js) = pendingJs.removeFirst()
                                            if (generation == session.state.value.generation) wv.evaluateJavascript(js, null)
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
                                session.resize(rows, cols)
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
                    enabled = terminalState.running && !restarting && !sending && input.isNotBlank(),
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
    )
}
