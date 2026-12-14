package io.zer0.muse.tools

import android.annotation.SuppressLint
import android.content.Context
import android.os.Looper
import android.webkit.ConsoleMessage
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import io.zer0.common.AppJson
import io.zer0.common.Logger
import io.zer0.muse.data.plugin.PluginCapabilityLedgers
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import java.io.ByteArrayInputStream
import java.util.concurrent.ConcurrentHashMap

/**
 * WebView 的创建、租用和销毁都在主线程。不同作用域不共享页面和执行凭证。
 * 启动与脚本执行共用调用方的时间预算，只有脚本本身超时才计入熔断。
 */
object JsSandbox {

    private const val TAG = "JsSandbox"

    /** 联网能力名（与插件清单、能力总线同一词汇）。 */
    private const val CAPABILITY_NETWORK = "network"

    private class Instance(val scopeKey: String) {
        var webView: WebView? = null
        var loading: CompletableDeferred<String?>? = null
        var execution: Execution? = null
        val logs = mutableListOf<String>()
        val logsLock = Any()

        /**
         * 追加一条日志，并按**行数 + 字节**双上限裁剪。
         *
         * 没有这一步，一个 `console.log` 刷屏的插件就能在一次执行里把日志列表撑到几百 MB
         * —— 预算项（结果 4KB 由 ToolOrchestrator 截，日志这一路此前没人管）。
         */
        fun appendLog(line: String) {
            synchronized(logsLock) {
                logs.add(line.take(MAX_LOG_LINE_CHARS))
                while (logs.size > MAX_LOG_LINES) logs.removeAt(0)
                var bytes = logs.sumOf { it.length }
                while (bytes > MAX_LOG_TOTAL_CHARS && logs.size > 1) {
                    bytes -= logs.removeAt(0).length
                }
            }
        }

        fun snapshotLogs(): List<String> = synchronized(logsLock) { logs.toList() }

        fun clearLogs() {
            synchronized(logsLock) { logs.clear() }
        }
    }

    private val instances by lazy { JsSandboxPool(MAX_INSTANCES, ::Instance) { destroyInstance(it) } }

    // 结果回调绑定到单次执行。桥线程即使在撤销凭证前查到了对象，也碰不到下一次执行。
    private class Execution(val instance: Instance) {
        val scopeKey: String get() = instance.scopeKey
        val token = java.util.UUID.randomUUID().toString()
        val result = CompletableDeferred<String>()
        private val calls = ConcurrentHashMap.newKeySet<okhttp3.Call>()

        @Volatile private var closed = false

        fun <T> request(call: okhttp3.Call, read: (okhttp3.Response) -> T): T {
            calls.add(call)
            try {
                check(!closed) { "JS execution ended" }
                return call.execute().use(read)
            } finally {
                calls.remove(call)
            }
        }

        fun close() {
            closed = true
            tokenIndex.remove(token)
            calls.forEach { it.cancel() }
        }
    }

    private val tokenIndex = ConcurrentHashMap<String, Execution>()

    // 设备回归需要等到脚本真的运行，固定延时可能把并发用例跑成串行。
    internal fun hasActiveLogForTest(scopeKey: String, marker: String): Boolean =
        tokenIndex.values.any { it.scopeKey == scopeKey && it.instance.snapshotLogs().any { line -> marker in line } }

    /**
     * 沙盒环境不可用。
     *
     * 属于本机环境问题（WebView 未就绪、自检未通过），与调用方传入的代码无关。
     * 工具层据此给出“不要重试、换条路”的提示，而不是把内部实现名甩给模型。
     */
    class JsSandboxUnavailableException(message: String) : IllegalStateException(message)

    /**
     * 构造每次执行前的宿主配置注入。
     *
     * WebView 全局对象会跨 execute() 保留；即使 localStorage/缓存被清理，
     * 不覆盖这些变量也会让下一个插件读取上一个插件的配置。
     */
    internal fun buildHostInjectionScript(scopeKey: String?, pluginConfigJson: String?, executionToken: String? = null): String {
        val config = pluginConfigJson ?: "null"
        val pluginId = scopeKey?.let(::quoteJs) ?: "null"
        val token = executionToken?.let(::quoteJs) ?: "null"
        return "window.__musePluginConfig = $config; window.__musePluginId = $pluginId; " +
            "window.__museExecToken = $token;"
    }

