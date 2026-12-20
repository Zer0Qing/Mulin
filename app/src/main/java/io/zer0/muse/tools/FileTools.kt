package io.zer0.muse.tools

import android.content.Context
import android.webkit.URLUtil
import io.zer0.common.Logger
import io.zer0.muse.ui.common.SsrfGuard
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.jsoup.Jsoup
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

/**
 * v1.0.47 P2-2/P2-3/P2-4: 文件与链接工具集(AI 可调用)。
 *
 * 三个工具补全 AI 处理"用户提供的文件/链接"的能力:
 *  1. read_file      — 读取可用工作区与工具输出里的文本文件
 *  2. create_download — 将文本内容写入 Download 目录,生成用户可见的下载文件
 *  3. parse_link     — 抓取 URL 页面,提取标题+正文(脱壳广告/导航),返回 Markdown
 *
 * 安全设计:
 *  - read_file 路径白名单:仅允许传入的授权工作区根与 filesDir/tool_outputs 真实输出根
 *  - read_file 禁止 ".." 越权、符号链接与应用私有记录,大文件通过字符游标分页读取
 *  - create_download 仅写入公共 Download 目录(MediaStore.Downloads),文件名 sanitize
 *  - parse_link 仅 HTTP/HTTPS,超时 15s;大响应完整保存并可分段读取
 */
object FileTools {
    // Stable tool receipt fields shared by the writer and the chat renderer.
    private const val DOWNLOAD_HEADER = "[成功] 文件已保存到 Download 目录"
    private const val DOWNLOAD_NAME = "文件名: "
    private const val DOWNLOAD_URI = "下载项: "

    internal fun parseDownloadReceipt(result: String): Pair<String, String>? {
        val lines = result.lines()
        if (lines.firstOrNull() != DOWNLOAD_HEADER) return null
        val name = lines.getOrNull(1)?.takeIf { it.startsWith(DOWNLOAD_NAME) }?.removePrefix(DOWNLOAD_NAME) ?: return null
        if (name.isBlank() || name.any { it.isISOControl() || it == '/' || it == '\\' }) return null
        val uri = lines.last().takeIf { it.startsWith(DOWNLOAD_URI) }?.removePrefix(DOWNLOAD_URI) ?: return null
        if (!uri.matches(Regex("content://media/external/downloads/[0-9]+"))) return null
        return name to uri
    }

    const val NAME_READ_FILE = "read_file"
    const val NAME_CREATE_DOWNLOAD = "create_download"
    const val NAME_PARSE_LINK = "parse_link"

    /** 超过该体积时 read_file 默认返回首个字符页,避免一次读入大文件。 */
    private const val READ_FILE_AUTO_PAGE_BYTES = 2 * 1024 * 1024

    /** create_download 内容大小上限 10MB。 */
    private const val CREATE_DOWNLOAD_MAX_BYTES = 10 * 1024 * 1024

    /** parse_link 抓取超时 ms。 */
    private const val PARSE_LINK_TIMEOUT_MS = 15_000

    /** HTML 主体解析预览上限;完整响应正文仍会保存到可分页文件。 */
    private const val PARSE_LINK_PARSE_PREVIEW_CHARS = 1_000_000

    /** B-30: parse_link 手动跟跳转上限(每跳都过 SSRF 主机校验)。 */
    private const val MAX_REDIRECTS = 5

