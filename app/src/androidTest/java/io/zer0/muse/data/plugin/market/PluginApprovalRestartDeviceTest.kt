package io.zer0.muse.data.plugin.market

import android.content.Context
import android.os.Process
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.zer0.ai.core.Model
import io.zer0.ai.core.ProviderConfig
import io.zer0.ai.core.ProviderType
import io.zer0.common.AppJson
import io.zer0.common.Hashing
import io.zer0.muse.R
import io.zer0.muse.chat.PendingToolCallStore
import io.zer0.muse.data.SettingsRepository
import io.zer0.muse.data.plugin.PluginManager
import io.zer0.muse.data.plugin.PluginManifest
import io.zer0.muse.data.plugin.PluginPackageLoader
import io.zer0.muse.data.plugin.PluginSecurityGate
import io.zer0.muse.data.plugin.PluginSignature
import io.zer0.muse.data.session.SessionRepository
import io.zer0.muse.tools.PluginMarketToolsRegistrar
import io.zer0.muse.tools.ToolRegistry
import io.zer0.muse.tools.script.ToolDeclaration
import io.zer0.muse.ui.chat.ChatScreen
import io.zer0.muse.ui.chat.ChatViewModel
import io.zer0.muse.ui.chat.Feedback80LoopbackModel
import io.zer0.muse.ui.theme.MuseTheme
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.koin.core.context.GlobalContext
import org.koin.core.context.loadKoinModules
import org.koin.dsl.module
import java.io.File
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.Signature
import java.security.spec.ECGenParameterSpec
import java.util.Base64
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

@RunWith(AndroidJUnit4::class)
class PluginApprovalRestartDeviceTest {
    @get:Rule
    val compose = createComposeRule()

    private val context: Context get() = ApplicationProvider.getApplicationContext()
    private val koin get() = GlobalContext.get()
    private val root get(): File {
        val fixture = InstrumentationRegistry.getArguments().getString("pluginApprovalRestartFixture")
        val suffix = fixture?.let { "-${UUID.fromString(it)}" }.orEmpty()
        return File(context.filesDir, "plugin-approval-restart$suffix")
    }
    private val manager get() = koin.get<PluginManager>()
    private val settings get() = koin.get<PluginMarketSettings>()
    private val approveLabel get() = context.getString(R.string.muse_plugins_install_trust_publisher_action)

    @Test
    fun openApprovalAndWaitForProcessStop() {
        requirePhase("prepare")
        assertTrue(root.isDirectory || root.mkdirs())
        val ready = File(root, "ready-pid")
        check(!ready.exists() || ready.delete())
        val publisher = newKeyPair()
        val catalogKey = newKeyPair()
        val stable = signedArtifact("approval-stable", STABLE_ID, "Fixture stable", "original", publisher)
        val old = signedArtifact("approval-old", DRIFT_ID, "Fixture old", "original", publisher)
        val replacement = signedArtifact("approval-replaced", DRIFT_ID, "Fixture replaced", "replacement", publisher)
        val now = System.currentTimeMillis()
        val first = PluginCatalog(
            "approval-restart-$now",
            sequence = 1,
            generatedAtEpochMs = now,
            expiresAtEpochMs = now + 600_000,
            entries = listOf(stable, old),
        )
        writeCatalog(ORIGINAL_CATALOG, first, catalogKey)
        writeCatalog(REPLACED_CATALOG, first.copy(sequence = 2, entries = listOf(stable, replacement)), catalogKey)
        val gateway = runBlocking {
            settings.saveCatalogRootKey(ROOT_KEY_ID, Base64.getEncoder().encodeToString(catalogKey.public.encoded)).getOrThrow()
            settings.saveCatalogUrl(FIXTURE_URL)
            val sessions = koin.get<SessionRepository>()
            val originalChat = sessions.createSession()
            val driftChat = sessions.createSession()
            File(root, "sessions").writeText("$originalChat\n$driftChat")
            koin.get<SettingsRepository>().saveViewedSessionId(originalChat)
            PendingToolCallStore.init(context)
            seed(originalChat, STABLE_ID)
            seed(driftChat, DRIFT_ID)
            assertTrue(PendingToolCallStore.bindPluginApproval(originalChat, STABLE_ID, stable))
            assertTrue(PendingToolCallStore.bindPluginApproval(driftChat, DRIFT_ID, old))
            fixtureGateway(ORIGINAL_CATALOG)
        }
        assertEquals(0, gateway.installAttempts.get())

        val vm = showChat(sessionIds().first())
        openSavedApproval()
        waitForStableApproval(vm, gateway)
        assertTrue(manager.list().none { it.id == STABLE_ID || it.id == DRIFT_ID })
        assertEquals(0, gateway.installAttempts.get())
        ready.writeText(Process.myPid().toString())
        assertTrue("ADB must stop the process while the approval is visible", CountDownLatch(1).await(90, TimeUnit.SECONDS))
    }

