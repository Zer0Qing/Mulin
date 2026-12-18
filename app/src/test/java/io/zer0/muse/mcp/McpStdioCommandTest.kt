package io.zer0.muse.mcp

import android.content.Context
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * P1-A: stdio 命令解析器纯逻辑测试。
 *
 * 覆盖：分词（引号）/ node, npm, npx 内置运行时映射 / 非法命令与越界路径拒绝。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class McpStdioCommandTest {

    private val context: Context get() = RuntimeEnvironment.getApplication()

    @Before
    fun setUp() {
        // Robolectric 不预置 nativeLibraryDir（真机由系统提供），补一个稳定路径供路径映射断言。
        context.applicationInfo.nativeLibraryDir = "/tmp/muse-libs"
    }

    @Test
    fun tokenizeHandlesQuotesAndSpaces() {
        assertEquals(
            listOf("npx", "-y", "some package", "arg"),
            McpStdioCommand.tokenize("npx -y \"some package\" arg"),
        )
        assertEquals(emptyList<String>(), McpStdioCommand.tokenize("   "))
    }

    @Test
    fun resolveNpxMapsToBuiltInRuntime() {
        val r = McpStdioCommand.resolve("npx -y @modelcontextprotocol/server-filesystem /sdcard", context)
        assertTrue("应为 Ok: $r", r is McpStdioCommand.Result.Ok)
        val argv = (r as McpStdioCommand.Result.Ok).argv
        assertTrue("argv[0] 应为内置 node: ${argv[0]}", argv[0].endsWith("libmuse_node.so"))
        assertTrue("argv[1] 应为 npx-cli.js: ${argv[1]}", argv[1].endsWith("npx-cli.js"))
        assertEquals(
            listOf("-y", "@modelcontextprotocol/server-filesystem", "/sdcard"),
            argv.drop(2),
        )
    }

    @Test
    fun resolveNpmMapsToCli() {
        val r = McpStdioCommand.resolve("npm install foo", context)
        assertTrue(r is McpStdioCommand.Result.Ok)
        val argv = (r as McpStdioCommand.Result.Ok).argv
        assertTrue("argv[0] 应为内置 node: ${argv[0]}", argv[0].endsWith("libmuse_node.so"))
        assertTrue("argv[1] 应为 npm-cli.js: ${argv[1]}", argv[1].endsWith("npm-cli.js"))
    }

    @Test
    fun resolveNodeKeepsScriptArg() {
        val r = McpStdioCommand.resolve("node /tmp/x.js --flag", context)
        assertTrue(r is McpStdioCommand.Result.Ok)
        val argv = (r as McpStdioCommand.Result.Ok).argv
        assertEquals(3, argv.size)
        assertEquals("/tmp/x.js", argv[1])
        assertEquals("--flag", argv[2])
    }

    @Test
    fun resolveForGuestUsesRootfsNodeAndNpm() {
        val npx = McpStdioCommand.resolveForGuest("npx -y some-pkg", context)
        assertTrue("应为 Ok: $npx", npx is McpStdioCommand.Result.Ok)
        assertEquals(
            listOf("/usr/local/bin/node", "/usr/local/lib/node_modules/npm/bin/npx-cli.js", "-y", "some-pkg"),
            (npx as McpStdioCommand.Result.Ok).argv,
        )
        val npm = McpStdioCommand.resolveForGuest("npm install foo", context)
        assertEquals(
            listOf("/usr/local/bin/node", "/usr/local/lib/node_modules/npm/bin/npm-cli.js", "install", "foo"),
            (npm as McpStdioCommand.Result.Ok).argv,
        )
    }

    @Test
    fun guestMapsOnlyArgumentsInsideTheMountedFilesDirectory() {
        val root = context.filesDir.absolutePath
        val resolved = McpStdioCommand.resolveForGuest(
            McpStdioCommand.join("npx", listOf("-y", "pkg", "$root/mcp work", "$root-other", "/tmp")),
            context,
        )
        require(resolved is McpStdioCommand.Result.Ok)
        assertEquals(listOf("/muse-files/mcp work", "$root-other", "/tmp"), resolved.argv.takeLast(3))
    }

    @Test
    fun resolveForGuestRejectsPathsOutsideFilesDir() {
        val r = McpStdioCommand.resolveForGuest("/data/local/tmp/x.js", context)
        assertTrue("只能放行 filesDir 内路径: $r", r is McpStdioCommand.Result.Error)
    }

    @Test
    fun rejectUnsupportedCommand() {
        val r = McpStdioCommand.resolve("rm -rf /", context)
        assertTrue("应拒绝: $r", r is McpStdioCommand.Result.Error)
    }

    @Test
    fun rejectEmptyCommand() {
        val r = McpStdioCommand.resolve("   ", context)
        assertTrue(r is McpStdioCommand.Result.Error)
    }

    @Test
    fun rejectAbsolutePathOutsideRuntime() {
        val r = McpStdioCommand.resolve("/system/bin/sh -c echo", context)
        assertTrue("应拒绝系统路径: $r", r is McpStdioCommand.Result.Error)
    }

    @Test
    fun tokenizeGroupsSingleQuotesAndKeepsBackslashesLiteral() {
        assertEquals(
            listOf("node", "/tmp/my dir/x.js", "--flag"),
            McpStdioCommand.tokenize("node '/tmp/my dir/x.js' --flag"),
        )
        assertEquals(
            listOf("node", "C:\\Program Files\\app\\x.js"),
            McpStdioCommand.tokenize("node 'C:\\Program Files\\app\\x.js'"),
        )
        assertEquals(
            listOf("node", "C:\\Users\\me\\x.js", "it's"),
            McpStdioCommand.tokenize("node C:\\Users\\me\\x.js \"it's\""),
        )
        assertEquals(
            listOf("node", "a\\nb"),
            McpStdioCommand.tokenize("node \"a\\nb\""),
        )
    }

    @Test
    fun tokenizePreservesEmptyArguments() {
        assertEquals(listOf("node", "", "", "x"), McpStdioCommand.tokenize("node \"\" '' x"))
        assertEquals(listOf("node", ""), McpStdioCommand.tokenize("node \"\""))
    }

    @Test
    fun parseReportsUnterminatedQuotesAndTrailingEscape() {
        assertEquals(
            McpStdioCommand.Parsed.Invalid(McpStdioCommand.ParseError.UNTERMINATED_DOUBLE_QUOTE),
            McpStdioCommand.parse("node \"abc"),
        )
        assertEquals(
            McpStdioCommand.Parsed.Invalid(McpStdioCommand.ParseError.UNTERMINATED_SINGLE_QUOTE),
            McpStdioCommand.parse("node 'abc"),
        )
        assertEquals(
            McpStdioCommand.Parsed.Invalid(McpStdioCommand.ParseError.TRAILING_ESCAPE),
            McpStdioCommand.parse("node \"abc\\"),
        )
        assertEquals(
            McpStdioCommand.ParseError.TRAILING_ESCAPE,
            McpStdioCommand.syntaxError("node \"abc\\"),
        )
        assertEquals(
            McpStdioCommand.ParseError.EMPTY,
            McpStdioCommand.syntaxError("'' --flag"),
        )
    }

    @Test
    fun resolveSurfacesSyntaxErrors() {
        val double = McpStdioCommand.resolve("npx -y \"some pkg", context)
        assertEquals(McpStdioCommand.Result.Error(McpStdioCommand.ParseError.UNTERMINATED_DOUBLE_QUOTE.message), double)
        val single = McpStdioCommand.resolve("npx -y 'some pkg", context)
        assertEquals(McpStdioCommand.Result.Error(McpStdioCommand.ParseError.UNTERMINATED_SINGLE_QUOTE.message), single)
        val trailing = McpStdioCommand.resolve("npx -y \"pkg\\", context)
        assertEquals(McpStdioCommand.Result.Error(McpStdioCommand.ParseError.TRAILING_ESCAPE.message), trailing)
        val emptyHead = McpStdioCommand.resolve("\"\" --flag", context)
        assertEquals(McpStdioCommand.Result.Error(McpStdioCommand.ParseError.EMPTY.message), emptyHead)
        val guestSingle = McpStdioCommand.resolveForGuest("npx -y 'some pkg", context)
        assertEquals(McpStdioCommand.Result.Error(McpStdioCommand.ParseError.UNTERMINATED_SINGLE_QUOTE.message), guestSingle)
        val guestTrailing = McpStdioCommand.resolveForGuest("npx -y \"pkg\\", context)
        assertEquals(McpStdioCommand.Result.Error(McpStdioCommand.ParseError.TRAILING_ESCAPE.message), guestTrailing)
    }

    @Test
    fun joinTokenizeRoundTripsSpacesQuotesBackslashesAndEmptyArgs() {
        val argSets = listOf(
            listOf("-y", "some package", "arg"),
            listOf("", "plain", "two words"),
            listOf("it's", "a'b c", "\"quoted\""),
            listOf("C:\\Program Files\\mcp server", "C:\\Users\\me\\data"),
            listOf("a\\\"b", "trail\\", "sp ace\\"),
            listOf("line1\nline2", "tab\there"),
        )
        for (args in argSets) {
            val line = McpStdioCommand.join("npx", args)
            assertEquals("往返失败: $line", listOf("npx") + args, McpStdioCommand.tokenize(line))
            assertEquals("参数展示往返失败: $line", args, McpStdioCommand.tokenize(McpStdioCommand.formatArgs(args)))
            assertNull("语法不应报错: $line", McpStdioCommand.syntaxError(line))
        }
    }

    @Test
    fun resolveKeepsWindowsStyleAndSingleQuotedArguments() {
        val r = McpStdioCommand.resolve("node 'C:\\Program Files\\x.js' \"it's\"", context)
        assertTrue("应为 Ok: $r", r is McpStdioCommand.Result.Ok)
        val argv = (r as McpStdioCommand.Result.Ok).argv
        assertEquals(listOf("C:\\Program Files\\x.js", "it's"), argv.drop(1))
    }
}