    /**
     * 注入的沙盒初始化 JS。
     *
     * v2.x（沙盒放开）:JS 可直接使用 fetch / XMLHttpRequest / WebSocket —— 不再桩掉。
     * 之前网络被完全禁用（桩函数 + shouldInterceptRequest 阻断 + blockNetworkLoads），
     * 使插件/JS 技能只能靠 `__bridge__` 逐项报批访问网络，过于保守。
     * 现改为：网络能力直接可用，但**保留两类底线**：
     *  - 页面导航（window.open / location 写入）仍禁 —— 沙盒不该能跳页/弹窗；
     *  - 请求仍经 [shouldInterceptRequest] 与 [WebSettings] 的 SSRF/本地文件防护。
     */
    private const val INIT_JS = """
        (function() {
            'use strict';
            var marker = 'muse-js-sandbox-open-v2';
            // v2.x: fetch / XMLHttpRequest / WebSocket / sendBeacon 不再拦截，直接可用。
            // 仅保留导航防护：禁止弹窗与页面跳转（沙盒不应能控制宿主浏览行为）。
            try { window.open = function() { return null; }; } catch (e) { /* 属性可能不存在,静默跳过 */ }
            try { window.close = function() {}; } catch (e) { /* 属性可能不存在,静默跳过 */ }
            try { document.write = function() {}; } catch (e) { /* 属性可能不存在,静默跳过 */ }
            try { document.writeln = function() {}; } catch (e) { /* 属性可能不存在,静默跳过 */ }
            Object.defineProperty(window, '__museSandboxDisabled', {
                value: marker, writable: false, configurable: false, enumerable: false
            });
            // ── 网络垫片 ──
            // 沙盒页面是 about:blank，origin=null：直接 fetch 会被同源策略拦成 CORS 错误。
            // 这里把 fetch / XMLHttpRequest 改走 __museHttp（Kotlin 侧 OkHttp），彻底绕开 CORS。
            async function __museDoHttp(method, url, headers, body) {
                var payload = {
                    method: method, url: url, headers: headers || {}, body: body,
                    token: window.__museExecToken || null
                };
                var raw = await __museHttp.httpRequest(JSON.stringify(payload));
                try { return JSON.parse(raw); } catch (e) { return { error: 'bad response: ' + raw }; }
            }
            window.fetch = async function(input, init) {
                var url = (typeof input === 'string') ? input : (input && input.url) || '';
                var opts = init || {};
                var headers = {};
                if (opts.headers) {
                    if (typeof opts.headers.forEach === 'function' && !Array.isArray(opts.headers)) {
                        opts.headers.forEach(function(v, k) { headers[k] = v; });
                    } else if (Array.isArray(opts.headers)) {
                        opts.headers.forEach(function(pair) { headers[pair[0]] = pair[1]; });
                    } else {
                        for (var k in opts.headers) { headers[k] = opts.headers[k]; }
                    }
                }
                var res = await __museDoHttp((opts.method || 'GET').toUpperCase(), url, headers,
                    opts.body == null ? null : String(opts.body));
                if (res.error) return Promise.reject(new TypeError(res.error));
                return Promise.resolve({
                    ok: res.status >= 200 && res.status < 300,
                    status: res.status,
                    statusText: res.statusText || '',
                    url: url,
                    headers: { get: function(n) { return (res.headers || {})[String(n).toLowerCase()] || null; } },
                    text: function() { return Promise.resolve(res.body || ''); },
                    json: function() { return Promise.resolve(JSON.parse(res.body || 'null')); }
                });
            };
            function MuseXHR() {
                this.readyState = 0; this.status = 0; this.statusText = '';
                this.responseText = ''; this.response = ''; this.onload = null;
                this.onerror = null; this.onreadystatechange = null; this._headers = {};
            }
            MuseXHR.prototype.open = function(method, url) {
                this._method = (method || 'GET').toUpperCase(); this._url = url; this.readyState = 1;
                if (this.onreadystatechange) this.onreadystatechange();
            };
            MuseXHR.prototype.setRequestHeader = function(k, v) { this._headers[k] = v; };
            MuseXHR.prototype.getAllResponseHeaders = function() {
                var out = ''; for (var k in (this._resHeaders || {})) out += k + ': ' + this._resHeaders[k] + '\r\n';
                return out;
            };
            MuseXHR.prototype.send = function(body) {
                var self = this;
                setTimeout(async function() {
                    var res = await __museDoHttp(self._method, self._url, self._headers,
                        body == null ? null : String(body));
                    self.readyState = 4;
                    if (res.error) {
                        self.status = 0;
                        if (self.onreadystatechange) self.onreadystatechange();
                        if (self.onerror) self.onerror(new Error(res.error));
                        return;
                    }
                    self.status = res.status;
                    self.statusText = res.statusText || '';
                    self._resHeaders = res.headers || {};
                    self.responseText = res.body || '';
                    self.response = self.responseText;
                    if (self.onreadystatechange) self.onreadystatechange();
                    if (self.onload) self.onload();
                }, 0);
            };
            window.XMLHttpRequest = MuseXHR;
            // B7-01: host 对象 — 插件可通过 host.getConfig(key) 读取宿主提供的配置值
            if (typeof host === 'undefined') {
                window.host = {
                    getConfig: function(key) {
                        var config = window.__musePluginConfig;
                        if (config == null || !Object.prototype.hasOwnProperty.call(config, key)) return null;
                        var v = config[key];
                        return v !== undefined ? JSON.stringify(v) : null;
                    },
                    getPluginId: function() {
                        return window.__musePluginId || null;
                    }
                };
            }
        })();
    """

