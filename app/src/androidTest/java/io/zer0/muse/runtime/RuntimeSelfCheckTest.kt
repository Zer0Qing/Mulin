package io.zer0.muse.runtime

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** 版本号形状：vX.Y.Z 或 X.Y.Z。只验证能输出版本，不绑定具体版本。 */
private val NODE_VERSION_SHAPE = Regex("""^v?\d+\.\d+\.\d+""")

/**
 * P0 打样自检：内置 Node 运行时全链路验证（模拟器 / 真机 connected 测试）。
 *
 * 覆盖链路：
 *  t1 本机安装的实际 Node 二进制存在
 *  t2 exec 成功（W^X 绕行验证） + node -v
 *  t3 JS 求值
 *  t4 动态库加载（zlib / crypto / ICU）
 *  t5 网络 + TLS（libssl / libcrypto / CA）
 *  t6 assets 数据解压（npm）
 *  t7 npm 执行
 *
 * 运行：
 *  ./gradlew :app:connectedDebugAndroidTest \
 *    -Pandroid.testInstrumentationRunnerArguments.class=io.zer0.muse.runtime.RuntimeSelfCheckTest
 */
@RunWith(AndroidJUnit4::class)
class RuntimeSelfCheckTest {

    private val ctx get() = InstrumentationRegistry.getInstrumentation().targetContext

    @Test
    fun t1_nodeBinaryExists() {
        if (RuntimeBridge.isReady(ctx)) {
            val result = runBlocking {
                MuseRuntime.execNode(ctx, listOf("-e", "console.log(require('fs').statSync(process.execPath).size)"))
            }
            assertTrue("Node 不可用或不完整: ${result.stderr}", result.exitCode == 0 && (result.stdout.trim().toLongOrNull() ?: 0L) > 10_000_000L)
            return
        }
        val node = MuseRuntime.nodeBinary(ctx)
        assertTrue("node 应存在于 nativeLibraryDir: ${node.absolutePath}", node.isFile)
        assertTrue("node 大小异常: ${node.length()}", node.length() > 10_000_000L)
    }

    @Test
    fun t2_nodeVersion() {
        runBlocking {
            val r = MuseRuntime.execNode(ctx, listOf("-v"), timeoutMs = 20_000)
            assertEquals("stderr=${r.stderr} timedOut=${r.timedOut}", 0, r.exitCode)
            assertTrue("输出异常: ${r.stdout}", NODE_VERSION_SHAPE.containsMatchIn(r.stdout.trim()))
        }
    }

    @Test
    fun t3_nodeEval() {
        runBlocking {
            val r = MuseRuntime.execNode(ctx, listOf("-e", "console.log(40+2)"), timeoutMs = 20_000)
            assertEquals("stderr=${r.stderr}", 0, r.exitCode)
            assertEquals("42", r.stdout.trim())
        }
    }

    @Test
    fun t4_nativeDeps() {
        runBlocking {
            val js = """
                const z = require('zlib');
                const c = require('crypto');
                const g = z.gzipSync(Buffer.from('muse'));
                const h = c.createHash('sha256').update('x').digest('hex');
                const n = new Intl.NumberFormat('en-US').format(1234567.89);
                console.log('deps-ok', g.length, h.length, n);
            """.trimIndent()
            val r = MuseRuntime.execNode(ctx, listOf("-e", js), timeoutMs = 30_000)
            assertEquals("stderr=${r.stderr}", 0, r.exitCode)
            assertTrue("输出异常: ${r.stdout}", r.stdout.contains("deps-ok"))
        }
    }

    @Test
    fun t5_networkTls() {
        runBlocking {
            val js = "fetch('https://registry.npmjs.org/-/ping')" +
                ".then(r=>{console.log('net-ok',r.status);process.exit(0)})" +
                ".catch(e=>{console.error('net-fail:'+e.message);process.exit(2)})"
            val r = MuseRuntime.execNode(ctx, listOf("-e", js), timeoutMs = 90_000)
            assertEquals("stdout=${r.stdout} stderr=${r.stderr}", 0, r.exitCode)
            assertTrue(r.stdout.contains("net-ok"))
        }
    }

