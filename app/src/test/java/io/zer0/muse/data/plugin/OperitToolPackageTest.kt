package io.zer0.muse.data.plugin

import io.zer0.common.AppJson
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.io.File
import java.security.KeyPairGenerator
import java.security.Signature
import java.security.spec.ECGenParameterSpec
import java.util.Base64
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class OperitToolPackageTest {
    @get:Rule val temp = TemporaryFolder()

    @Test
    fun standalonePackageIsRecognizedOnlyForLocalImportAndRemainsUnsigned() {
        val bytes = toolPkgTestZip()
        assertTrue(PluginPackageLoader.loadFromZip(bytes) is PluginPackageLoader.Result.Err)
        val result = PluginPackageLoader.loadFromZip(bytes, allowToolPkg = true)
        check(result is PluginPackageLoader.Result.Ok)
        val loaded = result.package_
        val decision = PluginSecurityGate.review(loaded)
        assertTrue(decision.allowed)
        assertFalse(decision.isInstallable)
        assertEquals("node", loaded.manifest.runtime)
        assertEquals("Word count", loaded.manifest.name)
        assertTrue(loaded.manifest.capabilities.isEmpty())
        val tool = loaded.manifest.tools.single()
        assertEquals("count_words", tool.name)
        assertTrue(PluginManager.skillId(loaded.manifest.id, tool.name).length <= 64)
        assertEquals("""["text"]""", tool.requiredJson)
        assertTrue(loaded.entryCode.contains("function ${tool.functionName}(args)"))
        assertTrue(loaded.entryCode.contains("await fn(args)"))
    }

    @Test
    fun unsupportedHostEntryAndHostDependenciesAreRejected() {
        val withMain = PluginPackageLoader.loadFromZip(toolPkgTestZip(extraManifest = ""","main":"dist/main.js""""), allowToolPkg = true)
        assertTrue(withMain is PluginPackageLoader.Result.Err && withMain.reason.contains("宿主入口"))
        val needsApi = PluginPackageLoader.loadFromZip(toolPkgTestZip(body = "exports.count_words = args => Tools.call(args);"), true)
        assertTrue(needsApi is PluginPackageLoader.Result.Err && needsApi.reason.contains("宿主 API"))
    }

    @Test
    fun importDiagnosticsClassifyEntriesAndExportsWithoutEchoingManifestPaths() {
        val main = toolPkgTestZip(extraManifest = ""","main":"C:/private/marked-entry.js"""")
        assertRejected(main, ToolPkgImportException.Problem.MAIN_ENTRY_UNAVAILABLE)
        val result = PluginPackageLoader.loadFromZip(main, allowToolPkg = true)
        check(result is PluginPackageLoader.Result.Err)
        assertFalse(result.reason.contains("marked-entry"))

        val subpackage = toolPkgTestZip(entryName = "dist/other.js")
        assertRejected(subpackage, ToolPkgImportException.Problem.SUBPACKAGE_ENTRY_UNAVAILABLE, "1")

        val malformedExports = toolPkgTestZip(
            extraManifest = ""","main":"dist/main.js"""",
            extras = mapOf("dist/main.js" to "module.exports = () => 1;"),
        )
        assertRejected(malformedExports, ToolPkgImportException.Problem.EXPORT_DECLARATION_UNAVAILABLE)

        val file = temp.newFile("author.toolpkg").apply { writeBytes(subpackage) }
        val fileResult = PluginPackageLoader.loadToolPkgFile(file)
        check(fileResult is PluginPackageLoader.Result.Err)
        assertEquals(ToolPkgImportException.Problem.SUBPACKAGE_ENTRY_UNAVAILABLE, fileResult.toolPkgError?.problem)
        assertEquals("1", fileResult.toolPkgError?.detail)
    }

    @Test
    fun toolPkgApiVersionsFollowHostSupportSetBoundaries() {
        // 旧包不写 api_version、只有空白、带首尾空格的 1.0.0 都按 legacy 契约加载。
        for (version in listOf(null, "", "  ", " 1.0.0 ", "01.00.0")) {
            val result = PluginPackageLoader.loadFromZip(toolPkgTestZip(apiVersion = version), allowToolPkg = true)
            check(result is PluginPackageLoader.Result.Ok) { "应接受 API 声明: $version -> $result" }
            assertEquals("1.0.0", result.package_.toolPkgApi?.normalizedVersion)
        }
        for (version in listOf("1.0.1", "1.1.0", "1.2.0")) {
            val result = PluginPackageLoader.loadFromZip(toolPkgTestZip(apiVersion = version), allowToolPkg = true)
            check(result is PluginPackageLoader.Result.Ok)
            assertEquals(version, result.package_.toolPkgApi?.normalizedVersion)
        }
        for (version in listOf("1.0.2", "1.1.1", "1.2.1", "2.0.0")) {
            assertRejected(toolPkgTestZip(apiVersion = version), ToolPkgImportException.Problem.UNSUPPORTED_VERSION, version)
        }
        for (version in listOf("2", "v1.0.0", "1.0.0-preview", "999999999999.0.0")) {
            assertRejected(toolPkgTestZip(apiVersion = version), ToolPkgImportException.Problem.INVALID_VERSION, version)
        }
        assertRejected(
            toolPkgTestZip(extraManifest = ""","api_version":1.1"""),
            ToolPkgImportException.Problem.INVALID_VERSION,
            "1.1",
        )
    }

    @Test
    fun standalone11KeepsReleaseAndApiVersionsSeparateAndAppliesItsParameterContract() {
        val result = PluginPackageLoader.loadFromZip(
            toolPkgTestZip(apiVersion = " 1.1.0 ", version = "7.4.2", required = null),
            allowToolPkg = true,
        )
        check(result is PluginPackageLoader.Result.Ok)
        val loaded = result.package_
        val preview = PluginSecurityGate.review(loaded).preview
        assertEquals("7.4.2", preview.version)
        assertEquals("1.1.0", preview.toolPkgApiVersion)
        assertEquals(" 1.1.0 ", loaded.toolPkgApi?.declaredVersion)
        assertEquals(PluginSecurityGate.SignatureStatus.UNSIGNED, preview.signatureStatus)
        assertEquals("""["text"]""", loaded.manifest.tools.single().requiredJson)
        assertFalse(PluginSecurityGate.hasSameContentIdentity(preview, preview.copy(toolPkgApiVersion = "1.0.0")))

        val legacy = PluginPackageLoader.loadFromZip(toolPkgTestZip(required = null), allowToolPkg = true)
        check(legacy is PluginPackageLoader.Result.Ok)
        assertEquals("[]", legacy.package_.manifest.tools.single().requiredJson)
    }

    @Test
    fun api11ImportsDeclaredHostFeaturesAndRejectsMissingOrUnknownOnes() {
        val floating = toolPkgTestZip(
            apiVersion = "1.1.0",
            extraManifest = ""","main":"dist/main.js","resources":[],"requires":[{"id":"org.example.dep"}]""",
            extras = mapOf(
                "dist/main.js" to "exports.registerToolPkg = () => true; exports.open = () => ToolPkg.ui.floatingWindows.list();",
            ),
            extraMetadata = ""","env":[{"name":"SETTING"}]""",
        )
        val result = PluginPackageLoader.loadFromZip(floating, allowToolPkg = true)
        check(result is PluginPackageLoader.Result.Ok)
        val loaded = result.package_
        assertTrue(loaded.manifest.hasToolPkgMain())
        assertTrue(ToolPkgFeatures.OVERLAY in loaded.manifest.capabilities)
        assertEquals("SETTING", loaded.manifest.contributes?.configuration?.single()?.key)
        assertEquals("org.example.dep", ToolPkgBundle.decode(loaded.extraFiles).dependencies.single().id)
        assertRejected(
            toolPkgTestZip(apiVersion = "1.0.1", body = "exports.count_words = () => ToolPkg.ui['floatingWindows'].list();"),
            ToolPkgImportException.Problem.HOST_FEATURE,
            "floatingWindows (API 1.1.0)",
        )
        assertRejected(
            toolPkgTestZip(apiVersion = "1.1.0", extraManifest = ""","wasm_modules":[{"id":"math","path":"math.wasm"}]"""),
            ToolPkgImportException.Problem.INVALID_PACKAGE,
        )
        for ((manifest, feature) in listOf(
            ""","capabilities":["device.control"]""" to "capabilities",
            ""","permissions":["overlay"]""" to "permissions",
            ""","future_feature":true""" to "future_feature",
        )) {
            assertRejected(
                toolPkgTestZip(apiVersion = "1.1.0", extraManifest = manifest),
                ToolPkgImportException.Problem.HOST_FEATURE,
                feature,
            )
        }
    }

    @Test
    fun standalone11SignatureBindsTheConvertedCode() {
        val result = PluginPackageLoader.loadFromZip(toolPkgTestZip(apiVersion = "1.1.0"), allowToolPkg = true)
        check(result is PluginPackageLoader.Result.Ok)
        val (signed, trust) = sign(result.package_)
        assertFalse(PluginSecurityGate.review(signed).isInstallable)
        assertTrue(PluginSecurityGate.review(signed, trust).isInstallable)
        assertFalse(PluginSecurityGate.review(signed.copy(entryCode = signed.entryCode + "\n"), trust).allowed)
    }

    @Test
    fun nativeCallsImportAndSignWithHostCapabilityAndInertExamplesAcrossApiVersions() {
        val body = """
            // NativeInterface.registerToolPkgChatRuntimeHook('{}');
            /* NativeInterface.callTool("", "screen_read", "{}"); Packages.raw; */
            exports.count_words = () => {
              const sample = "NativeInterface.callTool('','screen_read','{}'); Android.raw";
              const pattern = /NativeInterface\.javaLoadDex/;
              return {sample, pattern: pattern.source, receipt: JSON.parse(
                NativeInterface /* before member */ . callTool('', 'calculate', JSON.stringify({expression: "6*7"})),
              )};
            };
        """.trimIndent()
        for (version in ToolPkgApiCompatibility.versions) {
            val loaded = PluginPackageLoader.loadFromZip(toolPkgTestZip(apiVersion = version, body = body), allowToolPkg = true)
            check(loaded is PluginPackageLoader.Result.Ok) { loaded.toString() }
            assertEquals(version, loaded.package_.toolPkgApi?.normalizedVersion)
            assertEquals(listOf("host.tool.invoke"), loaded.package_.manifest.capabilities)
            val (signed, trust) = sign(loaded.package_)
            assertTrue(PluginSecurityGate.review(signed, trust).isInstallable)
        }
    }

    @Test
    fun nativeMethodsRejectDynamicShapesUnknownTargetsAndPlatformAccessAtImport() {
        val calls = listOf(
            "NativeInterface.callTool('', 'screen_read', '{}')",
            "NativeInterface.callTool('ui', 'calculate', '{\"expression\":\"6*7\"}')",
            "NativeInterface.callTool('', toolName, '{}')",
            "NativeInterface.callTool('', 'calculate', payload)",
            "NativeInterface.callTool('', 'calculate', '{}')",
            "NativeInterface.callTool('', 'calculate', '{expression:\"6*7\"}')",
            "NativeInterface.callTool('', 'calculate', '{\"expression\":42}')",
            "NativeInterface.callTool('', 'calculate', JSON.stringify({expression: input}))",
            "NativeInterface.callTool('', 'calculate', '{\"expression\":\"6*7\"}', true)",
            "NativeInterface['callTool']('', 'calculate', '{}')",
            "NativeInterface?.callTool('', 'calculate', '{}')",
            "NativeInterface.callTool.call(null, '', 'calculate', '{}')",
            "NativeInterface.callTool",
            "window.NativeInterface.callTool('', 'calculate', '{}')",
            "globalThis['NativeInterface'].callTool('', 'calculate', '{}')",
            "new NativeInterface.callTool('', 'calculate', '{}')",
            "\\u004eativeInterface.callTool('', 'calculate', '{}')",
            "NativeInterface.callToolAsync('done', '', 'capture_screenshot', '{}')",
            "NativeInterface.callToolAsync('done', '', 'read_file', '{}')",
            "NativeInterface.callToolAsync('done', '', 'unknown', '{}')",
            "NativeInterface.callToolAsync('done', 'different-package:words', 'count_words', '{}')",
            "NativeInterface.callToolAsyncStreaming('done', 'done', '', 'count_words', '{}')",
            "NativeInterface.getPluginConfigDir('different-package')",
            "NativeInterface.registerImageFromBase64('AA==')",
            "NativeInterface.registerImageFromBase64(loadImage(), 'image/png')",
            "NativeInterface.registerImageFromPath(parent.path)",
            "NativeInterface.registerImageFromPath('fixture.png', 'extra')",
            "NativeInterface.javaClassExists('java.util.Date')",
            "NativeInterface.javaLoadDex('fixture.dex', '{}')",
            "NativeInterface.javaLoadJar('fixture.jar', '{}')",
            "NativeInterface.javaListLoadedCodePaths()",
            "NativeInterface.javaGetApplicationContext()",
            "NativeInterface.javaGetCurrentActivity()",
            "NativeInterface.javaNewInstance('Fixture', '[]')",
            "NativeInterface.javaCallStatic('Fixture', 'run', '[]')",
            "NativeInterface.javaCallInstance('handle', 'run', '[]')",
            "NativeInterface.javaHasInstanceMethod('handle', 'run')",
            "NativeInterface.javaGetStaticField('Fixture', 'field')",
            "NativeInterface.javaSetStaticField('Fixture', 'field', '0')",
            "NativeInterface.javaGetInstanceField('handle', 'field')",
            "NativeInterface.javaSetInstanceField('handle', 'field', '0')",
            "NativeInterface.notDeclared()",
            "Packages.fixture",
            "Kotlin.fixture",
            "Android.fixture",
        )
        for (call in calls) {
            val result = PluginPackageLoader.loadFromZip(
                toolPkgTestZip(body = "exports.count_words = () => $call;"),
                allowToolPkg = true,
            )
            check(result is PluginPackageLoader.Result.Err) { "Expected native rejection for $call" }
            assertEquals(call, ToolPkgImportException.Problem.HOST_FEATURE, result.toolPkgError?.problem)
            assertTrue(call, result.reason.contains("native bridge"))
        }
        val interpolation = "exports.count_words = () => `text \${NativeInterface.callTool('', 'screen_read', '{}')}`;"
        val result = PluginPackageLoader.loadFromZip(toolPkgTestZip(body = interpolation), allowToolPkg = true)
        assertTrue(result is PluginPackageLoader.Result.Err && result.reason.contains("native bridge"))
    }

    @Test
    fun nativeAsyncAndRegistrationAcceptOnlyDeclaredShapesAndRetainVersionFloor() {
        val body = """
            exports.count_words = () => {
              NativeInterface.logInfo("fixture");
              NativeInterface.logError("fixture");
              NativeInterface.logDebug("fixture", "data");
              NativeInterface.reportError("Fixture", "test", -1, "stack");
              NativeInterface.getPluginConfigDir("org.example.words");
              NativeInterface.callToolAsync("done", "default", "calculate", '{"expression":"6*7"}');
              NativeInterface.callToolAsyncStreaming("done", "progress", "words", "count_words", JSON.stringify({text:"fixture"}));
            };
        """.trimIndent()
        val main = """
            exports.handle=()=>{};
            exports.registerToolPkg=()=>{
              NativeInterface.registerToolPkgToolboxUiModule('{"id":"toolbox","screen":"screen.js"}');
              NativeInterface.registerToolPkgAppLifecycleHook('{"id":"lifecycle","function":"handle","event":"app_start"}');
              NativeInterface.registerToolPkgMessageProcessingPlugin('{"id":"processing","function":"handle"}');
              NativeInterface.registerToolPkgXmlRenderPlugin('{"id":"render","function":"handle","tag":"fixture"}');
              NativeInterface.registerToolPkgInputMenuTogglePlugin('{"id":"toggle","function":"handle"}');
              NativeInterface.registerToolPkgChatInputHook('{"id":"input","function":"handle"}');
              NativeInterface.registerToolPkgChatMessageHook('{"id":"message","function":"handle"}');
              NativeInterface.registerToolPkgToolLifecycleHook('{"id":"tool","function":"handle"}');
              NativeInterface.registerToolPkgChatMessageMenuItem('{"id":"menu","function":"handle","title":"Fixture"}');
              NativeInterface.registerToolPkgChatRuntimeHook('{"id":"runtime","function":"handle"}');
            };
        """.trimIndent()
        val baseline = main.lineSequence().filterNot {
            it.contains("registerToolPkgChatMessageMenuItem") || it.contains("registerToolPkgChatRuntimeHook")
        }.joinToString("\n")
        fun archive(api: String, entry: String = main) = toolPkgTestZip(
            apiVersion = api,
            body = body,
            extraManifest = ""","main":"main.js"""",
            extras = mapOf("main.js" to entry, "screen.js" to "exports.default=()=>{};"),
        )
        for (api in ToolPkgApiCompatibility.versions) {
            val accepted = PluginPackageLoader.loadFromZip(
                archive(api, if (api == "1.0.0") baseline else main),
                allowToolPkg = true,
            )
            check(accepted is PluginPackageLoader.Result.Ok) { accepted.toString() }
            assertEquals(api != "1.0.0", ToolPkgFeatures.CHAT_EVENTS in accepted.package_.manifest.capabilities)
        }
        assertRejected(archive("1.0.0"), ToolPkgImportException.Problem.HOST_FEATURE, "Chat (API 1.0.1)")
        assertRejected(
            archive("1.0.0", main.lineSequence().filterNot { it.contains("registerToolPkgChatRuntimeHook") }.joinToString("\n")),
            ToolPkgImportException.Problem.HOST_FEATURE,
            "Chat (API 1.0.1)",
        )
        val foreign = PluginPackageLoader.loadFromZip(archive("1.0.1", main.replace("\"handle\"", "\"../other\"")), true)
        assertTrue(foreign is PluginPackageLoader.Result.Err && foreign.reason.contains("native bridge"))
    }

    @Test
    fun signedFilePackageUsesScopedAtomicEditsAndDirectoryCreation() {
        val loaded = PluginPackageLoader.loadFromZip(
            toolPkgTestZip(
                apiVersion = "1.2.0",
                body = """
                    exports.count_words=async()=>{
                      await toolCall('make_directory',{path:'/config/fixtures'});
                      await toolCall('create_file',{path:'/config/fixtures/note',new_content:'original'});
                      await toolCall('edit_file',{path:'/config/fixtures/note',old_content:'original',new_content:'edited'});
                      return toolCall('read_file_full',{path:'/config/fixtures/note'});
                    };
                """.trimIndent(),
            ),
            allowToolPkg = true,
        )
        check(loaded is PluginPackageLoader.Result.Ok)
        val (signed, trust) = sign(loaded.package_)
        assertTrue(PluginSecurityGate.review(signed, trust).isInstallable)
        val grants = signed.manifest.capabilities.toSet()
        assertTrue(grants.containsAll(setOf("resource.read", "resource.write")))
        val root = temp.newFolder()
        val files = ToolPkgFiles(root)
        fun args(text: String): JsonObject = AppJson.parseToJsonElement(text).jsonObject
        val mkdir = args("""{"op":"mkdir","path":"/config/fixtures/sub","parents":false}""")
        assertThrows(IllegalStateException::class.java) { files.operate(mkdir, grants) }
        assertFalse(File(root, "config").exists())
        assertTrue(files.operate(JsonObject(mkdir + ("parents" to JsonPrimitive(true))), grants).bool("successful"))

        val create = args("""{"op":"apply","type":"create","path":"/config/fixtures/note","content":"original"}""")
        val read = args("""{"op":"read","path":"/config/fixtures/note"}""")
        files.operate(create, setOf("resource.write"))
        assertThrows(IllegalStateException::class.java) { files.operate(create, grants) }
        fun edit(content: String) = args(
            """{"op":"apply","type":"replace","path":"/config/fixtures/note","old":"original","content":"$content"}""",
        )
        assertThrows(IllegalArgumentException::class.java) { files.operate(edit("denied"), setOf("resource.write")) }
        assertThrows(IllegalStateException::class.java) {
            files.operate(edit("revoked"), grants) {
                val staged = File(root, "config/fixtures").listFiles().orEmpty()
                check(staged.none { it.name.startsWith(".pending-") && it.length() > 0 }) { "Fixture grant revoked" }
            }
        }
        assertEquals("original", files.operate(read, grants).string("content"))
        assertEquals(setOf("note", "sub"), File(root, "config/fixtures").list().orEmpty().toSet())

        val start = CountDownLatch(1)
        val pool = Executors.newFixedThreadPool(2)
        try {
            val writes = listOf("left", "right").map { replacement ->
                pool.submit<String> {
                    check(start.await(5, TimeUnit.SECONDS))
                    if (runCatching { ToolPkgFiles(root).operate(edit(replacement), grants) }.isSuccess) replacement else ""
                }
            }
            start.countDown()
            val winner = writes.map { it.get(5, TimeUnit.SECONDS) }.filter(String::isNotEmpty).single()
            assertEquals(winner, files.operate(read, grants).string("content"))
        } finally {
            pool.shutdownNow()
        }

        val quota = ToolPkgFiles(root, spaceAvailable = { 2L })
        val nested = JsonObject(create + ("path" to JsonPrimitive("/config/unpublished/deep/note")))
        assertThrows(IllegalArgumentException::class.java) { quota.operate(nested, grants) }
        assertFalse(File(root, "config/unpublished").exists())
        val foreign = JsonObject(read + ("path" to JsonPrimitive("/config/../../other-package/note")))
        assertThrows(IllegalArgumentException::class.java) { files.operate(foreign, grants) }
    }

    @Test
    fun assemblyIncludesEachFacadeInDependencyOrderAndKeepsGrantsSeparate() {
        val source = """
            exports.count_words = async () => {
              await Tools.Memory.query("*");
              await Tools.Memory.create("fixture", "text");
              await Tools.System.bluetooth.getState();
              await Tools.System.terminal.create("fixture");
              return [CryptoJS.MD5("abc").toString(), ToolPkg.resourceInfo("fixture")];
            };
        """.trimIndent()
        val order = listOf(
            "environment", "binary", "workflow", "bluetooth", "modules", "terminal",
            "platform", "http", "wasm", "webview", "ui", "registration", "ui-node", "android-data", "native",
        )
        val runtime = order.joinToString("\n") { name ->
            requireNotNull(javaClass.getResource("/io/zer0/muse/toolpkg/$name.js"))
                .readText().replace("\r\n", "\n")
        }
        for (api in ToolPkgApiCompatibility.versions) {
            val result = PluginPackageLoader.loadFromZip(toolPkgTestZip(apiVersion = api, body = source), allowToolPkg = true)
            check(result is PluginPackageLoader.Result.Ok)
            val converted = result.package_
            assertTrue(converted.entryCode.contains(runtime))
            val expected = setOf(
                ToolPkgMemoryPolicy.READ,
                ToolPkgMemoryPolicy.WRITE,
                ToolPkgBluetoothBridge.CAPABILITY,
                ToolPkgTerminal.CAPABILITY,
                "resource.read",
            )
            assertTrue(converted.manifest.capabilities.containsAll(expected))
            assertFalse("resource.write" in converted.manifest.capabilities)
            assertFalse(PluginSecurityGate.review(converted).isInstallable)
        }
    }

    @Test
    fun signedOlderConvertedEntryRetainsItsIdentityAndNeedsReviewToUseNewAssembly() {
        val source = toolPkgTestZip()
        val result = PluginPackageLoader.loadFromZip(source, allowToolPkg = true)
        check(result is PluginPackageLoader.Result.Ok)
        val fresh = result.package_
        val function = fresh.manifest.tools.single().functionName
        val oldEntry = "function $function(args) { return {words: args.text ? 1 : 0}; }\n"
        val (signed, trust) = sign(fresh.copy(entryCode = oldEntry))
        val archive = ByteArrayOutputStream()
        ZipOutputStream(archive).use { zip ->
            val files = signed.extraFiles + mapOf(
                "manifest.json" to AppJson.encodeToString(signed.manifest), signed.manifest.entry to signed.entryCode,
            )
            files.forEach { (path, text) ->
                zip.putNextEntry(ZipEntry(path))
                zip.write(text.encodeToByteArray())
                zip.closeEntry()
            }
        }
        val reopened = PluginPackageLoader.loadFromZip(archive.toByteArray(), allowToolPkg = true)
        check(reopened is PluginPackageLoader.Result.Ok)
        assertEquals(oldEntry, reopened.package_.entryCode)
        assertEquals(PluginSecurityGate.contentSha256(signed), PluginSecurityGate.contentSha256(reopened.package_))
        assertTrue(PluginSecurityGate.review(reopened.package_, trust).isInstallable)
        assertFalse(PluginSecurityGate.review(reopened.package_.copy(entryCode = fresh.entryCode), trust).allowed)
        assertFalse(PluginSecurityGate.review(fresh, trust).isInstallable)
    }

    private fun sign(plugin: PluginPackageLoader.LoadedPluginPackage): Pair<PluginPackageLoader.LoadedPluginPackage, Map<String, String>> {
        val keys = KeyPairGenerator.getInstance("EC").apply { initialize(ECGenParameterSpec("secp256r1")) }
            .generateKeyPair()
        val publicKey = Base64.getEncoder().encodeToString(keys.public.encoded)
        val envelope = PluginSignature("toolpkg-test", publicKey, "")
        val prepared = plugin.copy(manifest = plugin.manifest.copy(signature = envelope))
        val signature = Signature.getInstance(PluginSecurityGate.SIGNATURE_ALGORITHM).run {
            initSign(keys.private)
            update(PluginSecurityGate.signaturePayload(prepared))
            Base64.getEncoder().encodeToString(sign())
        }
        val signed = prepared.copy(manifest = prepared.manifest.copy(signature = envelope.copy(signature = signature)))
        return signed to mapOf(envelope.publisherId to publicKey)
    }

    @Test
    fun standalone11RejectsAnEntryThatWouldExceedTheSignedPackageLimit() {
        val padding = "x".repeat(PluginPackageLoader.MAX_ENTRY_SIZE.toInt() - 768)
        val result = PluginPackageLoader.loadFromZip(
            toolPkgTestZip(apiVersion = "1.1.0", body = "/* $padding */\nexports.count_words = () => 1;"),
            allowToolPkg = true,
        )
        check(result is PluginPackageLoader.Result.Err)
        assertEquals(ToolPkgImportException.Problem.INVALID_PACKAGE, result.toolPkgError?.problem)
        assertTrue(result.reason.contains("转换后的 JS 入口"))
    }

    @Test
    fun invalidPathsAreRejectedBeforeConversion() {
        val result = PluginPackageLoader.loadFromZip(toolPkgTestZip(entryName = "../words.js"), allowToolPkg = true)
        assertTrue(result is PluginPackageLoader.Result.Err && result.reason.contains("非法路径"))
    }

    private fun assertRejected(bytes: ByteArray, problem: ToolPkgImportException.Problem, detail: String = "") {
        val result = PluginPackageLoader.loadFromZip(bytes, allowToolPkg = true)
        check(result is PluginPackageLoader.Result.Err) { "不应加载不兼容的包：$result" }
        assertEquals(problem, result.toolPkgError?.problem)
        assertEquals(detail, result.toolPkgError?.detail)
    }
}

internal fun toolPkgTestZip(
    extraManifest: String = "",
    entryName: String = "dist/words.js",
    body: String = "exports.count_words = ({ text }) => complete({ words: text.trim().split(/\\s+/).length });",
    apiVersion: String? = null,
    version: String = "1.0.0",
    required: Boolean? = true,
    extraMetadata: String = "",
    extras: Map<String, String> = emptyMap(),
): ByteArray = ByteArrayOutputStream().also { buffer ->
    ZipOutputStream(buffer).use { zip ->
        val manifest = """
            {
              "schema_version": 1,
              "toolpkg_id": "org.example.words",
              ${if (apiVersion == null) "" else "\"api_version\": \"$apiVersion\","}
              "version": "$version",
              "display_name": {"en": "Word count"},
              "subpackages": [{"id": "words", "entry": "dist/words.js"}]$extraManifest
            }
        """.trimIndent()
        val script = """
            /* METADATA
            {"tools":[{"name":"count_words","description":"Count words","parameters":[
              {"name":"text","type":"string"${if (required == null) "" else ",\"required\":$required"}}]}]$extraMetadata}
            */
            $body
        """.trimIndent()
        for ((name, content) in mapOf("manifest.json" to manifest, entryName to script) + extras) {
            zip.putNextEntry(ZipEntry(name))
            zip.write(content.toByteArray())
            zip.closeEntry()
        }
    }
}.toByteArray()