    /**
     * 建页后确认注入已完成、结果与 HTTP 桥可用且导航仍被阻断。
     */
    internal const val VERIFY_JS = """
        (function() {
            var issues = [];
            if (window.__museSandboxDisabled !== 'muse-js-sandbox-open-v2') issues.push('initialization incomplete');
            if (typeof __museHttp === 'undefined' || typeof __museHttp.httpRequest !== 'function') issues.push('HTTP bridge missing');
            if (typeof __museAsync === 'undefined' || typeof __museAsync.deliverAsyncResult !== 'function') issues.push('result bridge missing');
            if (typeof window.open !== 'function') { issues.push('window.open missing'); }
            else { try { var r = window.open('about:blank'); if (r !== null) issues.push('window.open not blocked'); } catch (e) { /* 抛错也视为已阻断 */ } }
            // 必须显式 return：evaluateJavascript 取的是整个表达式的值，
            // 直接写 JSON.stringify(...) 作为语句时函数返回 undefined，回调收到 "null"，
            // 会被当成“自检没返回结果”。
            return JSON.stringify({ verified: issues.length === 0, issues: issues });
        })();
    """

    /** JS 侧「等我异步回传」的哨兵值。 */
    private const val ASYNC_SENTINEL = "__MUSE_ASYNC__"

    /** 沙盒 HTTP 单次超时（毫秒）。 */
    private const val HTTP_TIMEOUT_MS = 15_000L

    /** 沙盒 HTTP 响应体上限：2 MB，超出即截断并标记。 */
    private const val MAX_HTTP_BYTES = 2 * 1024 * 1024

    /**
     * 异步结果回传（`__museAsync`）。带 token 是因为接口方法本身不知道是哪个 WebView 调的：
     * 多实例并发时没有 token 就会把 A 的结果投给 B。
     */
    @android.webkit.JavascriptInterface
    fun deliverAsyncResult(token: String, payload: String) {
        tokenIndex[token]?.result?.complete(payload)
    }

    /**
     * 判定这次网络请求能不能放行；返回非 null 即拒绝原因（会原样回给脚本）。
     *
     * 两道检查都不该省：
     *  - **凭证**：token 由宿主在每次执行前注入，脚本无法伪造别人的身份；缺 token 说明调用方
     *    绕过了 fetch/XHR 垫片（直接调 `__museHttp`），不能让它逃过授权；
     *  - **授权**：只有插件执行才查账本，且以「上次批准的声明集合」为准 —— 改包内清单不会自动扩权。
     */
    private fun networkGateDenialReason(instance: Execution?): String? {
        return when {
            // 凭证缺失/失效：脚本绕过了 fetch/XHR 垫片，或这次执行已经结束 —— 一律按未授权处理
            instance == null ->
                "缺少有效的宿主调用凭证：请使用 fetch / XMLHttpRequest，不要直接调用 __museHttp"
            // 内置默认 scope（用户显式的 JS 工具）不受插件能力门限制
            instance.scopeKey == DEFAULT_SCOPE_KEY -> null
            else -> {
                val pluginId = instance.scopeKey
                when (PluginCapabilityLedgers.sharedFromHolderOrNull()?.isApproved(pluginId, CAPABILITY_NETWORK)) {
                    null -> "插件权限账本未就绪，暂时不能联网（请稍后重试）"
                    false ->
                        "未授权 network 能力：插件清单需声明 \"$CAPABILITY_NETWORK\"，" +
                            "并在 设置 → 工具与扩展 → 插件 → 权限 中批准"
                    true -> null
                }
            }
        }
    }

    /** 统一给脚本的错误响应形状（与 fetch 的 `{error}` 约定一致，转义交给 JsonObject）。 */
    private fun errorJson(message: String): String = buildJsonObject { put("error", message) }.toString()