    @Test
    fun t6_npmDataExtract() {
        runBlocking {
            val res = MuseRuntime.ensureData(ctx)
            assertTrue("解压失败: ${res.exceptionOrNull()?.message}", res.isSuccess)
            assertTrue("npm-cli.js 应存在", MuseRuntime.npmCli(ctx).isFile)
        }
    }

    @Test
    fun t7_npmVersion() {
        runBlocking {
            MuseRuntime.ensureData(ctx).getOrThrow()
            val r = MuseRuntime.execNode(
                ctx,
                listOf(MuseRuntime.npmCli(ctx).absolutePath, "-v"),
                timeoutMs = 120_000,
            )
            assertEquals("stderr=${r.stderr}", 0, r.exitCode)
            assertTrue("npm 版本输出异常: ${r.stdout}", NODE_VERSION_SHAPE.containsMatchIn(r.stdout.trim()))
        }
    }

    @Test
    fun t8_symlinkExec() {
        runBlocking {
            val bin = MuseRuntime.binDir(ctx).apply { mkdirs() }
            val link = java.io.File(bin, "node-fixture-" + java.util.UUID.randomUUID())
            val external = RuntimeBridge.isReady(ctx)
            val target = if (external) "/usr/local/bin/node" else MuseRuntime.nodeBinary(ctx).absolutePath
            android.system.Os.symlink(target, link.absolutePath)
            try {
                val output = runInNodeShell(link.absolutePath, "-v")
                assertTrue("输出异常: $output", NODE_VERSION_SHAPE.containsMatchIn(output))
            } finally {
                link.delete()
            }
        }
    }

    private suspend fun runInNodeShell(command: String, argument: String? = null): String {
        val args = listOfNotNull(command, argument)
        if (RuntimeBridge.isReady(ctx)) {
            val result = ProotRuntime(ctx, RuntimeStore(ctx)).exec(
                id = RuntimeId.UBUNTU_NODE,
                argv = listOf("/bin/sh", "-c", "exec \"\$@\"", "check") + args.map { RuntimeBridge.toGuestPath(ctx, it) },
                binds = listOf(NodeLauncher.bindFiles(ctx)),
                timeoutMs = 60_000,
            )
            assertTrue("stderr=${result.stderr} failure=${result.failureMessage}", result.ok)
            return result.stdout.trim()
        }
        val result = MuseRuntime.exec(ctx, listOf("/system/bin/sh", "-c", "exec \"\$@\"", "check") + args, timeoutMs = 60_000)
        assertEquals("stderr=${result.stderr}", 0, result.exitCode)
        return result.stdout.trim()
    }

    @Test
    fun t10_shimNameResolutionAndShebang() {
        runBlocking {
            // P1-B 冒烟：sh 内按名字调 node/npm（名称映射）+ shebang 脚本直接执行（npx .bin 场景）
            MuseRuntime.ensureData(ctx).getOrThrow()

            val nodeVersion = runInNodeShell("node", "-v")
            val npmVersion = runInNodeShell("npm", "-v")
            assertTrue("输出: $nodeVersion", NODE_VERSION_SHAPE.containsMatchIn(nodeVersion))
            assertTrue("输出: $npmVersion", NODE_VERSION_SHAPE.containsMatchIn(npmVersion))

            val script = java.io.File.createTempFile("hello-tool", ".js", MuseRuntime.binDir(ctx))
            try {
                script.writeText("#!/usr/bin/env node\nconsole.log('shebang-ok', 6*7);\n")
                check(script.setExecutable(true, true))
                val response = runInNodeShell(script.absolutePath)
                assertTrue("输出: $response", response.contains("shebang-ok 42"))
            } finally {
                script.delete()
            }
        }
    }
}
