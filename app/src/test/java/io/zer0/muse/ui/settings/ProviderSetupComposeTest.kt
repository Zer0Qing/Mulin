package io.zer0.muse.ui.settings

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.provider.Settings
import android.view.View
import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.toMutableStateList
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ComposeTimeoutException
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.isEnabled
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.unit.Density
import io.mockk.coEvery
import io.mockk.mockk
import io.zer0.ai.core.Model
import io.zer0.ai.core.ProviderConfig
import io.zer0.ai.core.ProviderSpecificConfig
import io.zer0.ai.core.ProviderType
import io.zer0.muse.R
import io.zer0.muse.data.SecureKeyCipher
import io.zer0.muse.data.SecureKeyStore
import io.zer0.muse.data.SettingsRepository
import io.zer0.muse.ui.theme.MuseMotion
import io.zer0.muse.ui.theme.MuseTheme
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.koin.compose.KoinIsolatedContext
import org.koin.dsl.koinApplication
import org.koin.dsl.module
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowDialog
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = Application::class, qualifiers = "zh-rCN-w390dp-h840dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ProviderSetupComposeTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun savedProviderOnlySendsAfterConfirmationAndRetryRefreshOnlyReadsModels() {
        val repository = SettingsRepository(compose.activity.applicationContext, mockk(relaxed = true))
        try {
            MockWebServer().use { server ->
                val config =
                    ProviderConfig("fixture", "Fixture provider", baseUrl = server.url("/v1").toString(), allowMissingApiKey = true)
                val exits = AtomicInteger()
                compose.setContent {
                    MuseTheme {
                        ProviderEditPage(config = config, isNew = true, settings = repository, onDismiss = { exits.incrementAndGet() })
                    }
                }
                click(R.string.common_save)
                await(R.string.provider_edit_saved)
                capture("after-config-provider-saved", dialog = false)
                assertEquals(0, server.requestCount)
                server.enqueue(json("""{"data":[{"id":"fixture-text"}]}"""))
                openTestPicker(R.string.provider_edit_discover_models)
                server.assertRequest("GET", "/v1/models")
                await(R.string.settings_provider_test_connection_billed)
                val confirmTest = compose.onNode(
                    hasText(label(R.string.settings_provider_test_connection_billed)) and hasAnyAncestor(isDialog()),
                )
                confirmTest.assertIsNotEnabled()
                radio("fixture-text").performClick().assertIsSelected()
                val search = compose.onNode(hasSetTextAction() and hasAnyAncestor(isDialog()))
                search.performTextInput("no-such-model")
                confirmTest.assertIsNotEnabled()
                assertEquals(1, server.requestCount)
                search.performTextClearance()
                assertEquals(1, server.requestCount)
                server.enqueue(json("""{"choices":[{"message":{"content":"OK"},"finish_reason":"stop"}]}"""))
                server.enqueue(json("""{"error":{"message":"unavailable"}}""").setResponseCode(503))
                confirmTest.performClick()
                val retryModelList = hasText(label(R.string.provider_edit_retry_model_list)) and isEnabled()
                compose.waitUntil(10_000) { compose.onAllNodes(retryModelList).fetchSemanticsNodes().isNotEmpty() }
                server.assertRequest("POST", "/v1/chat/completions")
                server.assertRequest("GET", "/v1/models")
                compose.onNodeWithText(
                    compose.activity.getString(R.string.provider_edit_generation_succeeded, "fixture-text"),
                ).performScrollTo().assertIsDisplayed()
                capture("after-generation-success-catalog-failed", dialog = false)
                server.enqueue(json("""{"data":[{"id":"fixture-text"},{"id":"fixture-second"}]}"""))
                compose.onNode(retryModelList).performScrollTo().assertIsDisplayed().performClick()
                await(R.string.provider_edit_choose_later)
                capture("after-default-picker-light")
                server.assertRequest("GET", "/v1/models")
                assertEquals(4, server.requestCount)
                click(R.string.provider_edit_choose_later)
                compose.waitUntil(10_000) { compose.onAllNodes(isDialog()).fetchSemanticsNodes().isEmpty() }
                assertNull(runBlocking { repository.defaultChatBindingFlow.first() })
                assertNull(runBlocking { repository.getSelectedModel() })
                compose.onNodeWithText(label(R.string.provider_edit_choose_default))
                    .performScrollTo().assertIsDisplayed().assertIsEnabled().performClick()
                await(R.string.provider_edit_confirm_default)
                radio("fixture-second").performClick().assertIsSelected()
                click(R.string.provider_edit_confirm_default)
                try {
                    compose.waitUntil(10_000) {
                        compose.onAllNodes(isDialog()).fetchSemanticsNodes().isEmpty() && exits.get() == 1
                    }
                } catch (error: ComposeTimeoutException) {
                    val visibleModels = compose.onAllNodes(isDialog()).fetchSemanticsNodes().size
                    val written = runBlocking { repository.defaultChatBindingFlow.first() }
                    val saveError = compose.onAllNodes(hasText(label(R.string.provider_edit_save_failed))).fetchSemanticsNodes().size
                    throw AssertionError(
                        "Default choice exit count was ${exits.get()}, binding was $written, dialog count was $visibleModels, errors were $saveError",
                        error,
                    )
                }
                val default = runBlocking { repository.defaultChatBindingFlow.first() }
                assertEquals(config.id, default?.providerId)
                assertEquals("fixture-second", default?.modelId)
                assertEquals(4, server.requestCount)
            }
        } finally {
            repository.shutdown()
        }
    }

    @Test
    fun changingTheAddressWhileTheTestRunsRejectsItsReplyAndDoesNotRefreshEitherAddress() {
        val repository = SettingsRepository(compose.activity.applicationContext, mockk(relaxed = true))
        val allowReply = CountDownLatch(1)
        try {
            MockWebServer().use { original ->
                MockWebServer().use { replacement ->
                    val target = Model(id = "fixture-text", providerId = "stale")
                    val config = ProviderConfig(
                        id = target.providerId,
                        displayName = "Fixture provider",
                        baseUrl = original.url("/v1").toString(),
                        models = listOf(target),
                        allowMissingApiKey = true,
                    )
                    original.dispatcher = object : Dispatcher() {
                        override fun dispatch(request: RecordedRequest): MockResponse {
                            if (!allowReply.await(10, TimeUnit.SECONDS)) return MockResponse().setResponseCode(504)
                            return json("""{"choices":[{"message":{"content":"OK"},"finish_reason":"stop"}]}""")
                        }
                    }
                    compose.setContent {
                        MuseTheme { ProviderEditPage(config = config, isNew = true, settings = repository, onDismiss = {}) }
                    }
                    click(R.string.common_save)
                    await(R.string.provider_edit_saved)
                    openTestPicker(R.string.provider_edit_test_model)
                    await(R.string.settings_provider_test_connection_billed)
                    radio(target.id).performClick().assertIsSelected()
                    click(R.string.settings_provider_test_connection_billed)
                    assertEquals("POST", original.takeRequest(5, TimeUnit.SECONDS)?.method)
                    try {
                        compose.onNode(hasSetTextAction() and hasText(config.baseUrl), useUnmergedTree = true)
                            .performTextReplacement(replacement.url("/v1").toString())
                    } finally {
                        allowReply.countDown()
                    }
                    compose.waitUntil(10_000) {
                        compose.onAllNodes(hasText(label(R.string.common_save)) and isEnabled()).fetchSemanticsNodes().isNotEmpty()
                    }
                    await(R.string.provider_edit_save_before_test)
                    compose.onNodeWithText(compose.activity.getString(R.string.provider_edit_generation_succeeded, target.id))
                        .assertDoesNotExist()
                    assertEquals(1, original.requestCount)
                    assertEquals(0, replacement.requestCount)
                    assertNull(runBlocking { repository.defaultChatBindingFlow.first() })
                }
            }
        } finally {
            allowReply.countDown()
            repository.shutdown()
        }
    }

    @Test
    @Config(qualifiers = "zh-rCN-w320dp-h680dp-mdpi")
    fun darkLargeTextCanSearchAndSelectAnExactPairFromMoreThanThirtyModels() {
        val choices = (1..36).map { i ->
            Model(id = "relay-$i/shared-a-long-model-name-for-text", name = "Shared model", providerId = "fixture")
        }
        var picked: Model? = null
        compose.setContent {
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, 1.5f)) {
                MuseTheme(darkTheme = true) {
                    ProviderModelChoiceSheet(
                        models = choices,
                        providerName = "Fixture provider",
                        title = label(R.string.provider_edit_default_model),
                        actionLabel = label(R.string.provider_edit_confirm_default),
                        secondaryLabel = label(R.string.provider_edit_choose_later),
                        onConfirm = { picked = it },
                        onDismiss = {},
                    )
                }
            }
        }
        await(R.string.provider_edit_confirm_default)
        compose.onNodeWithText(label(R.string.provider_edit_confirm_default)).assertIsNotEnabled()
        capture("after-default-picker-36-models-dark-320dp")
        val search = compose.onNode(hasSetTextAction())
        search.performTextInput("does not match")
        compose.onNodeWithText(label(R.string.provider_edit_no_model_matches)).assertIsDisplayed()
        compose.onNodeWithContentDescription(label(R.string.audit_log_clear_search)).performClick()
        search.performTextInput("relay-36/")
        radio(choices.last().id).assertIsDisplayed().performClick().assertIsSelected()
        assertNull(picked)
        search.performTextReplacement("no-such-model")
        compose.onNodeWithText(label(R.string.provider_edit_confirm_default)).assertIsNotEnabled()
        search.performTextReplacement("relay-36/")
        capture("after-default-picker-dark-320dp")
        click(R.string.provider_edit_confirm_default)
        assertEquals(choices.last(), picked)
    }

    @Test
    fun exactSameAddressAfterAnEditDoesNotRestoreAnOldRequestVersion() {
        val first = ProviderConfig("first", "First")
        val state = ProviderSetupState()
        state.sync(first)
        val oldest = state.revision
        state.sync(first.copy(apiKey = "fixture-edited"))
        state.sync(first)
        assertFalse(state.isCurrent(first, oldest))
        state.sync(first.copy(id = "second"))
        assertFalse(state.isCurrent(first, state.revision))
    }

    @Test
    fun rapidTabReversalKeepsTheSelectedPageAndUnsavedName() = exerciseTabs(reduced = false)

    @Test
    fun reducedMotionTabsKeepTheSelectedPageAndUnsavedName() = exerciseTabs(reduced = true)

    @Test
    fun togglingKeylessTwicePreservesTheDraftPool() {
        val repo = SettingsRepository(compose.activity.applicationContext, mockk(relaxed = true))
        try {
            val config = ProviderConfig("pool", "Pool", baseUrl = "https://example.invalid", apiKey = "one,two")
            compose.setContent {
                MuseTheme { ProviderEditPage(config, isNew = false, onDismiss = {}, settings = repo) }
            }
            val keyless = compose.onNodeWithText(label(R.string.provider_edit_keyless))
            keyless.performScrollTo().performClick()
            compose.onNodeWithText(compose.activity.getString(R.string.settings_provider_keys_count, 2)).assertDoesNotExist()
            keyless.performScrollTo().performClick()
            compose.onNodeWithText(compose.activity.getString(R.string.settings_provider_keys_count, 2))
                .performScrollTo().assertIsDisplayed()
        } finally {
            repo.shutdown()
        }
    }

    @Test
    fun existingProviderCanReplaceUnreadableKeysOnlyAfterConfirmation() {
        val repository = SettingsRepository(compose.activity.applicationContext, mockk(relaxed = true))
        val previous = SecureKeyStore.delegate
        try {
            val exits = AtomicInteger()
            SecureKeyStore.delegate = object : SecureKeyCipher {
                override suspend fun encrypt(plain: String): String {
                    return if (plain.isEmpty()) plain else "sealed:" + plain.reversed()
                }
                override suspend fun decrypt(stored: String) = decryptOrNull(stored).orEmpty()
                override suspend fun decryptOrNull(stored: String): String? = when (stored) {
                    "unreadable" -> null
                    "" -> ""
                    else -> stored.removePrefix("sealed:").reversed()
                }
            }
            val before = """[{"id":"restore-ui","displayName":"Fixture","baseUrl":"https://model.invalid","apiKey":"unreadable"}]"""
            runBlocking { repository.restoreLocalProviders(before) }
            val loaded = runBlocking { repository.providersFlow.first().single() }
            compose.setContent {
                MuseTheme {
                    ProviderEditPage(loaded, isNew = false, settings = repository, onDismiss = { exits.incrementAndGet() })
                }
            }
            compose.onNode(
                SemanticsMatcher.keyIsDefined(SemanticsProperties.Password) and hasSetTextAction(),
            ).performScrollTo().performTextReplacement("local-test")
            click(R.string.common_save)
            await(R.string.provider_replace_unreadable_title)
            click(R.string.common_cancel)
            compose.waitUntil(5_000) { compose.onAllNodes(isDialog()).fetchSemanticsNodes().isEmpty() }
            assertEquals(before, runBlocking { repository.rawProvidersForLocalRecovery() })
            assertEquals(0, exits.get())
            click(R.string.common_save)
            await(R.string.provider_replace_unreadable_title)
            compose.onNodeWithText(label(R.string.provider_replace_unreadable_action))
                .assertIsDisplayed().performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick)
            compose.waitUntil(10_000) {
                compose.onAllNodes(isDialog()).fetchSemanticsNodes().isEmpty() && exits.get() == 1
            }
            assertEquals("local-test", runBlocking { repository.providersFlow.first().single().apiKey })
        } finally {
            repository.shutdown()
            SecureKeyStore.delegate = previous
        }
    }

    @Test
    fun failedSaveCannotRetryAsAModelFetch() {
        val repo = mockk<SettingsRepository>(relaxed = true)
        coEvery { repo.saveProviderAndDefault(any(), null, null) } throws java.io.IOException("fixture")
        val config = ProviderConfig("save", "Save", baseUrl = "https://example.invalid", allowMissingApiKey = true)
        compose.setContent {
            MuseTheme { ProviderEditPage(config, isNew = true, onDismiss = {}, settings = repo) }
        }
        click(R.string.common_save)
        await(R.string.provider_edit_save_failed)
        compose.onNodeWithText(label(R.string.common_retry)).assertDoesNotExist()
    }

    @Test
    fun leavingServiceAccountModeRestoresKeyEntry() {
        val config = ProviderConfig(
            "service",
            "Service",
            type = ProviderType.GEMINI,
            specific = ProviderSpecificConfig.Gemini(useVertexAI = true, useServiceAccount = true),
        )
        val repo = mockk<SettingsRepository>(relaxed = true)
        compose.setContent {
            MuseTheme { ProviderEditPage(config, isNew = false, onDismiss = {}, settings = repo) }
        }
        compose.onNodeWithText(label(R.string.settings_screen_entry_api_key)).assertDoesNotExist()
        click(R.string.settings_provider_type_openai)
        compose.onNodeWithText(label(R.string.settings_screen_entry_api_key)).performScrollTo().assertIsDisplayed()
    }

    @Test
    fun manualDuplicateKeepsTheIdEditable() {
        compose.setContent {
            MuseTheme { AddModelDialog(onDismiss = {}, onConfirm = { R.string.provider_duplicate_model }) }
        }
        compose.onNodeWithText(label(R.string.settings_common_add)).assertIsNotEnabled()
        compose.onNode(hasSetTextAction()).performTextInput("duplicate")
        click(R.string.settings_common_add)
        compose.onNodeWithText(label(R.string.provider_duplicate_model)).assertIsDisplayed()
        compose.onNodeWithText("duplicate").assertIsDisplayed()
    }

    @Test
    fun removingTheEighthModelLeavesAnActiveQueryClearable() {
        val models = (1..8).map { Model(id = "model-$it", providerId = "list") }.toMutableStateList()
        val query = mutableStateOf("model-8")
        compose.setContent {
            MuseTheme {
                ModelsTab(
                    listState = androidx.compose.foundation.lazy.rememberLazyListState(),
                    searchQuery = query.value, onSearchQueryChange = { query.value = it },
                    canTestModels = false, config = ProviderConfig("list", "List"),
                    modelsState = models, isFetching = false, onFetch = {}, onAddModel = {},
                )
            }
        }
        compose.runOnIdle { models.removeAt(7) }
        compose.onNodeWithText(label(R.string.settings_preset_no_match)).assertIsDisplayed()
        compose.onNode(hasSetTextAction()).performTextClearance()
        compose.runOnIdle { assertEquals("", query.value) }
    }

    @Test
    fun promotedAndSearchedRowsAlwaysSendTheDisplayedPair() {
        val model = Model(id = "same-id", providerId = "shown", name = "Shown model")
        val provider = ProviderConfig("shown", "Shown provider", models = listOf(model))
        val picks = mutableListOf<Pair<String, String>>()
        val context = compose.activity.applicationContext
        val koin = koinApplication {
            modules(module { single { io.zer0.muse.data.preset.PresetProviders(context) } })
        }
        compose.setContent {
            DisposableEffect(koin) { onDispose { koin.close() } }
            KoinIsolatedContext(koin) {
                MuseTheme {
                    io.zer0.muse.ui.assistant.ModelSwitchSheet(
                        providers = listOf(provider.copy(id = "off", displayName = "Disabled", enabled = false), provider),
                        activeProviderId = "deleted",
                        selectedModelId = null,
                        onPickProvider = {},
                        onPickModel = { error("Expected an exact provider and model") },
                        onPickExactModel = { id, name -> picks.add(id to name) },
                        onRefreshModels = null,
                        isFetchingModels = false,
                        fetchModelsError = null,
                        onDismiss = {},
                        dismissOnSelection = false,
                        markDefaultWhenUnspecified = false,
                    )
                }
            }
        }
        compose.onNodeWithText("Disabled").assertDoesNotExist()
        compose.onNodeWithText(model.name).performScrollTo().performClick()
        compose.onNode(hasSetTextAction()).performTextInput(model.id)
        compose.onNodeWithText(model.name).performScrollTo().performClick()
        assertEquals(listOf(provider.id to model.id, provider.id to model.id), picks)
        val group = io.zer0.muse.ui.assistant.groupModels(listOf(model.id)).single().first
        val header = compose.onNodeWithText(compose.activity.getString(R.string.model_switch_group_count, group, 1))
        header.performScrollTo().performClick()
        compose.onNodeWithText(model.name).assertDoesNotExist()
        header.performClick()
        compose.onNodeWithText(model.name).assertExists()
    }

    private fun exerciseTabs(reduced: Boolean) {
        val repository = SettingsRepository(compose.activity.applicationContext, mockk(relaxed = true))
        val resolver = compose.activity.contentResolver
        val normalScale = Settings.Global.getFloat(resolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f)
        try {
            Settings.Global.putFloat(resolver, Settings.Global.ANIMATOR_DURATION_SCALE, if (reduced) 0f else 1f)
            val config = ProviderConfig(id = "tabs", displayName = "Original name")
            var observedReducedMotion = false
            compose.setContent {
                MuseTheme {
                    val reducedMotion = MuseMotion.isReducedMotion()
                    SideEffect { observedReducedMotion = reducedMotion }
                    ProviderEditPage(config = config, isNew = true, settings = repository, onDismiss = {})
                }
            }
            compose.runOnIdle { assertEquals(reduced, observedReducedMotion) }
            compose.onNode(hasSetTextAction() and hasText("Original name"), useUnmergedTree = true)
                .performTextReplacement("Unsaved name")
            val configuration = compose.onNodeWithText(label(R.string.settings_provider_tab_config))
            val models = compose.onNodeWithText(compose.activity.getString(R.string.provider_edit_models_count, 0))
            compose.mainClock.autoAdvance = reduced
            models.performClick()
            if (!reduced) compose.mainClock.advanceTimeBy(48)
            models.assertIsSelected()
            configuration.performClick()
            if (!reduced) compose.mainClock.advanceTimeByFrame()
            configuration.assertIsSelected()
            compose.mainClock.autoAdvance = true
            compose.onNode(hasSetTextAction() and hasText("Unsaved name"), useUnmergedTree = true).assertIsDisplayed()
        } finally {
            compose.mainClock.autoAdvance = true
            Settings.Global.putFloat(resolver, Settings.Global.ANIMATOR_DURATION_SCALE, normalScale)
            repository.shutdown()
        }
    }

    private fun label(id: Int) = compose.activity.getString(id)

    private fun openTestPicker(id: Int) {
        compose.onNodeWithText(label(id)).performScrollTo().assertIsDisplayed().assertIsEnabled().performClick()
    }

    private fun click(id: Int) = compose.onNodeWithText(label(id)).performClick()

    private fun radio(label: String) = compose.onNode(
        hasText(label) and SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.RadioButton),
    )

    private fun await(id: Int) = compose.waitUntil(10_000) {
        compose.onAllNodes(hasText(label(id))).fetchSemanticsNodes().isNotEmpty()
    }

    private fun json(body: String) = MockResponse().setHeader("Content-Type", "application/json").setBody(body)

    private fun MockWebServer.assertRequest(method: String, path: String) {
        val request = requireNotNull(takeRequest(5, TimeUnit.SECONDS)) { "Expected $method $path" }
        assertEquals(method, request.method)
        assertEquals(path, request.path)
    }

    private fun capture(name: String, dialog: Boolean = true) {
        val destination = System.getenv("MULIN_PROVIDER_CAPTURE_DIR") ?: return
        val image = compose.runOnIdle {
            val screen = compose.activity.findViewById<View>(android.R.id.content)
            val sheet = if (dialog) requireNotNull(ShadowDialog.getLatestDialog()?.window?.decorView) else null
            Bitmap.createBitmap(screen.width, screen.height, Bitmap.Config.ARGB_8888).also {
                val canvas = Canvas(it)
                screen.draw(canvas)
                sheet?.draw(canvas)
            }
        }
        File(destination).mkdirs()
        File(destination, "$name.png").outputStream().use { image.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }
}
