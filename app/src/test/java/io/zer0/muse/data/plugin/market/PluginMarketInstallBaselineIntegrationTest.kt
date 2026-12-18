package io.zer0.muse.data.plugin.market

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import io.mockk.coEvery
import io.mockk.mockk
import io.zer0.common.AppJson
import io.zer0.muse.data.plugin.PluginManager
import io.zer0.muse.data.plugin.PluginManifest
import io.zer0.muse.data.plugin.PluginPackageLoader
import io.zer0.muse.data.plugin.PluginSecurityGate
import io.zer0.muse.data.plugin.PluginSignature
import io.zer0.muse.data.skill.SkillRepository
import io.zer0.muse.tools.script.ToolDeclaration
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.security.KeyPairGenerator
import java.security.Signature
import java.security.spec.ECGenParameterSpec
import java.util.Base64
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class PluginMarketInstallBaselineIntegrationTest {
    @get:Rule val temp = TemporaryFolder()

    private val context: Context get() = ApplicationProvider.getApplicationContext()
    private val skillRepository = mockk<SkillRepository>(relaxed = true).also {
        coEvery { it.getById(any()) } returns null
    }

    @Test
    fun twoConfirmationsOfTheSameArtifactCannotBothCommit() = runBlocking {
        val manager = PluginManager(context, skillRepository)
        val archive = signedArchive("1.0.0")
        val preview = manager.reviewFromFile(archive).getOrThrow().preview
        val baseline = manager.captureMarketInstallBaseline(PLUGIN_ID)
        val results = List(2) {
            async { manager.installConfirmedFromFile(archive, preview, true, baseline) }
        }.map { it.await() }
        assertEquals(1, results.count { it.isSuccess })
        assertEquals(1, results.count { it.exceptionOrNull() is PluginManager.MarketInstallBaselineChanged })
        assertEquals(preview.contentSha256, manager.findPlugin(PLUGIN_ID)?.contentSha256)
    }

    @Test
    fun failedUpdateKeepsTheOldInstallAndExplicitRollbackInvalidatesAnOlderMarketReview() = runBlocking {
        val manager = PluginManager(context, skillRepository)
        val original = signedArchive("1.0.0")
        val originalPreview = manager.reviewFromFile(original).getOrThrow().preview
        manager.installConfirmedFromFile(original, originalPreview, trustPublisher = true).getOrThrow()

        val update = signedArchive("2.0.0")
        val updatePreview = manager.reviewFromFile(update).getOrThrow().preview
        val failedBaseline = manager.captureMarketInstallBaseline(PLUGIN_ID)
        coEvery { skillRepository.upsert(any()) } throws IllegalStateException("test registration failure")
        assertFalse(manager.installConfirmedFromFile(update, updatePreview, false, failedBaseline).isSuccess)
        assertEquals(originalPreview.contentSha256, manager.loadVerifiedPlugin(PLUGIN_ID)?.contentIdentity)

        coEvery { skillRepository.upsert(any()) } returns Unit
        val freshBaseline = manager.captureMarketInstallBaseline(PLUGIN_ID)
        manager.installConfirmedFromFile(update, updatePreview, false, freshBaseline).getOrThrow()
        val staleBaseline = manager.captureMarketInstallBaseline(PLUGIN_ID)

        manager.rollbackTo(PLUGIN_ID, originalPreview.version).getOrThrow()
        val stale = manager.installConfirmedFromFile(update, updatePreview, false, staleBaseline)
        assertTrue(stale.exceptionOrNull() is PluginManager.MarketInstallBaselineChanged)
        assertEquals(originalPreview.contentSha256, manager.loadVerifiedPlugin(PLUGIN_ID)?.contentIdentity)
    }

    private val keys = KeyPairGenerator.getInstance("EC").apply {
        initialize(ECGenParameterSpec("secp256r1"))
    }.generateKeyPair()

    private fun signedArchive(version: String): File {
        val entryCode = "function hello() { return 'ok'; }"
        val publicKey = Base64.getEncoder().encodeToString(keys.public.encoded)
        val envelope = PluginSignature("market-fixture", publicKey, "")
        val manifest = PluginManifest(
            id = PLUGIN_ID,
            name = "Market fixture",
            version = version,
            tools = listOf(ToolDeclaration("hello", "Hello", "{}", "[]", "hello")),
            signature = envelope,
        )
        val signature = Signature.getInstance(PluginSecurityGate.SIGNATURE_ALGORITHM).apply {
            initSign(keys.private)
            update(PluginSecurityGate.signaturePayload(PluginPackageLoader.LoadedPluginPackage(manifest, entryCode)))
        }.sign()
        val signed = manifest.copy(signature = envelope.copy(signature = Base64.getEncoder().encodeToString(signature)))
        val file = temp.newFile("fixture-$version.muse-plugin")
        ZipOutputStream(file.outputStream()).use { zip ->
            mapOf(
                "manifest.json" to AppJson.encodeToString(PluginManifest.serializer(), signed),
                "main.js" to entryCode,
            ).forEach { (name, text) ->
                zip.putNextEntry(ZipEntry(name))
                zip.write(text.toByteArray())
                zip.closeEntry()
            }
        }
        return file
    }

    private companion object {
        const val PLUGIN_ID = "market-baseline-fixture"
    }
}
