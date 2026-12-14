package io.zer0.muse.ui.settings

import android.app.Application
import io.zer0.ai.core.Model
import io.zer0.ai.core.ProviderConfig
import io.zer0.ai.core.ProviderOAuthBinding
import io.zer0.ai.core.ProviderSpecificConfig
import io.zer0.muse.R
import io.zer0.muse.data.SettingsRepository
import io.zer0.muse.data.provider.ProviderConnectionProbe
import io.zer0.muse.data.routing.ModelCallHealthStore
import io.zer0.muse.data.routing.ModelCallRole
import io.zer0.muse.data.routing.UtilityModelBinding
import io.zer0.muse.data.routing.UtilityModelHealth
import io.zer0.muse.ui.qrcode.QrCodeGenerator
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = Application::class)
class ProviderRecoveryTest {
    private val config = ProviderConfig(
        "fixture",
        "Fixture",
        baseUrl = "https://example.invalid/v1",
        apiKey = "one",
        models = listOf(Model("shared", name = "First", providerId = "fixture")),
    )

    @Test
    fun legacyQrCannotCopyDeviceAuthorizationOrMakeAnImplicitDefault() {
        val legacy = config.copy(
            hiddenFromSettings = true,
            builtIn = true,
            oauthBinding = ProviderOAuthBinding("old-reference", "old-target"),
            specific = ProviderSpecificConfig.OpenAI(customHeaders = mapOf("X-Test" to "private")),
        )
        val encoded = QrCodeGenerator.encodeProvider(legacy)
        val imported = requireNotNull(QrCodeGenerator.parseProviderQr(encoded)).asQrImport()
        assertNotEquals(config.id, imported.id)
        assertFalse(imported.hiddenFromSettings || imported.allowImplicitChatSelection || imported.builtIn)
        assertNull(imported.oauthBinding)
        assertEquals("", imported.apiKey)
        assertEquals(imported.id, imported.models.single().providerId)
        assertEquals(ProviderSpecificConfig.OpenAI(), imported.specific)
        assertEquals("one", config.asQrImport().apiKey)
        assertEquals("", config.forConfigurationShare().apiKey)
    }

    @Test
    fun balanceUsesExactlyOneKeyAndRequiresTheEntirePath() = runBlocking {
        for (pool in listOf("one", "one,two", "one\ntwo", "one\r\ntwo", "one, ")) {
            val request = balanceRequest(config.copy(apiKey = pool, balanceApiPath = "/balance"))
            assertEquals("/v1/balance", request.url.encodedPath)
            assertTrue(request.header("Authorization") in setOf("Bearer one", "Bearer two"))
        }
        val payload = """{"data":[{"value":9,"empty":null}]}"""
        assertEquals("9", extractJsonPath("9", "$"))
        assertEquals("9", extractJsonPath(payload, "$.data.0.value"))
        assertNull(extractJsonPath(payload, "$.data.0.value.more"))
        assertNull(extractJsonPath(payload, "data.0.empty"))
        assertNull(extractJsonPath(payload, "data..0.value"))
    }

    @Test
    fun sameIdNeverBorrowsAnotherProviderLabelOrUnavailableChoice() {
        val second = config.copy(id = "second", models = listOf(Model("shared", name = "Second", providerId = "second")))
        val choices = routingChoices(listOf(config.copy(enabled = false), second, config.copy(id = "missing", apiKey = "")))
        assertEquals(listOf("second"), choices.map { it.id })
        assertEquals("Second", routingLabel(choices, UtilityModelBinding("second", "shared")))
        assertNull(routingLabel(choices, UtilityModelBinding("fixture", "shared")))
        assertTrue(routingChoices(listOf(config.copy(hiddenModelIds = setOf("shared")))).isEmpty())
        assertTrue(routingChoices(listOf(config.copy(enabled = false))).isEmpty())
    }

    @Test
    fun skippedAndObsoleteChecksNeverRecordAResult() = runBlocking {
        val store = ModelCallHealthStore
        val revision = store.revision(config.id)
        val probe = ProviderConnectionProbe { error("No request expected") }
        for (skipped in listOf(config.copy(enabled = false), config.copy(apiKey = ""))) {
            assertEquals(ProviderTestStatus.Skipped, runProviderListCheck(skipped, revision, probe) { it.name })
        }
        UtilityModelHealth.recordFailure(config.id, "shared", java.io.IOException("HTTP 401 synthetic private details"))
        val failure = requireNotNull(UtilityModelHealth.lastFor(config.id, "shared"))
        assertFalse(failure.message.contains("private"))
        store.clearForProvider(config.id)
        assertNull(UtilityModelHealth.lastFor(config.id, "shared"))
        assertFalse(
            store.recordIfCurrent(config.id, revision) {
                store.recordSuccess(config.id, "shared", ModelCallRole.PROVIDER_TEST)
            },
        )
        assertNull(store.providerTestSummary(config.id))
        assertEquals(ProviderTestStatus.Skipped, runProviderListCheck(config, revision, probe) { it.name })
    }

    @Test
    fun invalidCacheDurationAndStorageFailuresAreActionable() {
        assertEquals("5m", providerCacheTtl(""))
        assertEquals("5m", providerCacheTtl(" 5m "))
        assertEquals("1h", providerCacheTtl("1h"))
        assertNull(providerCacheTtl("24h"))
        assertEquals(
            R.string.provider_storage_unreadable,
            providerWriteError(
                SettingsRepository.UnreadableProvidersException(),
                R.string.provider_delete_failed,
            ),
        )
        assertEquals(R.string.provider_delete_failed, providerWriteError(null, R.string.provider_delete_failed))
    }
}
