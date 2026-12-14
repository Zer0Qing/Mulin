package io.zer0.muse.runtime

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.zer0.common.AppJson
import io.zer0.muse.data.SettingsRepository
import io.zer0.muse.tools.NodeScriptTool
import io.zer0.muse.tools.PythonScriptTool
import io.zer0.muse.tools.RuntimeSelfCheckTool
import io.zer0.muse.tools.ToolOutcome
import io.zer0.muse.tools.ToolRegistry
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.koin.core.context.GlobalContext
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * 运行时安装的端到端验证（跑在真机/模拟器上）。
 *
 * 覆盖的是最容易出问题、又最难靠单测覆盖的那一段：
 * 联网下载真实包 → 校验 sha256 → 解 tar.gz（含符号链接）→ proot 里跑 `node -v` 自检 → 写指针。
 *
 * 需要网络。慢网下可能超过几分钟，所以不放进常规单测集，只做手工/CI 验证。
 */
@RunWith(AndroidJUnit4::class)
class RuntimeInstallInstrumentedTest {

    @Test
    fun installsRuntimeAndRunsNode() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val store = RuntimeStore(context)
        val id = RuntimeId.UBUNTU_NODE

        val manifest = RuntimeManifestSource(context, remoteBaseUrl = "http://127.0.0.1:1").load(id)
        assertNotNull("当前 ABI 没有可用的运行时清单", manifest)

        // 从干净状态开始，避免「上次装过」把问题盖住
        store.uninstall(id)
        val tools = GlobalContext.get().get<ToolRegistry>()
        val uninstalled = tools.execute(RuntimeSelfCheckTool.NAME, emptyMap()).content
        assertTrue(uninstalled, uninstalled.contains("当前 Ubuntu 环境：尚未安装"))
        assertTrue(uninstalled, uninstalled.contains("尚未安装 Ubuntu 运行环境"))

        // 先单独把包下下来，确认字节对得上 —— 解压报错时容易误判成解析器问题
        // 若测试前已把包推进 filesDir（离线验证），直接用本地包，跳过下载。
        val prePushed = java.io.File(context.filesDir, "test-runtime.tar.gz")
        val archive = java.io.File(store.rootDir(), "probe-${manifest!!.revision}.tar.gz")
        if (prePushed.isFile && prePushed.length() > 0) {
            prePushed.copyTo(archive, overwrite = true)
        } else {
            val dl = io.zer0.muse.runtime.RuntimeDownloader().download(manifest, archive)
            assertTrue("下载失败：${dl.exceptionOrNull()?.message}", dl.isSuccess)
        }
        val head = ByteArray(2)
        archive.inputStream().use { it.read(head) }
        val headHex = head.joinToString(" ") { (it.toInt() and 0xff).toString(16).padStart(2, '0') }
        assertTrue("包头部不是 gzip（期望 1f 8b），实际 $headHex，size=${archive.length()}", head[0] == 0x1f.toByte() && head[1] == 0x8b.toByte())

        // 再往下验一层：gzip 解开后必须是 tar 头（首字符 '.'，对应成员 './'）
        val tarHead = ByteArray(2)
        java.util.zip.GZIPInputStream(archive.inputStream()).use { it.read(tarHead) }
        assertTrue(
            "tar 头部异常（期望 '.'），实际 ${tarHead.joinToString(" ") { (it.toInt() and 0xff).toString(16) }}",
            tarHead[0] == '.'.code.toByte(),
        )

        val installer = RuntimeInstaller(context, store)
        val result = installer.installFromArchive(id, manifest, archive)
        assertTrue("安装失败：${result.exceptionOrNull()?.message}", result.isSuccess)
        val state = store.state(id)
        assertTrue("安装后状态应为 Ready，实际 $state", state is RuntimeState.Ready)

        // 自检必须真的能跑起来；这一步过了，说明 proot + rootfs + node 都通了
        val version = ProotRuntime(context, store).selfCheck(id)
        assertNotNull("node -v 没跑出结果", version)
        assertTrue("版本号不合预期：$version", version!!.startsWith("v"))