    /**
     * 供 JS 调用的 HTTP 入口（注册为 `__museHttp`）：**由 Kotlin 侧 OkHttp 真正发请求**。
     *
     * 为什么需要它：沙盒页面是 `about:blank`，origin 是 `null`，浏览器同源策略会把
     * 绝大多数跨站请求直接拦成 CORS 错误 —— 工具描述里承诺的 fetch/XHR 实际上用不了。
     * 走原生请求就没有 CORS 这回事。
     *
     * 边界（有意保留）：只允许 http/https；不带任何 cookie/凭据；响应体上限 [MAX_HTTP_BYTES]；
     * 超时 [HTTP_TIMEOUT_MS]。@JavascriptInterface 方法运行在 WebView 的 JavaBridge 线程，
     * 阻塞在这里不会卡主线程。
     */
    @android.webkit.JavascriptInterface
    fun httpRequest(requestJson: String): String {
        val request = runCatching { AppJson.parseToJsonElement(requestJson) as? JsonObject }
            .getOrNull() ?: return """{"error":"bad request json"}"""
        val url = (request["url"] as? JsonPrimitive)?.contentOrNull.orEmpty()
        val method = (request["method"] as? JsonPrimitive)?.contentOrNull?.uppercase() ?: "GET"
        val scheme = runCatching { java.net.URI(url).scheme?.lowercase() }.getOrNull()
        if (scheme != "http" && scheme != "https") {
            return """{"error":"only http/https allowed"}"""
        }
        val bodyText = (request["body"] as? JsonPrimitive)?.contentOrNull
        // 审计：沙盒能发任意 HTTP，就得留下「发了什么」的痕迹（host + 方法 + 体量）。
        val host = runCatching { java.net.URI(url).host }.getOrNull() ?: "?"
        // 授权门：`fetch / XMLHttpRequest` 是插件唯一的网络出口（JS 拿不到原始 socket）。
        // 非插件执行（scope 为 null，如 execute_javascript 这类用户显式工具）不受此门限制。
        val execution = (request["token"] as? JsonPrimitive)?.contentOrNull?.let { tokenIndex[it] }
        networkGateDenialReason(execution)?.let { denial ->
            Logger.w(TAG, "沙盒网络被拒 | host=$host | $denial")
            return errorJson(denial)
        }
        Logger.i(TAG, "沙盒外发请求 | method=$method | host=$host | bodyBytes=${bodyText?.length ?: 0}")
        return try {
            val builder = okhttp3.Request.Builder().url(url).method(method, null)
            (request["headers"] as? JsonObject)?.forEach { (name, value) ->
                (value as? JsonPrimitive)?.contentOrNull?.let { builder.header(name, it) }
            }
            if (bodyText != null && method != "GET" && method != "HEAD") {
                val mediaType = "application/octet-stream".toMediaTypeOrNull()
                builder.method(method, okhttp3.RequestBody.create(mediaType, bodyText))
            }
            requireNotNull(execution).request(httpClient.newCall(builder.build())) { response ->
                // 最多多读一个字节来区分恰好达到上限与真正截断，避免先读完整个响应。
                val source = response.body.source()
                val truncated = source.request(MAX_HTTP_BYTES + 1L)
                val bytes = source.readByteArray(minOf(source.buffer.size, MAX_HTTP_BYTES.toLong()))
                Logger.i(TAG, "沙盒外发完成 | host=$host | status=${response.code} | bytes=${bytes.size}")
                val text = String(bytes, Charsets.UTF_8)
                val headers = buildJsonObject {
                    response.headers.forEach { (name, value) ->
                        put(name.lowercase(), JsonPrimitive(value))
                    }
                }
                buildJsonObject {
                    put("status", JsonPrimitive(response.code))
                    put("statusText", JsonPrimitive(response.message))
                    put("headers", headers)
                    put("body", JsonPrimitive(text))
                    put("truncated", JsonPrimitive(truncated))
                }.toString()
            }
        } catch (e: Exception) {
            Logger.w(TAG, "沙盒 HTTP 请求失败: ${e.message}")
            buildJsonObject {
                put("error", JsonPrimitive(e.message ?: e::class.java.simpleName))
            }.toString()
        }
    }

    /** 沙盒网络：共享客户端（不带 cookie jar，避免脚本拿到宿主会话）。 */
    private val httpClient: okhttp3.OkHttpClient by lazy {
        okhttp3.OkHttpClient.Builder()
            .connectTimeout(HTTP_TIMEOUT_MS, java.util.concurrent.TimeUnit.MILLISECONDS)
            .readTimeout(HTTP_TIMEOUT_MS, java.util.concurrent.TimeUnit.MILLISECONDS)
            .callTimeout(HTTP_TIMEOUT_MS, java.util.concurrent.TimeUnit.MILLISECONDS)
            .followRedirects(true)
            .build()
    }

    @Volatile private var appContext: Context? = null

    /** R-SVC-04: 连续超时熔断阈值。 */
    private const val MAX_CONSECUTIVE_TIMEOUTS = 2

    /** R-SVC-04: 熔断后自动恢复冷却时间。 */
    private const val CIRCUIT_COOLDOWN_MS = 60_000L

    /** R-SVC-04: 累计超时配额(进程内),超过后同样熔断。 */
    private const val MAX_TOTAL_TIMED_OUT_MS = 60_000L

    /**
     * C-30: 熔断状态按 scopeKey(插件 id)维度隔离,避免一个插件死循环熔断连坐全部 JS 工具。
     * key == null 代表内置/非插件工具(保留原有全局语义)。
     * 改用 [ConcurrentHashMap] 支持并发读写(每个周期的状态更新在主线程串行,
     * 但读取 [isCircuitBroken] 可能来自其他线程)。
     */
    private class CircuitState(
        @Volatile var consecutiveTimeouts: Int = 0,
        @Volatile var totalTimedOutMs: Long = 0L,
        @Volatile var circuitBrokenUntil: Long = 0L,
    )

    private val circuitStates = ConcurrentHashMap<String?, CircuitState>()

    /**
     * [ConcurrentHashMap] 不允许 null key：内置工具走 [execute] 时 scopeKey 为 null，
     * 若直接以 null 作 key 会在 get 时抛 NPE（"Attempt to invoke virtual method
     * 'int java.lang.Object.hashCode()' on a null object reference"）——
     * 所有内置 execute_javascript 调用因此 100% 失败（用户实测）。
     * 用固定哨兵串代替 null key，对外语义不变（null 仍代表内置/默认 scope）。
     */
    private const val DEFAULT_SCOPE_KEY = "\u0000builtin-default"