    fun toolDefs(): List<ToolRegistry.ToolDef> = listOf(
        ToolRegistry.ToolDef(
            name = NAME_READ_FILE,
            // v1.0.75 fix (工具审查 01): description 与实现对齐 — 实现拒绝绝对路径,
            // 原描述声称"支持绝对路径"导致模型首次调用必失败(用户反馈"反复试错"根因)。
            description = "读取当前授权工作区与工具输出里的文本文件(UTF-8)。大文件自动分段,可用 offset_chars/length_chars 续读。" +
                "仅支持两种相对引用: 工作区相对路径(如 'notes.txt')、" +
                "工具输出引用(如 'tool_outputs:/xxx.json')。" +
                "不读取应用私有记录、缓存或公共 Download;绝对路径会被拒绝,请勿传 '/storage/emulated/0/...' 形式。",
            parameters = mapOf(
                "path" to "文件相对路径。支持:工作区相对路径(如 'notes.txt')、" +
                    "工具输出引用(如 'tool_outputs:/xxx.json')。" +
                    "绝对路径会被拒绝。",
                "offset_chars" to "字符起始游标;大文件继续读取时使用上次返回的 offset_chars。",
                "length_chars" to "单页字符数,最大 ${TOOL_OUTPUT_READ_PAGE_CHARS}。",
            ),
            required = setOf("path"),
            category = "built-in",
            riskLevel = ToolRiskLevel.SAFE,
        ),
        ToolRegistry.ToolDef(
            name = NAME_CREATE_DOWNLOAD,
            description = "将文本内容写入用户可见的 Download 目录,生成下载文件。" +
                "适用于:AI 生成的长文/代码/JSON/CSV 等需要用户保存查看的内容。" +
                "与 save_to_downloads 等价(二选一);本工具支持 subdir 子目录。" +
                "文件名自动 sanitize(移除特殊字符),同名文件自动追加序号。",
            parameters = mapOf(
                "filename" to "文件名(如 'report.md'、'data.json')",
                "content" to "要写入的文本内容(UTF-8)",
                "subdir" to "Download 下的子目录(如 'AI生成'),默认根目录",
            ),
            required = setOf("filename", "content"),
            category = "built-in",
            riskLevel = ToolRiskLevel.NORMAL,
        ),
        ToolRegistry.ToolDef(
            name = NAME_PARSE_LINK,
            // v1.0.75 fix (工具审查 01): 与 web_fetch/http_get 互斥声明
            description = "抓取 URL 页面,提取标题和正文,返回 Markdown 格式(含标题)。" +
                "自动脱壳广告/导航/侧边栏,适合阅读新闻/博客/文档。" +
                "超时 15 秒,大页面会保存完整源码并提供分段读取入口。" +
                "想要纯文本用 web_fetch;想要原始响应用 http_get。",
            parameters = mapOf(
                "url" to "HTTP/HTTPS URL",
            ),
            required = setOf("url"),
            category = "built-in",
            riskLevel = ToolRiskLevel.SAFE,
        ),
    )

    /**
     * 执行工具调用。
     *
     * @param context 应用上下文(定位 filesDir 下的工具输出根)
     * @param workspaceRoot 工作区根目录(用于解析工作区相对路径)
     */
    suspend fun execute(name: String, args: Map<String, String>, context: Context, workspaceRoot: File): String =
        withContext(Dispatchers.IO) {
            when (name) {
                NAME_READ_FILE -> execReadFile(args, context, workspaceRoot)
                NAME_CREATE_DOWNLOAD -> execCreateDownload(args, context)
                NAME_PARSE_LINK -> execParseLink(args, context)
                else -> "[错误] 未知工具: $name"
            }
        }

    // ============================ read_file ============================

    private fun execReadFile(args: Map<String, String>, context: Context, workspaceRoot: File): String {
        val path = args["path"]?.takeIf { it.isNotBlank() }
            ?: return "[错误] 缺少必填参数 path"

        val trimmedPath = path.trim()
        return io.zer0.common.resultOf {
            val resolution = resolveToolRead(
                trimmedPath,
                workspaceRoot,
                context.filesDir,
                context.cacheDir,
                android.os.Environment.getExternalStoragePublicDirectory(android.os.Environment.DIRECTORY_DOWNLOADS),
            )
            when (resolution) {
                is ToolReadResolution.Found -> readTarget(args, resolution.file, trimmedPath)
                ToolReadResolution.Invalid -> "[错误] 不支持绝对路径、父目录、链接或未知挂载。请用 workspace_mounts 核对授权。"
                ToolReadResolution.Ambiguous -> "[错误] 多个目录有同名文件。请用 workspace_mounts 核对授权，再用 workspace_read 指定挂载。"
                ToolReadResolution.Missing ->
                    "[错误] 文件不存在或不可用。用 workspace_mounts 查看授权目录，" +
                        "工作区用 workspace_read 传相对路径，工具输出只读，请沿用回执中的 tool_outputs:/文件名。"
            }
        }.onError { _, error ->
            Logger.w("FileTools", "读取失败：${error?.javaClass?.simpleName}")
        }.getOrNull() ?: "[错误] 读取失败，请检查文件和当前目录授权。"
    }

    private fun readTarget(args: Map<String, String>, target: File, trimmedPath: String): String {
        if (!target.canRead()) return "[错误] 系统拒绝了读取，请检查目录授权或导入工作区。"
        val size = target.length()
        val requestedOffset = args["offset_chars"]?.toIntOrNull()?.coerceAtLeast(0)
        val requestedLength = args["length_chars"]?.toIntOrNull()?.coerceAtLeast(0)
        if (requestedOffset != null || requestedLength != null || size > READ_FILE_AUTO_PAGE_BYTES) {
            return ToolTextFilePager.readPage(
                file = target,
                path = trimmedPath,
                charset = Charsets.UTF_8,
                requestedOffset = requestedOffset ?: 0,
                requestedLength = requestedLength ?: TOOL_OUTPUT_READ_PAGE_CHARS,
            )
        }

        return target.readText()
    }

    // ============================ create_download ============================

