package io.zer0.muse.ui.settings

import android.app.Application
import android.content.Context
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.toMutableStateList
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.test.core.app.ApplicationProvider
import io.zer0.ai.core.Model
import io.zer0.ai.core.ModelAbility
import io.zer0.ai.core.ModelEditField
import io.zer0.ai.core.ProviderConfig
import io.zer0.common.AppJson
import io.zer0.muse.R
import io.zer0.muse.ui.theme.MuseTheme
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.builtins.ListSerializer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = Application::class, qualifiers = "en-w390dp-h840dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ProviderBalanceAndHiddenModelsTest {
    @get:Rule val compose = createComposeRule()

    private val context: Context = ApplicationProvider.getApplicationContext()

    private val quotaPayload =
        """{"data":{"quota":1234567,"used":200000,"credit":10,"negative":-5,"flag":true,"name":"quota"}}"""

    @Test
    fun balancePathSupportsIndexesSubtractionAndPositiveDivisor() {
        assertEquals("2.47", formatBalanceValue("""{"data":{"quota":1234567}}""", "$.data.quota / 500000"))
        assertEquals("2.47", formatBalanceValue("""{"data":{"quota":"1234567"}}""", "data.quota/500000"))
        assertEquals("9.00", formatBalanceValue("""{"data":[{"value":9}]}""", "$.data[0].value"))
        assertEquals("9.00", formatBalanceValue("""{"data":[{"value":9}]}""", "$.data.0.value"))
        assertEquals("8.00", formatBalanceValue(quotaPayload, "$.data.credit - $.data.used / 100000"))
        assertEquals("3.00", formatBalanceValue("""{"a":10,"b":7}""", "$.a - $.b"))
        assertEquals("3.00", formatBalanceValue("""{"a":10,"b":7}""", "a - b"))
        assertEquals("9.00", formatBalanceValue("9", "$"))
        assertEquals("-5.00", formatBalanceValue(quotaPayload, "$.data.negative"))
    }

    @Test
    fun balancePathRejectsInvalidExpressionsInsteadOfShowingNumbers() {
        assertNull(formatBalanceValue("""{"data":{"quota":100}}""", "$.data.quota / 0"))
        assertNull(formatBalanceValue("""{"data":{"quota":100}}""", "$.data.quota / -2"))
        assertNull(formatBalanceValue("""{"data":{"quota":100}}""", "$.data.quota / abc"))
        assertNull(formatBalanceValue("""{"data":{"quota":"lots"}}""", "$.data.quota / 2"))
        assertNull(formatBalanceValue("""{"data":{"quota":"lots"}}""", "$.data.quota"))
        assertNull(formatBalanceValue("""{"data":{"quota":100}}""", "$.data.quota / "))
        assertNull(formatBalanceValue(quotaPayload, "$.data.flag"))
        assertNull(formatBalanceValue(quotaPayload, "$.data.missing - $.data.credit"))
        assertNull(formatBalanceValue(quotaPayload, "$.data.quota - $.data.missing"))
        assertNull(formatBalanceValue(quotaPayload, "$.data.credit - 1 - 2"))
        assertNull(formatBalanceValue(quotaPayload, "$.data.credit / 1e999999"))
        assertNull(formatBalanceValue("not json", "$.data"))
        assertNull(formatBalanceValue(quotaPayload, "  "))
        assertNull(formatBalanceValue(quotaPayload, "$.data[].quota"))
        assertNull(formatBalanceValue(quotaPayload, "$.data[-1].quota"))
        assertNull(formatBalanceValue("""{"data":{"a":1e400}}""", "$.data.a / 2"))
    }

    @Test
    fun legacyPathExtractionKeepsOriginalTextAndAddsSubscripts() {
        val payload = """{"data":[{"value":9,"empty":null}]}"""
        assertEquals("9", extractJsonPath("9", "$"))
        assertEquals("9", extractJsonPath(payload, "$.data.0.value"))
        assertEquals("9", extractJsonPath(payload, "$.data[0].value"))
        assertEquals("quota", extractJsonPath(quotaPayload, "$.data.name"))
        assertNull(extractJsonPath(payload, "$.data.0.value.more"))
        assertNull(extractJsonPath(payload, "data.0.empty"))
        assertNull(extractJsonPath(payload, "data..0.value"))
    }

    @Test
    fun balanceAlwaysUsesFirstUsablePoolKeyWithoutRotation() = runBlocking {
        val base = ProviderConfig("fixture", "Fixture", baseUrl = "https://example.invalid/v1", balanceApiPath = "/balance")
        for (pool in listOf("one", "one,two,three", "one\ntwo\nthree", "one\r\ntwo\r\nthree")) {
            val config = base.copy(apiKey = pool)
            repeat(5) {
                val request = balanceRequest(config)
                assertEquals("/v1/balance", request.url.encodedPath)
                assertEquals("Bearer one", request.header("Authorization"))
            }
        }
        assertEquals("one", firstUsableBalanceKey(listOf("one", "two", "three")))
        assertEquals("two", firstUsableBalanceKey(listOf("bad key", "two")))
        assertEquals("", firstUsableBalanceKey(emptyList()))
        assertTrue(isUsableBalanceKey("sk-valid"))
        assertFalse(isUsableBalanceKey("sk with space"))
    }

    @Test
    fun hiddenModelsRestoreInPlaceAndKeepEditedAbilities() {
        val first = Model(id = "a", name = "A", providerId = "p")
        val edited = Model(
            id = "b",
            name = "B",
            providerId = "p",
            abilities = setOf(ModelAbility.TOOL, ModelAbility.REASONING),
            contextWindow = 8192,
            userEdited = true,
            editedFields = setOf(ModelEditField.TOOLS, ModelEditField.CONTEXT),
        )
        val third = Model(id = "c", name = "C", providerId = "p")
        val models = mutableListOf(first, edited, third)
        val hidden = setOf("b", "c")
        assertEquals(listOf("a"), visibleProviderModels(models, hidden).map { it.id })
        assertEquals(listOf("b", "c"), hiddenProviderModels(models, hidden, "p").map { it.id })

        restoreHiddenProviderModel("b", models, ProviderConfig("p", "P"))
        assertEquals(listOf("a", "b", "c"), models.map { it.id })
        assertEquals(listOf("a", "b"), visibleProviderModels(models, hidden - "b").map { it.id })
        assertEquals(edited, models.single { it.id == "b" })
    }

    @Test
    fun restoringPersistedHiddenModelRecoversStoredDefinitionAndOrder() {
        val a = Model(id = "a", name = "A", providerId = "p")
        val b = Model(
            id = "b",
            name = "B",
            providerId = "p",
            abilities = setOf(ModelAbility.TOOL),
            contextWindow = 4096,
            userEdited = true,
        )
        val c = Model(id = "c", name = "C", providerId = "p")
        val provider = ProviderConfig("p", "P", apiKey = "secret", models = listOf(a, b, c), hiddenModelIds = setOf("b"))
        val raw = AppJson.encodeToString(ListSerializer(ProviderConfig.serializer()), listOf(provider))

        // 编辑页收到的配置已由 projectProvider 过滤，隐藏模型不在 modelsState 中。
        val editorModels = mutableListOf(a, c)
        assertEquals(listOf("a", "c"), visibleProviderModels(editorModels, setOf("b")).map { it.id })
        restoreHiddenProviderModel("b", editorModels, provider)
        assertEquals(listOf("a", "c", "b"), editorModels.map { it.id })

        val stored = storedProviderModels(raw, "p")
        assertEquals(listOf("a", "b", "c"), stored.map { it.id })
        restoreHiddenModelDefinitions(editorModels, stored, setOf("b"), "p")
        assertEquals(listOf("a", "b", "c"), editorModels.map { it.id })
        assertEquals(b, editorModels.single { it.id == "b" })
        assertTrue(storedProviderModels(raw, "other").isEmpty())
        assertTrue(storedProviderModels(null, "p").isEmpty())
    }

    @Test
    fun modelsTabShowsHiddenCountAndRestoresFromVisibleEntry() {
        val a = Model(id = "a", name = "Alpha", providerId = "p")
        val b = Model(id = "b", name = "Beta", providerId = "p")
        val c = Model(id = "c", name = "Gamma", providerId = "p")
        val models = listOf(a, b, c).toMutableStateList()
        val hiddenState = mutableStateOf(setOf("b", "c"))
        val restored = mutableListOf<Set<String>>()
        compose.setContent {
            MuseTheme {
                val state = remember { hiddenState }
                ModelsTab(
                    listState = rememberLazyListState(),
                    searchQuery = "",
                    onSearchQueryChange = {},
                    canTestModels = false,
                    config = ProviderConfig("p", "P", models = models.toList()),
                    modelsState = models,
                    isFetching = false,
                    onFetch = {},
                    onAddModel = {},
                    hiddenModelIds = state.value,
                    onRestoreModels = { ids ->
                        restored.add(ids)
                        state.value = state.value - ids
                    },
                )
            }
        }
        compose.onNodeWithText("Alpha").assertIsDisplayed()
        compose.onNodeWithText("Beta").assertDoesNotExist()
        val title = context.getString(R.string.provider_hidden_models_title, 2)
        compose.onNode(hasScrollAction()).performScrollToNode(hasText(title))
        compose.onNode(hasText(title)).performClick()
        compose.onNode(hasScrollAction()).performScrollToNode(hasText("Gamma"))
        compose.onNodeWithText("Beta").assertIsDisplayed()
        compose.onNodeWithText("Gamma").assertIsDisplayed()
        val restoreLabel = context.getString(R.string.provider_hidden_models_restore)
        compose.onAllNodes(hasText(restoreLabel))[0].performClick()
        compose.runOnIdle { assertEquals(listOf(setOf("b")), restored) }
        val remaining = context.getString(R.string.provider_hidden_models_title, 1)
        compose.onNode(hasScrollAction()).performScrollToNode(hasText(remaining))
        compose.onNodeWithText(remaining).assertIsDisplayed()
    }
}