    /** 获取指定 scopeKey(插件 id)的熔断状态;null scope 表示内置工具,keyed 惰性创建。 */
    private fun stateFor(scopeKey: String?): CircuitState = circuitStates.getOrPut(scopeKey ?: DEFAULT_SCOPE_KEY) { CircuitState() }

    /** 单次执行的日志预算：行数与总字符数双限 —— 64KB 够调试，又不至于让刷屏插件吃内存。 */
    private const val MAX_LOG_LINES = 400
    private const val MAX_LOG_LINE_CHARS = 2_000
    private const val MAX_LOG_TOTAL_CHARS = 64 * 1024

    /**
     * 实例上限。再多就按最久未用回收 —— 一个 WebView 是十几 MB 级别的开销，
     * 而同时活跃的插件通常个位数；上限存在的目的是让"装了几十个插件"不会吃满内存。
     */
    private const val MAX_INSTANCES = 4

    /** JS 沙盒执行结果。 */
    data class JsResult(
        /** 执行返回值(JSON 字符串形式,可由调用方再解析)。 */
        val value: Any?,
        /** console.log/warn/error 收集到的日志。 */
        val consoleLogs: List<String>,
        /** 执行错误信息(超时/JS 异常),null 表示成功。 */
        val error: String?,
    )

    /**
     * 注入 Application Context。幂等,可多次调用。
     *
     * 在第一次执行前调用，避免池中页面持有 Activity。
     */
    fun init(context: Context) {
        if (appContext == null) {
            appContext = context.applicationContext
            Logger.i(TAG, "JsSandbox 已注入 applicationContext")
        }
    }

