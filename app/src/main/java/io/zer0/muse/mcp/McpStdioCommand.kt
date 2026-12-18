package io.zer0.muse.mcp

import android.content.Context
import io.zer0.muse.runtime.MuseRuntime
import io.zer0.muse.runtime.RuntimeBridge
import java.io.File

/**
 * P1-A: stdio MCP server 命令解析器。
 *
 * 把用户配置的命令行（如 `npx -y @modelcontextprotocol/server-filesystem /sdcard`）
 * 转换为可直接执行的 argv：
 *  - `node` / `npm` / `npx` → 应用内置运行时（[MuseRuntime]）
 *  - 绝对路径（仅限应用私有目录：nativeLibraryDir / 运行时目录）→ 原样透传
 *  - 其他命令一律拒绝（沙盒内只允许运行内置运行时承载的 Node 系程序）
 */
object McpStdioCommand {

    sealed class Result {
        /** 可直接交给 ProcessBuilder 的 argv（argv[0] 为绝对路径）。 */
        data class Ok(val argv: List<String>) : Result()

        /** 解析失败（命令为空 / 不支持 / 越界路径）。 */
        data class Error(val message: String) : Result()
    }

    private const val GUEST_NODE = "/usr/local/bin/node"

    /** 命令行分词失败的原因；[message] 用于运行期错误结果，界面文案由资源映射。 */
    enum class ParseError(val message: String) {
        EMPTY("命令为空"),
        UNTERMINATED_DOUBLE_QUOTE("命令中的双引号未闭合"),
        UNTERMINATED_SINGLE_QUOTE("命令中的单引号未闭合"),
        TRAILING_ESCAPE("双引号内的反斜杠后缺少字符"),
    }

    sealed class Parsed {
        data class Ok(val tokens: List<String>) : Parsed()
        data class Invalid(val error: ParseError) : Parsed()
    }

    /**
     * 按 shell 风格拆分命令行，保留 Windows 路径与反斜杠：
     *  - 双引号内：`\"` 与 `\\` 是转义，其余反斜杠按字面保留；单引号是普通字符
     *  - 单引号内：所有字符（含反斜杠、双引号）按字面保留，直到下一个单引号
     *  - 引号外：反斜杠按字面保留，单/双引号开启对应引号分组
     *  - `""` 与 `''` 产生空参数；空白分隔参数
     */
    fun parse(commandLine: String): Parsed {
        val tokens = mutableListOf<String>()
        val token = StringBuilder()
        var quote: Char? = null
        var started = false
        var index = 0
        while (index < commandLine.length) {
            val ch = commandLine[index++]
            when {
                quote == '\'' -> {
                    if (ch == '\'') quote = null else token.append(ch)
                }
                quote == '"' -> when {
                    ch == '"' -> quote = null
                    ch == '\\' -> {
                        val next = commandLine.getOrNull(index)
                            ?: return Parsed.Invalid(ParseError.TRAILING_ESCAPE)
                        if (next == '"' || next == '\\') {
                            token.append(next)
                            index++
                        } else {
                            token.append(ch)
                        }
                    }
                    else -> token.append(ch)
                }
                ch == '"' || ch == '\'' -> {
                    quote = ch
                    started = true
                }
                ch.isWhitespace() -> {
                    if (started) {
                        tokens += token.toString()
                        token.clear()
                        started = false
                    }
                }
                else -> {
                    token.append(ch)
                    started = true
                }
            }
        }
        if (quote != null) {
            return Parsed.Invalid(
                if (quote == '"') ParseError.UNTERMINATED_DOUBLE_QUOTE else ParseError.UNTERMINATED_SINGLE_QUOTE,
            )
        }
        if (started) tokens += token.toString()
        return Parsed.Ok(tokens)
    }

    /** 兼容旧调用：语法错误时返回空列表，需要错误原因请用 [parse]。 */
    fun tokenize(commandLine: String): List<String> = (parse(commandLine) as? Parsed.Ok)?.tokens.orEmpty()

    /** 仅做语法校验；返回 null 表示分词成功且首个参数（程序名）非空。 */
    fun syntaxError(commandLine: String): ParseError? = when (val parsed = parse(commandLine)) {
        is Parsed.Invalid -> parsed.error
        is Parsed.Ok -> if (parsed.tokens.isEmpty() || parsed.tokens[0].isEmpty()) ParseError.EMPTY else null
    }

    fun join(command: String, args: List<String>): String = (listOf(command) + args).joinToString(" ") { quote(it) }

