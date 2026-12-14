package io.zer0.muse.runtime

import android.content.Context
import android.util.Log
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * P0-7-3 的**前置探针**：先量清"加了 `--permission` 的 Node 在这台设备上还起不起得来"，
 * 再决定要不要把它接进插件路径。
 *
 * 为什么不直接接上去然后跑测试：Node 的权限模型会拒绝**所有**路径读取，
 * 包括它自己启动时可能要读的东西（icu 数据、snapshot 附带文件）。
 * 如果盲目加旗标，症状会是"插件全部启动失败"，而且报错信息在子进程里，很难归因。
 *
 * 这个探针只做观测、不改产品代码：三种组合各跑一次，把结果原样打进 logcat。
 */
@RunWith(AndroidJUnit4::class)
class NodePermissionFlagsProbeTest {

    private data class Probe(val label: String, val args: List<String>)

    @Test
    fun probeNodePermissionFlags() = runBlockingUnit {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val external = RuntimeBridge.isReady(context)
        if (!external) MuseRuntime.ensureData(context).getOrThrow()
        val nodeDir = if (external) "/usr/local/bin" else requireNotNull(MuseRuntime.nodeBinary(context).parent)
        val work = File(context.filesDir, "probe-permissions-" + java.util.UUID.randomUUID()).apply { check(mkdir()) }
        val target = File.createTempFile("permission-target", ".txt", context.filesDir)
        try {
            probe(context, work, target, nodeDir, external)
        } finally {
            target.delete()
            work.deleteRecursively()
        }
    }

    private suspend fun probe(context: Context, work: File, target: File, nodeDir: String, external: Boolean) {
        fun guest(file: File) = if (external) RuntimeBridge.toGuestPath(context, file.absolutePath) else file.absolutePath
        File(work, "sibling.txt").writeText("fixture")
        val script = File(work, "probe.js").apply {
            writeText(
                """
                const fs = require('fs');
                let denied = 'ALLOWED';
                try {
                  fs.readFileSync(process.argv[2]);
                } catch (e) { denied = String(e.code || e.message).toUpperCase(); }
                let selfRead = 'OK';
                try { selfRead = fs.readFileSync(process.argv[1]).length > 0 ? 'OK' : 'EMPTY'; }
                catch (e) { selfRead = String(e.code || e.message); }
                let sibling;
                try { sibling = fs.readFileSync(require('path').join(__dirname, 'sibling.txt'), 'utf8'); }
                catch (e) { sibling = String(e.code || e.message); }
                let net = 'PRESENT';
                try { net = typeof fetch; } catch (e) { net = 'THROW'; }
                process.stdout.write(JSON.stringify({ denied: denied, selfRead: selfRead, sibling: sibling, fetchType: net }) + '\n');
                """.trimIndent(),
            )
        }

        val probes = listOf(
            Probe("无旗标基线", listOf(script.absolutePath, target.absolutePath)),
            Probe(
                "--permission + 放行脚本目录",
                listOf("--permission", "--allow-fs-read=${guest(work)}", script.absolutePath, target.absolutePath),
            ),
            Probe(
                "--permission + 只放行 node 二进制目录",
                listOf("--permission", "--allow-fs-read=$nodeDir", script.absolutePath, target.absolutePath),
            ),
        )

        val results = probes.map { probe ->
            val output = MuseRuntime.execNode(context, probe.args, timeoutMs = 20_000, workdir = work)
            Log.i(TAG, "[${probe.label}] exit=${output.exitCode} stdout=${output.stdout.take(300)} stderr=${output.stderr.take(300)}")
            output
        }
        val baseline = results[0]
        assertTrue("基线未成功读取测试文件", baseline.exitCode == 0 && baseline.stdout.contains("\"denied\":\"ALLOWED\""))
        val restricted = results[1]
        assertTrue("脚本应能读取自己的目录", restricted.exitCode == 0 && restricted.stdout.contains("\"selfRead\":\"OK\""))
        assertTrue("只读授权不应扩到脚本目录之外", restricted.stdout.contains("\"denied\":\"ERR_ACCESS_DENIED\""))
        assertTrue("放行工作目录后应能读取目录内的文件", restricted.stdout.contains("\"sibling\":\"fixture\""))
        // Node can grant the entry point itself. A sibling is a separate read and
        // must still be denied if only the runtime directory was granted.
        val runtimeOnly = results[2]
        if (runtimeOnly.exitCode == 0) {
            assertTrue("只放行 Node 目录时不能读取脚本同级文件", runtimeOnly.stdout.contains("\"sibling\":\"ERR_ACCESS_DENIED\""))
            assertTrue("只放行 Node 目录时不能读取外部文件", runtimeOnly.stdout.contains("\"denied\":\"ERR_ACCESS_DENIED\""))
        } else {
            assertTrue("入口被拒应返回权限错误", runtimeOnly.stderr.contains("ERR_ACCESS_DENIED"))
        }
    }

    private fun runBlockingUnit(block: suspend () -> Unit) = kotlinx.coroutines.runBlocking { block() }

    private companion object {
        const val TAG = "NodeProbe"
    }
}