    private fun execCreateDownload(args: Map<String, String>, context: Context): String {
        val filename = args["filename"]?.takeIf { it.isNotBlank() }
            ?: return "[错误] 缺少必填参数 filename"
        val content = args["content"] ?: return "[错误] 缺少必填参数 content"
        val subdir = args["subdir"]?.trim()?.trim('/') ?: ""

        if (content.toByteArray().size > CREATE_DOWNLOAD_MAX_BYTES) {
            return "[错误] 内容过大,上限 ${CREATE_DOWNLOAD_MAX_BYTES / 1024 / 1024}MB"
        }

        // sanitize 文件名:仅保留字母数字下划线点连字符
        val safeFilename = filename.replace(Regex("[^A-Za-z0-9._-]"), "_")
            .takeIf { it.isNotBlank() } ?: "download_${System.currentTimeMillis()}.txt"

        // C-27: subdir 过滤 ".."/"." 段,防止逃逸 Download 目录
        val safeSubdir = subdir.split("/")
            .filter { it.isNotBlank() && it != ".." && it != "." }
            .joinToString("/")

        return runCatching {
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.Q) {
                // B-06: API 29+ scoped storage 直写公共目录必失败(EACCES),
                // 改走 MediaStore.Downloads(自动加入系统下载列表,重名自动加序号)。
                val resolver = context.contentResolver
                val relativePath = if (safeSubdir.isNotBlank()) {
                    "${android.os.Environment.DIRECTORY_DOWNLOADS}/$safeSubdir"
                } else {
                    android.os.Environment.DIRECTORY_DOWNLOADS
                }
                val uri = io.zer0.muse.util.writePendingDownload(
                    resolver,
                    safeFilename,
                    "text/plain",
                    relativePath,
                    content.toByteArray(),
                )
                val savedName = runCatching {
                    resolver.query(uri, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)?.use { row ->
                        if (row.moveToFirst()) row.getString(0) else safeFilename
                    }
                }.getOrNull() ?: safeFilename
                Logger.i("FileTools", "create_download 成功(MediaStore): $safeFilename (${content.length} chars)")
                "$DOWNLOAD_HEADER\n$DOWNLOAD_NAME$savedName" +
                    (if (safeSubdir.isNotBlank()) "\n子目录: $safeSubdir" else "") +
                    "\n大小: ${content.length} 字符\n$DOWNLOAD_URI$uri"
            } else {
                // Android 9 以下:直接写公共目录(需 WRITE_EXTERNAL_STORAGE)
                val hasWritePerm = androidx.core.content.ContextCompat.checkSelfPermission(
                    context, android.Manifest.permission.WRITE_EXTERNAL_STORAGE,
                ) == android.content.pm.PackageManager.PERMISSION_GRANTED
                if (!hasWritePerm) return "[错误] 缺少写存储权限(WRITE_EXTERNAL_STORAGE)"
                val downloadDir = android.os.Environment.getExternalStoragePublicDirectory(android.os.Environment.DIRECTORY_DOWNLOADS)
                val targetDir = if (safeSubdir.isNotBlank()) File(downloadDir, safeSubdir) else downloadDir
                check(targetDir.canonicalFile.toPath().startsWith(downloadDir.canonicalFile.toPath()))
                val target = io.zer0.muse.util.writeUniqueDownload(targetDir, safeFilename, content.toByteArray())
                Logger.i("FileTools", "create_download 成功: ${target.absolutePath} (${content.length} chars)")
                "$DOWNLOAD_HEADER\n路径: ${target.absolutePath}\n大小: ${content.length} 字符"
            }
        }.getOrElse {
            Logger.w("FileTools", "create_download 失败: ${it.message}", it)
            if (it is io.zer0.muse.util.IncompleteDownload) {
                "[错误] 写入失败，下载目录可能留有不完整的文件"
            } else {
                "[错误] 写入失败: ${it.message}"
            }
        }
    }

    // ============================ parse_link ============================

    private fun execParseLink(args: Map<String, String>, context: Context): String {
        val urlStr = args["url"]?.takeIf { it.isNotBlank() }
            ?: return "[错误] 缺少必填参数 url"

        if (!URLUtil.isNetworkUrl(urlStr)) return "[错误] 仅支持 HTTP/HTTPS URL"
        if (!urlStr.startsWith("http://") && !urlStr.startsWith("https://")) {
            return "[错误] URL 必须以 http:// 或 https:// 开头"
        }

        // G3: SSRF 防护收敛到 SsrfGuard — 拒绝回环/私网/链路本地/保留地址(含
        // IPv4-mapped IPv6 与 fc00::/7 ULA,解析失败时保守拒绝)。
        // 防止 parse_link 抓取本机/内网服务。
        if (SsrfGuard.isBlocked(urlStr)) {
            return "[错误] 目标地址属于回环/内网/保留地址,已拒绝抓取"
        }

        return runCatching {
            // B-30: 手动跟跳转 — instanceFollowRedirects=true 时 302 可带向内网
            // (初始 host 校验通过后,重定向目标不再校验)。关闭自动跟随,
            // 每一跳都重新过 SsrfGuard.isBlocked,最多 MAX_REDIRECTS 次。
            var currentUrl = urlStr
            var redirects = 0
            var conn: HttpURLConnection? = null
            while (true) {
                // G3: 每跳 URL 整体过 SsrfGuard(含 scheme 校验)
                if (SsrfGuard.isBlocked(currentUrl)) {
                    return "[错误] 目标地址属于回环/内网/保留地址,已拒绝抓取"
                }
                conn?.disconnect()
                val u = URL(currentUrl)
                conn = (u.openConnection() as HttpURLConnection).apply {
                    connectTimeout = PARSE_LINK_TIMEOUT_MS
                    readTimeout = PARSE_LINK_TIMEOUT_MS
                    requestMethod = "GET"
                    setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android) Muse/1.0")
                    setRequestProperty("Accept", "text/html,application/xhtml+xml")
                    instanceFollowRedirects = false
                }
                val code = conn.responseCode
                if (code in 300..399) {
                    val location = conn.getHeaderField("Location") ?: return "[错误] HTTP $code: 重定向缺少 Location"
                    redirects++
                    if (redirects > MAX_REDIRECTS) return "[错误] 重定向次数超过上限($MAX_REDIRECTS),已终止"
                    // 相对 Location 按当前 URL 解析
                    currentUrl = URL(u, location).toExternalForm()
                    continue
                }
                break
            }
            val finalConn = conn ?: return "[错误] 抓取失败: 连接未建立"
            try {
                val code = finalConn.responseCode
                if (code !in 200..299) return "[错误] HTTP $code: ${finalConn.responseMessage}"

                val contentType = finalConn.contentType ?: ""
                if (!contentType.contains("html", ignoreCase = true)) {
                    val captured = finalConn.inputStream.bufferedReader(Charsets.UTF_8).use { reader ->
                        captureTextStream(
                            reader = reader,
                            outputDirectory = File(context.filesDir, TOOL_OUTPUTS_DIR),
                            filePrefix = "parse_link",
                            previewLimitChars = 0,
                        )
                    }
                    return "[非 HTML 内容: $contentType]\n\n${captured.reference}"
                }

                // Retain the complete response while only building a bounded DOM parse preview.
                val captured = finalConn.inputStream.bufferedReader(Charsets.UTF_8).use { reader ->
                    captureTextStream(
                        reader = reader,
                        outputDirectory = File(context.filesDir, TOOL_OUTPUTS_DIR),
                        filePrefix = "parse_link_html",
                        previewLimitChars = PARSE_LINK_PARSE_PREVIEW_CHARS,
                    )
                }
                finalConn.disconnect()

                val doc = Jsoup.parse(captured.preview, currentUrl)
                val title = doc.title().trim().ifBlank { "(无标题)" }
                // Jsoup 自动移除 script/style,再选 article 或 body
                val article = doc.selectFirst("article") ?: doc.body()
                val text = article.text().replace(Regex("\\s{2,}"), "\n").trim()

                Logger.i("FileTools", "parse_link 成功: $currentUrl (${text.length} chars)")
                buildString {
                    append("# ").append(title).append("\n\n来源: ").append(currentUrl).append("\n\n")
                    append(text)
                    if (captured.savedFile != null) {
                        if (captured.totalChars > PARSE_LINK_PARSE_PREVIEW_CHARS) {
                            append("\n\n[解析仅覆盖前 $PARSE_LINK_PARSE_PREVIEW_CHARS 个字符;完整网页源码可分段读取]\n")
                        } else {
                            append("\n\n[完整网页源码可分段读取]\n")
                        }
                        append(captured.reference)
                    }
                }
            } finally {
                finalConn.disconnect()
            }
        }.getOrElse {
            Logger.w("FileTools", "parse_link 失败: ${it.message}", it)
            "[错误] 抓取失败: ${it.message}"
        }
    }
}

/**
 * v1.0.47 P2: FileTools 注册器 — 把 read_file/create_download/parse_link 注册到 ToolRegistry。
 *
 * 依赖 ToolRegistry + WorkspaceManager(取 rootDir)+ Context。
 */
class FileToolsRegistrar(
    private val toolRegistry: ToolRegistry,
    private val context: Context,
    private val workspaceRoot: File,
) {
    init {
        registerAll()
    }

    fun registerAll() {
        FileTools.toolDefs().forEach { def ->
            toolRegistry.register(def) { args ->
                FileTools.execute(def.name, args, context, workspaceRoot)
            }
        }
    }
}