    @Test
    fun restartRestoresApprovalRejectsReplacedBytesAndInstallsOnlyOnce() {
        requirePhase("verify")
        val ready = File(root, "ready-pid")
        check(ready.isFile) { "The prepare phase did not reach the approval card for this fixture" }
        val priorPid = ready.readText().toInt()
        assertNotEquals(priorPid, Process.myPid())
        val (originalChat, driftChat) = sessionIds()
        val settings = koin.get<SettingsRepository>()
        val providerId = UUID.randomUUID().toString()
        val model = Model("approval-restart-fixture", providerId = providerId)
        Feedback80LoopbackModel { Feedback80LoopbackModel.Response.unexpected }.use { server ->
            runBlocking {
                settings.upsertProvider(
                    ProviderConfig(
                        id = providerId,
                        displayName = "Approval restart fixture",
                        type = ProviderType.OPENAI,
                        baseUrl = server.baseUrl,
                        apiKey = "fixture",
                        models = listOf(model),
                    ),
                )
                listOf(originalChat, driftChat).forEach { sessionId ->
                    settings.saveSessionProviderOverride(sessionId, providerId)
                    settings.saveSessionModelOverride(sessionId, model.id)
                }
            }
            try {
                verifyRestart(priorPid, originalChat, driftChat)
            } finally {
                runBlocking {
                    listOf(originalChat, driftChat).forEach { sessionId ->
                        settings.saveSessionProviderOverride(sessionId, null)
                        settings.saveSessionModelOverride(sessionId, null)
                    }
                    settings.deleteProvider(providerId)
                }
            }
        }
    }