    /** 解析后的参数（去掉程序名）；语法错误或命令为空时返回 null。 */
    fun arguments(commandLine: String): List<String>? = when (val parsed = parse(commandLine)) {
        is Parsed.Invalid -> null
        is Parsed.Ok -> parsed.tokens.drop(1).takeIf { parsed.tokens.isNotEmpty() && parsed.tokens[0].isNotEmpty() }
    }

    /** 仅格式化参数列表（不包含程序名），用于界面展示解析结果。 */
    fun formatArgs(args: List<String>): String = args.joinToString(" ") { quote(it) }

    private fun quote(part: String): String =
        if (part.isNotEmpty() && part.none { it.isWhitespace() || it == '"' || it == '\'' }) {
            part
        } else {
            "\"" + part.replace("\\", "\\\\").replace("\"", "\\\"") + "\""
        }

    /**
     * 外置运行环境下的命令解析：node/npm/npx 指向 guest 内的 Node 发行版。
     *
     * 与 [resolve] 分开是为了不让旧路径判断和 guest 路径混在一起：宿主侧的
     * nativeLibraryDir 在 proot 里不可见，能用的只有 filesDir 挂载点。
     */
    fun resolveForGuest(commandLine: String, context: Context): Result {
        val tokens = when (val parsed = parse(commandLine)) {
            is Parsed.Invalid -> return Result.Error(parsed.error.message)
            is Parsed.Ok -> parsed.tokens
        }
        if (tokens.isEmpty() || tokens[0].isEmpty()) return Result.Error(ParseError.EMPTY.message)
        val head = tokens[0]
        val rest = tokens.drop(1).map { RuntimeBridge.toGuestPath(context, it) }
        // Node 发行版自带 npm，直接用 rootfs 里的副本，不依赖 APK 的 npm 数据包。
        val npmCli = "/usr/local/lib/node_modules/npm/bin/npm-cli.js"
        val npxCli = "/usr/local/lib/node_modules/npm/bin/npx-cli.js"
        return when {
            head == "node" -> Result.Ok(listOf(GUEST_NODE) + rest)
            head == "npm" -> Result.Ok(listOf(GUEST_NODE, npmCli) + rest)
            head == "npx" -> Result.Ok(listOf(GUEST_NODE, npxCli) + rest)
            head.startsWith("/") -> {
                val root = runCatching { context.filesDir.canonicalPath }.getOrNull()
                    ?: return Result.Error("无法解析应用目录")
                val file = runCatching { File(head).canonicalPath }.getOrNull()
                    ?: return Result.Error("无法解析路径")
                if (root.isNotBlank() && file.startsWith(root + File.separator) && File(file).isFile) {
                    Result.Ok(listOf(RuntimeBridge.toGuestPath(context, file)) + rest)
                } else {
                    Result.Error("仅允许应用运行时内的程序路径")
                }
            }
            else -> Result.Error(
                "不支持的命令 '$head'（当前支持 node / npm / npx 或应用运行时内的绝对路径）",
            )
        }
    }

    /** 解析命令行 → 可执行 argv。 */
    fun resolve(commandLine: String, context: Context): Result {
        val tokens = when (val parsed = parse(commandLine)) {
            is Parsed.Invalid -> return Result.Error(parsed.error.message)
            is Parsed.Ok -> parsed.tokens
        }
        if (tokens.isEmpty() || tokens[0].isEmpty()) return Result.Error(ParseError.EMPTY.message)
        val head = tokens[0]
        val rest = tokens.drop(1)
        val node = MuseRuntime.nodeBinary(context).absolutePath
        return when {
            head == "node" -> Result.Ok(listOf(node) + rest)
            head == "npm" -> Result.Ok(
                listOf(node, MuseRuntime.npmCli(context).absolutePath) + rest,
            )
            head == "npx" -> Result.Ok(
                listOf(node, File(MuseRuntime.npmDir(context), "bin/npx-cli.js").absolutePath) + rest,
            )
            head.startsWith("/") -> {
                // 绝对路径：仅允许应用私有目录内的程序（防越权执行任意系统/用户文件）
                val f = File(head)
                val allowed = runCatching {
                    f.canonicalPath.startsWith(MuseRuntime.nativeLibDir(context).canonicalPath) ||
                        f.canonicalPath.startsWith(MuseRuntime.runtimeDir(context).canonicalPath)
                }.getOrDefault(false)
                if (allowed && f.isFile) {
                    Result.Ok(tokens)
                } else {
                    Result.Error("仅允许应用运行时内的程序路径")
                }
            }
            else -> Result.Error(
                "不支持的命令 '$head'（当前支持 node / npm / npx 或应用运行时内的绝对路径）",
            )
        }
    }
}
