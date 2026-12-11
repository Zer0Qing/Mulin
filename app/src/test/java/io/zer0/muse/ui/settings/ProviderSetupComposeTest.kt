package io.zer0.muse.ui.settings

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.provider.Settings
import android.view.View
import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.ComposeTimeoutException
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.isEnabled
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.unit.Density
import io.mockk.mockk
import io.zer0.ai.core.Model
import io.zer0.ai.core.ProviderConfig
import io.zer0.muse.R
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
                val config = ProviderConfig("fixture", "Fixture provider", baseUrl = server.url("/v1").toString(), allowMissingApiKey = true)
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
                click(R.string.provider_edit_discover_models)
                await(R.string.settings_provider_test_connection_billed)
                assertEquals("GET", server.takeRequest(5, TimeUnit.SECONDS)?.method)
                compose.onNodeWithText(label(R.string.settings_provider_test_connection_billed)).assertIsNotEnabled()
                radio("fixture-text").performClick()
                assertEquals(1, server.requestCount)
                server.enqueue(json("""{"choices":[{"message":{"content":"OK"},"finish_reason":"stop"}]}"""))
                server.enqueue(json("""{"error":{"message":"unavailable"}}""").setResponseCode(503))
                click(R.string.settings_provider_test_connection_billed)
                await(R.string.provider_edit_retry_model_list)
                assertEquals("POST", server.takeRequest(5, TimeUnit.SECONDS)?.method)
                assertEquals("GET", server.takeRequest(5, TimeUnit.SECONDS)?.method)
                compose.onNodeWithText(compose.activity.getString(R.string.provider_edit_generation_succeeded, "fixture-text")).assertIsDisplayed()
                capture("after-generation-success-catalog-failed", dialog = false)
                server.enqueue(json("""{"data":[{"id":"fixture-text"},{"id":"fixture-second"}]}"""))
                click(R.string.provider_edit_retry_model_list)
                await(R.string.provider_edit_choose_later)
                capture("after-default-picker-light")
                assertEquals("GET", server.takeRequest(5, TimeUnit.SECONDS)?.method)
                assertEquals(4, server.requestCount)
                click(R.string.provider_edit_choose_later)
                compose.waitUntil(10_000) { compose.onAllNodes(isDialog()).fetchSemanticsNodes().isEmpty() }
                assertNull(runBlocking { repository.defaultChatBindingFlow.first() })
                assertNull(runBlocking { repository.getSelectedModel() })
                click(R.string.provider_edit_choose_default)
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
                    throw AssertionError("Default choice exit count was ${exits.get()}, binding was $written, dialog count was $visibleModels, errors were $saveError", error)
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
                    click(R.string.provider_edit_test_model)
                    radio(target.id).performClick()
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
        search.performTextClearance()
        search.performTextInput("relay-36/")
        compose.onNodeWithText(choices.last().id).assertIsDisplayed().performClick()
        assertNull(picked)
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

    private fun click(id: Int) = compose.onNodeWithText(label(id)).performClick()

    private fun radio(label: String) = compose.onNode(
        hasText(label) and SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.RadioButton),
    )

    private fun await(id: Int) = compose.waitUntil(10_000) {
        compose.onAllNodes(hasText(label(id))).fetchSemanticsNodes().isNotEmpty()
    }

    private fun json(body: String) = MockResponse().setHeader("Content-Type", "application/json").setBody(body)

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