    private fun verifyRestart(priorPid: Int, originalChat: String, driftChat: String) {
        val gateway = runBlocking {
            PendingToolCallStore.init(context)
            val checkpoint = PendingToolCallStore.getForChat(originalChat).single()
            assertEquals(PendingToolCallStore.APPROVAL_PENDING, checkpoint.executionState)
            val entries = readCatalog(ORIGINAL_CATALOG).payload.entries
            assertEquals(entries.single { it.id == STABLE_ID }, checkpoint.pluginEntry)
            val drift = PendingToolCallStore.getForChat(driftChat).single()
            assertEquals(PendingToolCallStore.APPROVAL_PENDING, drift.executionState)
            assertEquals(entries.single { it.id == DRIFT_ID }, drift.pluginEntry)
            fixtureGateway(REPLACED_CATALOG)
        }
        val vm = showChat(originalChat)
        openSavedApproval()
        waitForStableApproval(vm, gateway)
        assertEquals(0, gateway.installAttempts.get())
        val action = checkNotNull(compose.onNodeWithText(approveLabel).fetchSemanticsNode().config[SemanticsActions.OnClick].action)
        compose.runOnIdle {
            action()
            action()
        }
        compose.waitUntil(20_000) { gateway.successfulInstalls.get() > 0 }
        assertEquals(1, gateway.installAttempts.get())
        assertEquals(1, gateway.successfulInstalls.get())
        assertEquals(listOf("1.0.0"), manager.list().filter { it.id == STABLE_ID }.map { it.version })

        compose.waitUntil(20_000) {
            runBlocking {
                PendingToolCallStore.getForChat(originalChat).singleOrNull()?.executionState == PendingToolCallStore.COMPLETED
            } && vm.snapshot.pendingToolApprovals.isEmpty()
        }
        compose.runOnIdle { vm.switchSession(driftChat) }
        compose.waitUntil(20_000) {
            val state = vm.state.value
            state.currentSessionId == driftChat && state.pendingToolCallCount > 0 && !state.isSwitchingSession
        }
        openSavedApproval()
        compose.waitUntil(20_000) { gateway.discarded.get()?.id == DRIFT_ID }
        compose.waitUntil(20_000) {
            runBlocking {
                val result = PendingToolCallStore.getForChat(driftChat).singleOrNull()
                result?.executionState == PendingToolCallStore.COMPLETED &&
                    result.result == context.getString(R.string.chat_tool_resume_approval_stopped)
            }
        }
        compose.waitForIdle()
        assertTrue(vm.state.value.pendingToolApprovals.none { it.toolCallId == DRIFT_ID })
        compose.onNodeWithText(approveLabel).assertDoesNotExist()
        compose.onNodeWithText(context.getString(R.string.muse_plugins_install_confirm_action)).assertDoesNotExist()
        assertEquals(1, gateway.installAttempts.get())
        assertEquals(1, gateway.successfulInstalls.get())
        assertTrue(manager.list().none { it.id == DRIFT_ID })
        val old = readCatalog(ORIGINAL_CATALOG).payload.entries.single { it.id == DRIFT_ID }
        val discarded = checkNotNull(gateway.discarded.get())
        assertEquals(old.version, discarded.version)
        assertNotEquals(old.artifactSha256, discarded.artifactSha256)
        File(root, "result").writeText(
            "priorPid=$priorPid\nnewPid=${Process.myPid()}\n" +
                "restoredApproval=true\napprovalCallbacks=2\ninstallAttempts=${gateway.installAttempts.get()}\n" +
                "successfulInstalls=${gateway.successfulInstalls.get()}\n" +
                "replacementVersion=${discarded.version}\noldSha256=${old.artifactSha256}\n" +
                "replacementSha256=${discarded.artifactSha256}\nreplacementApprovalRejected=true\nreplacementInstalls=0\n",
        )
    }

    private fun requirePhase(expected: String) {
        assumeTrue(
            "This test needs the host to stop and restart the application between phases",
            InstrumentationRegistry.getArguments().getString("pluginApprovalRestartPhase") == expected,
        )
    }

    private fun showChat(sessionId: String): ChatViewModel {
        val vm = compose.runOnIdle { koin.get<ChatViewModel>() }
        compose.setContent {
            MuseTheme {
                ChatScreen(onOpenProviderSettings = {}, onOpenPromptTemplateManager = {}, viewModel = vm)
            }
        }
        compose.runOnIdle { vm.switchSession(sessionId) }
        compose.waitUntil(20_000) {
            val state = vm.state.value
            state.currentSessionId == sessionId && state.pendingToolCallCount > 0 && !state.isSwitchingSession
        }
        return vm
    }

    private fun openSavedApproval() {
        val label = context.getString(R.string.ux89_reply_confirm_install)
        waitForText(label)
        compose.onNodeWithText(label).assertIsDisplayed().assertIsEnabled().performClick()
    }