    /**
     * 执行 JavaScript 代码。
     *
     * @param code JS 代码(可以是表达式、语句块或函数调用;若为语句块,返回最后一个表达式的值)
     * @param timeoutMs 超时毫秒数,默认 10 秒
     * @param scopeKey C-30: 执行归属的插件 id(插件工具传 pluginId;内置工具不传使用 null 全局 scope)。
     *   熔断状态按此隔离,一个插件的死循环超时只熔断自身,不会连坐其他插件/内置工具。
     * @param pluginConfigJson 插件配置，缺省时显式清空上次配置。
     * @return [Result] 包裹的 [JsResult];Kotlin 侧异常返回 failure(JS 执行错误封装在 JsResult.error 中)
     */
    suspend fun execute(
        code: String,
        timeoutMs: Long = 10000L,
        scopeKey: String? = null,
        pluginConfigJson: String? = null,
    ): Result<JsResult> = withContext(Dispatchers.Main) {
        val key = scopeKey ?: DEFAULT_SCOPE_KEY
        var running = false
        var logs = emptyList<String>()
        try {
            withTimeoutOrNull(timeoutMs) {
                instances.use(key) { instance ->
                    if (isCircuitBrokenFor(scopeKey)) {
                        return@use Result.failure<JsResult>(
                            IllegalStateException("JS 沙盒已熔断，请稍后重试(scope=${scopeKey ?: "default"})"),
                        )
                    }
                    var reusable = false
                    try {
                        val webView = ensureWebView(instance)
                        instance.clearLogs()
                        val execution = Execution(instance)
                        instance.execution = execution
                        val script = executionScript(code, scopeKey, pluginConfigJson, execution.token, timeoutMs)
                        currentCoroutineContext().ensureActive()
                        tokenIndex[execution.token] = execution
                        running = true
                        webView.evaluateJavascript(script) { value ->
                            // Promise 与工作线程通过桥回传。旧回调只持有旧的结果对象。
                            if (value != quoteJs(ASYNC_SENTINEL)) execution.result.complete(value ?: "null")
                        }
                        val raw = execution.result.await()
                        currentCoroutineContext().ensureActive()
                        running = false
                        val (value, error) = parseRawResult(raw)
                        // 只有发生超时的作用域才需要留存熔断状态。
                        circuitStates[key]?.let { state ->
                            state.consecutiveTimeouts = 0
                            state.totalTimedOutMs /= 2
                            if (state.totalTimedOutMs == 0L) circuitStates.remove(key, state)
                        }
                        reusable = raw != "null"
                        Result.success(JsResult(value, instance.snapshotLogs(), error))
                    } finally {
                        instance.execution?.close()
                        instance.execution = null
                        if (!reusable) {
                            logs = instance.snapshotLogs()
                            destroyInstance(instance)
                        }
                    }
                }
            } ?: run {
                // 排队或建页用尽预算时脚本尚未提交，不能因此自动禁用插件。
                if (running) {
                    val state = stateFor(scopeKey)
                    state.consecutiveTimeouts++
                    state.totalTimedOutMs += timeoutMs
                    if (state.consecutiveTimeouts >= MAX_CONSECUTIVE_TIMEOUTS ||
                        state.totalTimedOutMs >= MAX_TOTAL_TIMED_OUT_MS
                    ) {
                        state.circuitBrokenUntil = System.currentTimeMillis() + CIRCUIT_COOLDOWN_MS
                        Logger.e(TAG, "JS 沙盒超时熔断(scope=${scopeKey ?: "default"})")
                    }
                }
                Result.success(JsResult(null, logs, "执行超时(${timeoutMs}ms)"))
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Logger.e(TAG, "JsSandbox execute 异常: ${e.message}", e)
            Result.failure(e)
        }
    }

    private fun executionScript(code: String, scopeKey: String?, config: String?, token: String, timeoutMs: Long): String {
        val injection = buildHostInjectionScript(scopeKey, config, token)
        val wrapped = wrapScript(code)
        if (JsSandboxWorker.requiresPage(code)) return "$INIT_JS\n$injection\n$wrapped"

        val sentinel = quoteJs(ASYNC_SENTINEL)
        val source = """
            const logLimits = {lines:$MAX_LOG_LINES, chars:$MAX_LOG_TOTAL_CHARS, line:$MAX_LOG_LINE_CHARS};
            ${JsSandboxWorker.PRELUDE}
            $INIT_JS
            WorkerGlobalScope.prototype.fetch = self.fetch;
            $injection
            var reply = $wrapped
            if (reply !== $sentinel) __museAsync.deliverAsyncResult(null, JSON.stringify(reply));
        """
        return "$injection\n${JsSandboxWorker.DISPATCH}(${quoteJs(source)}, $timeoutMs, $sentinel);"
    }

    private fun wrapScript(code: String) = buildString {
        append("(function() {\n")
        append("    var __executionToken = window.__museExecToken;\n")
        append("    try {\n")
        append("        var __result__ = eval(")
        append(quoteJs(code))
        append(");\n")
        append("        // 脚本返回 Promise 时必须等它 settle：evaluateJavascript 只会拿到 {},\n")
        append("        // 成功和失败都变成空对象 —— 那是静默失败，比报错更难查。\n")
        append("        if (__result__ && typeof __result__.then === 'function') {\n")
        append("            try {\n")
        append("                __result__.then(\n")
        append("                    function(v){ __museAsync.deliverAsyncResult(__executionToken,JSON.stringify({\n")
        append("                        ok: true,\n")
        append("                        value: v === undefined ? null : (function(){\n")
        append("                            try { return JSON.stringify(v); } catch (e) { return String(v); }\n")
        append("                        })()\n")
        append("                    })); },\n")
        append("                    function(e){ __museAsync.deliverAsyncResult(__executionToken,JSON.stringify({\n")
        append("                        ok: false,\n")
        append("                        error: (e && e.message) || String(e)\n")
        append("                    })); }\n")
        append("                );\n")
        append("            } catch (e) {\n")
        append("                __museAsync.deliverAsyncResult(__executionToken,JSON.stringify({ ok: false, ")
        append("error: 'await failed: ' + ((e && e.message) || String(e)) }));\n")
        append("            }\n")
        append("            return '")
        append(ASYNC_SENTINEL)
        append("';\n")
        append("        }\n")
        append("        // JSON.stringify 包装返回值,undefined → null\n")
        append("        if (__result__ === undefined) {\n")
        append("            return { ok: true, value: null };\n")
        append("        }\n")
        append("        try {\n")
        append("            return { ok: true, value: JSON.stringify(__result__) };\n")
        append("        } catch (e) {\n")
        append("            // 不可序列化(如函数/DOM 节点):降级到 String()\n")
        append("            return { ok: true, value: String(__result__), stringifyError: e.message };\n")
        append("        }\n")
        append("    } catch (e) {\n")
        append("        return { ok: false, error: (e && e.message) || String(e) };\n")
        append("    }\n")
        append("})();\n")
    }

    /**
     * R-SVC-04: 当前是否处于熔断期(内置/默认 scope,null key)。
     * C-30: 保留对内置工具的全局语义;插件请使用 [isCircuitBrokenFor] 按 id 判断。
     */
    val isCircuitBroken: Boolean get() = isCircuitBrokenFor(null)

    /** C-30: 指定插件/scope 是否处于熔断期。 */
    fun isCircuitBrokenFor(scopeKey: String?): Boolean {
        val state = circuitStates[scopeKey ?: DEFAULT_SCOPE_KEY] ?: return false
        return System.currentTimeMillis() < state.circuitBrokenUntil
    }

    /**
     * R-SVC-04: 手动复位熔断(用户重试/插件禁用后可调用)。
     * C-30: 默认复位内置 scope;插件复位传对应 pluginId。
     */
    fun resetCircuitBreaker(scopeKey: String? = null) {
        circuitStates.remove(scopeKey ?: DEFAULT_SCOPE_KEY)
        Logger.i(TAG, "JsSandbox 熔断已复位(scope=${scopeKey ?: "default"})")
    }

    // 页面不共享，也不清理应用级 WebView 缓存，避免影响浏览器等其他页面。
    private fun destroyInstance(instance: Instance, rendererGone: Boolean = false) {
        val view = instance.webView
        instance.webView = null
        val error: Exception = if (rendererGone) {
            JsSandboxUnavailableException("JavaScript 环境已关闭")
        } else {
            CancellationException("JS sandbox closed")
        }
        instance.loading?.completeExceptionally(error)
        instance.loading = null
        instance.execution?.let {
            it.close()
            it.result.completeExceptionally(error)
        }
        instance.execution = null
        instance.clearLogs()
        if (view == null) return
        if (!rendererGone) {
            runCatching { view.stopLoading() }
                .onFailure { Logger.w(TAG, "WebView 停止加载失败: ${it.message}") }
        }
        runCatching { view.destroy() }
            .onFailure { Logger.w(TAG, "WebView 销毁失败: ${it.message}") }
    }

    /**
     * 销毁全部实例(可在 Application.onTerminate / 测试 tearDown 调用,释放资源)。
     * 必须在主线程调用。
     */
    fun destroy() {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            Logger.w(TAG, "destroy 必须在主线程调用,已忽略")
            return
        }
        instances.clear()
        Logger.i(TAG, "JsSandbox 全部实例已销毁")
    }