        val installed = tools.execute(RuntimeSelfCheckTool.NAME, emptyMap()).content
        assertTrue(installed, installed.contains("${manifest.revision} 已启用"))
        assertTrue(installed, installed.contains("Node.js 和 npm 已通过"))
        val nodeHome = JsonPrimitive(RuntimeBridge.toGuestPath(context, MuseRuntime.homeDir(context).absolutePath))
        assertScriptResult(
            tools.execute(
                NodeScriptTool.TOOL_NAME,
                mapOf(
                    "target" to "local",
                    "code" to "console.log('node-fixture'); " +
                        "Promise.resolve(typeof module === 'object' && process.cwd() === $nodeHome ? 6 * 7 : 0)",
                ),
            ),
            "[log] node-fixture",
        )
        val python = tools.execute(
            PythonScriptTool.TOOL_NAME,
            mapOf("target" to "local", "code" to "print('python-fixture')\nresult = 6 * 7"),
        )
        if (manifest.upstream["python"].isNullOrBlank()) {
            assertTrue(installed, installed.contains("Python 3 入口缺失或链接无效"))
            assertFalse(installed, installed.contains("标准库检查："))
            assertTrue(python.content, python.isError)
            assertTrue(python.content, python.content.contains("Python 3 入口缺失或链接无效"))
            assertFalse(python.content, RuntimeMissing.isRuntimeMissingPayload(python.content))
        } else {
            assertTrue(installed, installed.contains("ssl、sqlite3、zlib、json 已通过"))
            assertScriptResult(python, "python-fixture")
        }