    private fun waitForStableApproval(vm: ChatViewModel, gateway: ApprovalFixtureGateway) {
        compose.waitUntil(20_000) {
            gateway.prepareFailure.get()?.let { throw AssertionError("Could not prepare signed fixture", it) }
            vm.snapshot.pendingToolApprovals.singleOrNull()?.toolCallId == STABLE_ID
        }
        val preview = checkNotNull(vm.snapshot.pendingToolApprovals.single().pluginInstallPreview)
        val original = readCatalog(ORIGINAL_CATALOG).payload.entries.single { it.id == STABLE_ID }
        assertEquals(original.manifestSha256, preview.catalogSha256)
        assertNotEquals(original.manifestSha256, preview.contentSha256)
        assertTrue(preview.requiresPublisherTrust)
        waitForText(approveLabel)
        compose.onNodeWithText(approveLabel).assertIsDisplayed().assertIsEnabled()
    }

    private fun waitForText(label: String) {
        compose.waitUntil(20_000) { compose.onAllNodesWithText(label).fetchSemanticsNodes().isNotEmpty() }
    }

    private fun sessionIds(): List<String> = File(root, "sessions").readLines()

    private suspend fun seed(chatId: String, pluginId: String) {
        PendingToolCallStore.save(
            PendingToolCallStore.PendingToolCall(
                chatId,
                pluginId,
                PluginMarketToolsRegistrar.TOOL_MARKET_INSTALL,
                """{"plugin_id":"$pluginId"}""",
                System.currentTimeMillis(),
                PendingToolCallStore.APPROVAL_PENDING,
            ),
        )
    }

    private suspend fun fixtureGateway(catalogName: String): ApprovalFixtureGateway {
        val roots = PluginMarketTrustRoots(settings).apply { reload() }
        val client = PluginCatalogClient(transport = { _, _ -> CatalogHttpResponse(200, File(root, catalogName).readBytes()) })
        val repository = PluginCatalogRepository(client, File(root, "catalog"), roots::current)
        assertTrue(repository.refresh(FIXTURE_URL) is CatalogRefreshResult.Updated)
        val service = PluginMarketToolService(context, manager, settings, roots, repository)
        val gateway = ApprovalFixtureGateway(service, repository, roots)
        loadKoinModules(module { single<PluginMarketToolGateway> { gateway } })
        koin.get<PluginMarketToolsRegistrar>()
        PluginMarketToolsRegistrar(koin.get<ToolRegistry>(), gateway)
        return gateway
    }

    private inner class ApprovalFixtureGateway(
        private val service: PluginMarketToolService,
        private val catalogRepository: PluginCatalogRepository,
        private val roots: PluginMarketTrustRoots,
    ) : PluginMarketToolGateway by service {
        val prepareFailure = AtomicReference<Throwable>()
        val installAttempts = AtomicInteger()
        val successfulInstalls = AtomicInteger()
        val discarded = AtomicReference<PluginCatalogEntry>()

        override suspend fun prepareInstall(entryId: String): Result<PluginInstallPlan> = runCatching {
            val catalog = checkNotNull(catalogRepository.loadCache().signedCatalog)
            val entry = catalog.payload.installableEntries.single { it.id == entryId }
            val source = File(root, entry.artifactUrl.substringAfterLast('/'))
            val staging = File(context.cacheDir, "plugin_market_staging").apply { mkdirs() }
            val folder = java.nio.file.Files.createTempDirectory(staging.toPath(), "install-").toFile()
            val staged = source.copyTo(File(folder, PluginDownloadClient.stagedFileName(entry)))
            val review = manager.reviewFromFile(staged).getOrThrow()
            check(review.allowed && review.signature.isCryptographicallyValid)
            val coordinator = PluginInstallCoordinator(roots.current(), catalogRepository::lastAcceptedSequence)
            val result = coordinator.preparePlan(
                catalog,
                entryId,
                staged,
                Hashing.sha256Hex(staged.readBytes()),
                PluginInstallCoordinator.PluginPackageReview(review.preview, review.preview.contentSha256),
                installedBaseline = manager.captureMarketInstallBaseline(entryId),
            )
            when (result) {
                is InstallPlanResult.Ready -> result.plan
                is InstallPlanResult.Rejected -> error(result.reason)
            }
        }.onFailure { prepareFailure.set(it) }

        override suspend fun installApproved(plan: PluginInstallPlan): Result<String> {
            installAttempts.incrementAndGet()
            return service.installApproved(plan).onSuccess { successfulInstalls.incrementAndGet() }
        }

        override fun discardInstall(plan: PluginInstallPlan) {
            discarded.set(plan.entry)
            service.discardInstall(plan)
        }
    }