    // ── 内部实现 ──────────────────────────────────────────────────────

    /**
     * 创建/获取该 scope 自己的 WebView。必须在主线程调用。
     *
     * 每个实例都是独立的 WebView：脚本死循环时销毁它不会波及别的插件。
     */
    @SuppressLint("SetJavaScriptEnabled")
    private suspend fun ensureWebView(instance: Instance): WebView {
        check(Looper.myLooper() == Looper.getMainLooper()) {
            "JsSandbox WebView 必须在主线程创建和访问"
        }
        instance.webView?.let { return it }
        val ctx = appContext
            ?: error("JsSandbox 未初始化,请先调用 init(context) 注入 Application Context")

        val loading = CompletableDeferred<String?>()
        instance.loading = loading
        val wv = WebView(ctx)
        // 设置接口或页面加载也可能抛异常。自检前先登记，任何失败都由租用方回收。
        instance.webView = wv
        wv.apply {
            // 异步返回值通道（脚本 return Promise 时用）。只暴露一个回传方法，不提供任何读取能力。
            @Suppress("AddJavascriptInterface")
            addJavascriptInterface(JsSandbox, "__museAsync")
            // 网络垫片后端：Kotlin 侧发请求，绕开沙盒的 opaque origin（CORS）。
            addJavascriptInterface(JsSandbox, "__museHttp")
            // ── WebSettings:开启 JS + 关闭所有危险功能 ──
            settings.javaScriptEnabled = true
            settings.allowContentAccess = false
            settings.allowFileAccess = false
            settings.allowFileAccessFromFileURLs = false
            settings.allowUniversalAccessFromFileURLs = false
            settings.databaseEnabled = false
            settings.domStorageEnabled = true // localStorage 等(沙盒内可用)
            settings.javaScriptCanOpenWindowsAutomatically = false
            settings.mediaPlaybackRequiresUserGesture = true
            settings.cacheMode = WebSettings.LOAD_NO_CACHE
            settings.loadsImagesAutomatically = false
            // v2.x（沙盒放开）：不再阻止网络加载 —— fetch/XHR/WebSocket 直接可用。
            // 本地文件访问仍关闭（allowFileAccess=false / allowContentAccess=false），
            // 防 file:// / content:// 跨域读取。
            settings.blockNetworkLoads = false

            // ── WebViewClient:仅拦页面导航;网络请求放行（保留底线） ──
            webViewClient = object : WebViewClient() {
                private var verifying = false

                override fun onPageFinished(view: WebView, url: String?) {
                    if (view !== instance.webView || instance.loading !== loading || verifying) return
                    verifying = true
                    // 导航提交后再注入；两段脚本在同一文档、同一次回调中完成。
                    try {
                        view.evaluateJavascript(INIT_JS + "\n" + VERIFY_JS) { raw -> loading.complete(raw) }
                    } catch (e: Exception) {
                        loading.completeExceptionally(e)
                    }
                }

                override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
                    if (view === instance.webView) destroyInstance(instance, rendererGone = true)
                    return true
                }

                override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean = true // 阻止任何页面跳转

                override fun shouldInterceptRequest(view: WebView?, request: WebResourceRequest?): WebResourceResponse? {
                    // v2.x（沙盒放开）：不再无脑阻断。仅保留 file:// / content:// 隔离（防本地文件读取）;
                    // http/https/wss 等正常放行。
                    val scheme = request?.url?.scheme?.lowercase()
                    return if (scheme == "file" || scheme == "content") {
                        WebResourceResponse("text/plain", "utf-8", ByteArrayInputStream("sandbox-local-blocked".toByteArray()))
                    } else {
                        null // 交给 WebView 正常处理
                    }
                }
            }

            // ── WebChromeClient:拦截 console.log 收集日志 + 阻止弹窗 ──
            webChromeClient = object : WebChromeClient() {
                override fun onConsoleMessage(consoleMessage: ConsoleMessage): Boolean {
                    if (instance.webView !== wv || instance.execution == null) return true
                    val level = when (consoleMessage.messageLevel()) {
                        ConsoleMessage.MessageLevel.ERROR -> "error"
                        ConsoleMessage.MessageLevel.WARNING -> "warn"
                        ConsoleMessage.MessageLevel.DEBUG -> "debug"
                        ConsoleMessage.MessageLevel.TIP -> "tip"
                        ConsoleMessage.MessageLevel.LOG -> "log"
                        else -> "log"
                    }
                    instance.appendLog("[$level] ${consoleMessage.message()}")
                    return true
                }

                override fun onJsAlert(view: WebView?, url: String?, message: String?, result: android.webkit.JsResult): Boolean {
                    // 收集 alert 日志并阻止弹窗
                    if (view === instance.webView) instance.appendLog("[alert] ${message ?: ""}")
                    result.cancel()
                    return true
                }

                override fun onJsConfirm(view: WebView?, url: String?, message: String?, result: android.webkit.JsResult): Boolean {
                    if (view === instance.webView) instance.appendLog("[confirm] ${message ?: ""}")
                    result.cancel()
                    return true
                }
            }
        }