        val privateManifest = File(context.filesDir, "test-python-runtime.json")
        if (privateManifest.isFile) {
            val candidate = checkNotNull(RuntimeManifest.parse(privateManifest.readText()))
            require(candidate.abi == manifest.abi && !candidate.upstream["python"].isNullOrBlank())
            val candidateArchive = File(context.filesDir, "test-python-runtime.tar.gz")
            val installedCandidate = installer.installFromArchive(id, candidate, candidateArchive)
            assertTrue("私测包安装失败：${installedCandidate.exceptionOrNull()?.message}", installedCandidate.isSuccess)
            val report = tools.execute(RuntimeSelfCheckTool.NAME, emptyMap()).content
            assertTrue(report, report.contains("${candidate.revision} 已启用"))
            assertTrue(report, report.contains("Node.js 和 npm 已通过"))
            assertTrue(report, report.contains("ssl、sqlite3、zlib、json 已通过"))
            assertScriptResult(
                tools.execute(PythonScriptTool.TOOL_NAME, mapOf("target" to "local", "code" to "print('python-fixture')\nresult = 6 * 7")),
                "python-fixture",
            )
        }
    }

    @Test
    fun confirmedUpdateKeepsOldProcessesAndDataAndCanRollBack() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val oldManifestFile = File(context.filesDir, "test-r2-update.json")
        val oldArchive = File(context.filesDir, "test-r2-update.tar.gz")
        val newManifestFile = File(context.filesDir, "test-python-runtime.json")
        val newArchive = File(context.filesDir, "test-python-runtime.tar.gz")
        assumeTrue(listOf(oldManifestFile, oldArchive, newManifestFile, newArchive).all(File::isFile))
        val oldManifest = checkNotNull(RuntimeManifest.parse(oldManifestFile.readText()))
        val newManifest = checkNotNull(RuntimeManifest.parse(newManifestFile.readText()))
        val id = RuntimeId.UBUNTU_NODE
        val store = RuntimeStore(context)
        store.uninstall(id)
        val installer = RuntimeInstaller(context, store)
        installer.installFromArchive(id, oldManifest, oldArchive).getOrThrow()
        val old = checkNotNull(store.installedGeneration(id))
        store.publish(id, old.revision, oldManifest.installedBytes, old.directoryRevision, RuntimeInstallOrigin.OFFICIAL)
        val installed = checkNotNull(store.installedGeneration(id))
        val oldPointer = store.pointerFile(id).readText()
        val proot = ProotRuntime(context, store)
        val workspace = File(context.filesDir, "runtime-update-fixture").apply { mkdirs() }
        File(workspace, "dependency.cjs").writeText("module.exports = 42")
        val binds = listOf(NodeLauncher.bindFiles(context))
        val guestWorkspace = RuntimeBridge.toGuestPath(context, workspace.absolutePath)
        val checkData = "const fs = require('node:fs'); console.log(require('./dependency.cjs'), fs.readFileSync('/root/.npm/update-fixture','utf8'))"
        val seedCache = proot.exec(
            id,
            listOf(
                "/usr/local/bin/node",
                "-e",
                "const fs = require('node:fs'); fs.mkdirSync('/root/.npm', {recursive:true}); fs.writeFileSync('/root/.npm/update-fixture','cache')",
            ),
        )
        assertTrue(seedCache.stderr, seedCache.ok)
        val running = checkNotNull(
            proot.processBuilder(
                id,
                listOf("/usr/local/bin/node", "-e", "process.stdin.once('data', () => { $checkData; process.exit(0) })"),
                binds = binds,
                workdirGuest = guestWorkspace,
                terminateChildrenOnExit = true,
            ),
        ).start()
        try {
            val operationId = installer.queueUpdate(id, RuntimeUpdate(installed, newManifest), "fixture-update")
            val operation = checkNotNull(RuntimeInstallOperationStore(store.operationFile(id)).load())
            assertEquals(newManifest, operation.manifest)
            assertEquals(oldPointer, store.pointerFile(id).readText())
            assertTrue(running.isAlive)
            newArchive.copyTo(store.updateArchive(id, operationId))
            RuntimeManager(context, store, RuntimeInstaller(context, store)).resume(id, automatic = true).getOrThrow()
            assertEquals(newManifest.revision, store.currentRevision(id))
            assertTrue(PythonRuntime.isReady(context))
            val updated = proot.exec(id, listOf("/usr/local/bin/node", "-e", checkData), binds = binds, workdirGuest = guestWorkspace)
            assertTrue(updated.stderr, updated.ok)
            assertEquals("42 cache", updated.stdout.trim())
            running.outputStream.use { it.write(1) }
            assertTrue(running.waitFor(15, TimeUnit.SECONDS))
            assertEquals("42 cache", running.inputStream.bufferedReader().use { it.readText().trim() })
            RuntimeManager(context, store, installer).rollback(id).getOrThrow()
            assertEquals(oldManifest.revision, store.currentRevision(id))

            val rollbackPointer = store.pointerFile(id).readText()
            val invalid = newManifest.copy(revision = "r999", archive = oldManifest.archive)
            val rejectedOperation = installer.queueUpdate(id, RuntimeUpdate(installed, invalid), "fixture-bad-package")
            oldArchive.copyTo(store.updateArchive(id, rejectedOperation))
            val failure = RuntimeManager(context, store, RuntimeInstaller(context, store)).resume(id)
            assertTrue(failure.toString(), failure.exceptionOrNull()?.message?.contains("Python") == true)
            assertEquals(rollbackPointer, store.pointerFile(id).readText())
            val stillReady = proot.exec(id, listOf("/usr/local/bin/node", "-e", checkData), binds = binds, workdirGuest = guestWorkspace)
            assertTrue(stillReady.stderr, stillReady.ok)
            assertEquals("42 cache", stillReady.stdout.trim())
            GlobalContext.get().get<SettingsRepository>().saveOnboardingShown()
        } finally {
            if (running.isAlive) running.destroyForcibly()
        }
    }

    private fun assertScriptResult(outcome: ToolOutcome, log: String) {
        assertFalse(outcome.content, outcome.isError)
        val result = AppJson.parseToJsonElement(outcome.content).jsonObject
        assertEquals(JsonNull, result["error"])
        assertEquals("42", result["result"]?.jsonPrimitive?.content)
        assertTrue(outcome.content, result.getValue("logs").jsonArray.any { it.jsonPrimitive.content == log })
    }
}