    private fun signedArtifact(stem: String, id: String, name: String, marker: String, pair: KeyPair): PluginCatalogEntry {
        val envelope = PluginSignature("approval.fixture", Base64.getEncoder().encodeToString(pair.public.encoded), "")
        val entryCode = "function echo() { return '$marker'; }"
        val manifest = PluginManifest(
            id = id,
            name = name,
            version = "1.0.0",
            tools = listOf(ToolDeclaration("echo", "Echo test marker", "{}", "[]", "echo")),
            signature = envelope,
        )
        val pack = PluginPackageLoader.LoadedPluginPackage(manifest, entryCode)
        val signed = manifest.copy(signature = envelope.copy(signature = sign(PluginSecurityGate.signaturePayload(pack), pair)))
        val artifact = File(root, "$stem.muse-plugin")
        ZipOutputStream(artifact.outputStream()).use { zip ->
            zip.putNextEntry(ZipEntry("manifest.json"))
            zip.write(AppJson.encodeToString(PluginManifest.serializer(), signed).encodeToByteArray())
            zip.closeEntry()
            zip.putNextEntry(ZipEntry("main.js"))
            zip.write(entryCode.encodeToByteArray())
            zip.closeEntry()
        }
        val preview = runBlocking { manager.reviewFromFile(artifact).getOrThrow().preview }
        return PluginCatalogEntry(
            id = id, version = signed.version, name = name, publisherId = preview.publisherId,
            publisherKeyFingerprint = preview.publisherKeyFingerprint, artifactUrl = "https://approval.example.invalid/${artifact.name}",
            artifactBytes = artifact.length(),
            artifactSha256 = Hashing.sha256Hex(
                artifact.readBytes(),
            ),
            manifestSha256 = preview.catalogSha256,
            capabilities = preview.capabilities, permissions = preview.permissions,
        )
    }

    private fun newKeyPair(): KeyPair = KeyPairGenerator.getInstance("EC").apply {
        initialize(ECGenParameterSpec("secp256r1"))
    }.generateKeyPair()

    private fun sign(payload: ByteArray, pair: KeyPair): String = Base64.getEncoder().encodeToString(
        Signature.getInstance(PluginSecurityGate.SIGNATURE_ALGORITHM).apply {
            initSign(pair.private)
            update(payload)
        }.sign(),
    )

    private fun writeCatalog(name: String, payload: PluginCatalog, pair: KeyPair) {
        val catalog = SignedPluginCatalog(payload, ROOT_KEY_ID, sign(PluginCatalogVerifier.canonicalPayload(payload), pair))
        File(root, name).writeText(AppJson.encodeToString(SignedPluginCatalog.serializer(), catalog))
    }

    private fun readCatalog(name: String): SignedPluginCatalog =
        AppJson.decodeFromString(SignedPluginCatalog.serializer(), File(root, name).readText())

    private companion object {
        const val FIXTURE_URL = "https://approval.example.invalid/catalog.json"
        const val ROOT_KEY_ID = "approval-device-fixture"
        const val ORIGINAL_CATALOG = "original.json"
        const val REPLACED_CATALOG = "replaced.json"
        const val STABLE_ID = "device-approval-stable"
        const val DRIFT_ID = "device-approval-drift"
    }
}