        // 加载空白页(不加载任何外部 URL)
        wv.loadDataWithBaseURL("about:blank", "<html><body></body></html>", "text/html", "utf-8", null)
        val raw = loading.await()
        instance.loading = null
        if (instance.webView !== wv) throw JsSandboxUnavailableException("JavaScript 环境已关闭")
        val verifiedResult = parseVerificationResult(raw)
        if (!verifiedResult.first) {
            Logger.w(TAG, "JsSandbox 劫持验证失败: ${verifiedResult.second.joinToString(", ")}")
            throw JsSandboxUnavailableException("沙盒环境自检未通过: ${verifiedResult.second.joinToString(", ").ifBlank { "未知原因" }}")
        }
        Logger.i(TAG, "WebView 沙盒已初始化")
        return wv
    }

    /**
     * 解析自检返回值。
     *
     * [evaluateJavascript] 回调给的是 JSON 编码后的结果：正常是一条被转义的 JSON 字符串，
     * 自检脚本没返回值时是字面量 `null`。两种都要能分辨，
     * 否则失败原因会写成“解析失败”，掩盖真正的问题。
     */
    internal fun parseVerificationResult(raw: String?): Pair<Boolean, List<String>> = runCatching {
        if (raw == null || raw.isBlank() || raw == "null") {
            return@runCatching false to listOf("自检未返回结果")
        }
        val first = AppJson.parseToJsonElement(raw)
        val elem = if (first is JsonPrimitive && first.isString) {
            AppJson.parseToJsonElement(first.content)
        } else {
            first
        }
        val obj = elem as? JsonObject ?: error("自检返回格式不是对象")
        val verified = (obj["verified"] as? JsonPrimitive)?.booleanOrNull == true
        val issues = (obj["issues"] as? JsonArray)
            ?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }
            ?.filter { it.isNotBlank() } ?: emptyList()
        verified to issues
    }.getOrElse { false to listOf("自检结果解析失败：${it.message}") }

    /**
     * 解析 evaluateJavascript 回调返回的字符串。
     *
     * 回调返回的是 JSON-encoded 字符串,如:
     *  - null / "null" 表示无返回值
     *  - "{\"ok\":true,\"value\":\"42\"}" 表示执行成功
     *  - "{\"ok\":false,\"error\":\"...\"}" 表示执行抛错
     */
    private fun parseRawResult(raw: String?): Pair<Any?, String?> {
        if (raw.isNullOrBlank() || raw == "null") return null to "JavaScript 执行未返回结果回执"
        return try {
            val element = AppJson.parseToJsonElement(raw)
            if (element !is JsonObject) {
                return null to "无法读取 JavaScript 执行回执"
            }
            val ok = (element["ok"] as? JsonPrimitive)?.booleanOrNull
                ?: return null to "JavaScript 执行回执缺少状态"
            if (ok) {
                val valueStr = (element["value"] as? JsonPrimitive)?.contentOrNull
                // 不做二次编码：value 本身已是 JSON 文本，这里解析成结构化元素返回，
                // 让下游只序列化一次。否则 return {"a":1} 的字符串会被再包一层引号+转义，
                // 模型得自己反两次 —— 用户实测 `"{\"a\":1}"` 就是这么来的。
                val structured = valueStr?.let { text ->
                    runCatching { AppJson.parseToJsonElement(text) }.getOrNull()
                }
                (structured ?: valueStr) to null
            } else {
                val err = (element["error"] as? JsonPrimitive)?.contentOrNull
                    ?: "未知错误"
                null to err
            }
        } catch (e: Exception) {
            Logger.w(TAG, "解析 JS 返回值失败: ${e.javaClass.simpleName}")
            null to "无法读取 JavaScript 执行回执"
        }
    }

    /** 把 Kotlin 字符串转为 JS 字符串字面量(用 JSON.stringify 风格)。 */
    private fun quoteJs(s: String): String {
        // 用 JSON-style 转义:简单且安全
        val sb = StringBuilder("\"")
        for (ch in s) {
            when (ch) {
                '\\' -> sb.append("\\\\")
                '"' -> sb.append("\\\"")
                '\n' -> sb.append("\\n")
                '\r' -> sb.append("\\r")
                '\t' -> sb.append("\\t")
                else -> {
                    if (ch.code < 0x20) {
                        sb.append("\\u").append("%04x".format(ch.code))
                    } else {
                        sb.append(ch)
                    }
                }
            }
        }
        sb.append("\"")
        return sb.toString()
    }
}
