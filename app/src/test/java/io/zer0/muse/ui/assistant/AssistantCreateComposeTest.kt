package io.zer0.muse.ui.assistant

import android.app.Activity
import android.app.Application
import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import androidx.activity.ComponentActivity
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.click
import androidx.compose.ui.test.doubleClick
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.isDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.pressKey
import androidx.core.app.ActivityOptionsCompat
import androidx.navigation.NavDestination.Companion.hasRoute
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.rememberNavController
import androidx.navigation.toRoute
import androidx.room.Room
import androidx.test.platform.app.InstrumentationRegistry
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.zer0.muse.R
import io.zer0.muse.data.SettingsRepository
import io.zer0.muse.data.assistant.AssistantDao
import io.zer0.muse.data.assistant.AssistantEntity
import io.zer0.muse.data.assistant.AssistantRepository
import io.zer0.muse.data.assistant.UserPersonaSelection
import io.zer0.muse.data.assistant.UserPersonaStore
import io.zer0.muse.data.plugin.PluginManager
import io.zer0.muse.data.session.MuseDb
import io.zer0.muse.ui.chat.ChatAgentState
import io.zer0.muse.ui.chat.ChatUiState
import io.zer0.muse.ui.chat.ChatViewModel
import io.zer0.muse.ui.common.feedback.MuseToast
import io.zer0.muse.ui.navigation.AssistantDetailRoute
import io.zer0.muse.ui.navigation.AssistantsRoute
import io.zer0.muse.ui.navigation.assistantNavGraph
import io.zer0.muse.ui.theme.MuseTheme
import java.io.File
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.koin.compose.KoinIsolatedContext
import org.koin.dsl.koinApplication
import org.koin.dsl.module
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.android.controller.ActivityController
import org.robolectric.util.ReflectionHelpers
import org.robolectric.util.ReflectionHelpers.ClassParameter

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [33], qualifiers = "zh-rCN-w390dp-h720dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class AssistantCreateComposeTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    private val settings = mockk<SettingsRepository> {
        every { defaultAssistantIdFlow } returns flowOf("default")
        every { homeLayoutModeFlow } returns flowOf(io.zer0.muse.data.HomeLayoutMode.CLASSIC)
        every { providersFlow } returns flowOf(emptyList())
        every { defaultChatBindingFlow } returns flowOf(null)
        every { activeProviderIdFlow } returns flowOf(null)
        every { selectedModelIdFlow } returns flowOf(null)
        every { getLanguageSync() } returns "zh-CN"
    }
    private val state = MutableStateFlow(ChatUiState())
    private val saveAttempts = AtomicInteger()
    private val cardPicker = CharacterCardPicker()
    private lateinit var db: MuseDb
    private lateinit var repository: AssistantRepository
    private lateinit var nav: NavHostController

    @After
    fun tearDown() {
        if (::db.isInitialized) db.close()
        MuseToast.clear()
    }

    @Test
    fun oneTapFromDisabledTabSavesDefaultsAndRevealsNewRowAfterLongList() {
        val existing = listOf(AssistantEntity("default", "现有默认助手", sortIndex = 2)) +
            List(40) { index -> AssistantEntity("old-$index", "助手 $index", sortIndex = index + 5) } +
            AssistantEntity("disabled", "停用助手", enabled = false, sortIndex = 60)
        showList(existing)
        compose.onNodeWithText(label(R.string.settings_preference_disabled_tag)).performTouchInput { click() }
        compose.onNodeWithText("停用助手").assertIsDisplayed()

        addButton().performTouchInput { click() }
        val created = awaitCreated()
        assertEquals(1, saveAttempts.get())
        assertEquals(existing, runBlocking { db.assistantDao().getAll() }.dropLast(1))
        assertDefaultValues(created)
        compose.onNodeWithText(label(R.string.ui106_assistant_enabled)).assertIsSelected()
        assertOnList()
        newRow().assertIsDisplayed().performTouchInput { click() }

        assertDetailsShown()
        compose.runOnIdle {
            assertEquals(created.id, nav.currentBackStackEntry?.toRoute<AssistantDetailRoute>()?.assistantId)
        }
        coVerify(exactly = 0) { settings.saveDefaultAssistantId(any()) }
    }

    @Config(qualifiers = "zh-rCN-w1024dp-h800dp-mdpi")
    @Test
    fun soleEnabledAssistantAppearsInListAndOpensExpandedPaneOnlyOnRowTap() {
        showList(listOf(AssistantEntity("default", "已停用", enabled = false)))

        addButton().performTouchInput { click() }
        val created = awaitCreated()
        assertDefaultValues(created)
        assertOnList()
        compose.onNodeWithText(label(R.string.assistant_default_tag)).assertDoesNotExist()
        compose.onNodeWithText(label(R.string.ui106_assistant_identity)).assertDoesNotExist()
        newRow().assertIsDisplayed().performTouchInput { click() }

        assertDetailsShown()
        compose.onNodeWithText(label(R.string.assistant_detail_global_default)).assertIsDisplayed()
        assertOnList()
        compose.runOnIdle {
            assertEquals(created.id, state.value.assistants.single { it.enabled }.id)
        }
        coVerify(exactly = 0) { settings.saveDefaultAssistantId(any()) }
    }

    @Test
    fun rapidTapsDuringSaveDoNotDuplicateAndFailedSaveCanBeRetried() {
        val releaseWrite = CompletableDeferred<Unit>()
        showList(emptyList()) { attempt ->
            if (attempt == 1) {
                releaseWrite.await()
                error("Injected assistant write failure")
            }
        }

        try {
            addButton().performTouchInput { doubleClick() }
            compose.waitUntil(5_000) { saveAttempts.get() == 1 }
            addButton().assertIsNotEnabled()
            addButton().performTouchInput { click() }
            newRow().assertDoesNotExist()
            assertOnList()
        } finally {
            releaseWrite.complete(Unit)
        }

        waitForToast(label(R.string.assistant_create_failed))
        newRow().assertDoesNotExist()
        assertTrue(runBlocking { db.assistantDao().getAll() }.isEmpty())
        addButton().assertIsEnabled().performTouchInput { doubleClick() }
        assertDefaultValues(awaitCreated())
        assertEquals(2, saveAttempts.get())
        assertEquals(1, runBlocking { db.assistantDao().getAll() }.size)
        assertOnList()
        newRow().assertIsDisplayed().performTouchInput { click() }
        assertDetailsShown()
    }

    @OptIn(ExperimentalTestApi::class)
    @Test
    fun failedCreationRestoresKeyboardFocusWithoutAnotherWrite() {
        val releaseWrite = CompletableDeferred<Unit>()
        showList(emptyList()) {
            releaseWrite.await()
            error("Injected assistant write failure")
        }
        focusKeyboardWindow()
        val add = addButton()
        add.performSemanticsAction(SemanticsActions.RequestFocus) { assertTrue(it()) }
        try {
            add.assertIsFocused().performKeyInput { pressKey(Key.Enter) }
            compose.waitUntil(5_000) { saveAttempts.get() == 1 }
            add.assertIsNotEnabled()
        } finally {
            releaseWrite.complete(Unit)
        }

        waitForToast(label(R.string.assistant_create_failed))
        add.assertIsEnabled().assertIsFocused()
        assertEquals(1, saveAttempts.get())
        assertTrue(runBlocking { db.assistantDao().getAll() }.isEmpty())
    }

    @Test
    fun pickerErrorsAndInvalidFilesUseDifferentFeedbackFromEmptyCards() {
        showList(emptyList())
        cardPicker.failLaunch = true
        openCardPicker()
        waitForToast(label(R.string.assistant_character_card_open_failed))
        compose.onNode(isDialog()).assertDoesNotExist()
        assertEquals(0, saveAttempts.get())

        cardPicker.failLaunch = false
        val emptyFile = cardFile("{}")
        openCardPicker()
        compose.runOnIdle { cardPicker.select(emptyFile) }
        waitForToast(label(R.string.persona_invalid_card))
        compose.onNode(isDialog()).assertDoesNotExist()

        val badFile = cardFile("invalid character card")
        openCardPicker()
        compose.runOnIdle { cardPicker.select(badFile) }
        waitForToast(label(R.string.assistant_character_card_open_failed))
        compose.onNode(isDialog()).assertDoesNotExist()
        assertEquals(0, saveAttempts.get())
    }

    @Test
    fun cardSaveFailureKeepsTheSamePreviewAndAllowsOneExplicitRetry() {
        val releaseWrite = CompletableDeferred<Unit>()
        showList(emptyList()) { attempt ->
            if (attempt == 1) {
                releaseWrite.await()
                error("Injected card write failure")
            }
        }
        val card = cardFile("""{"name":"Fixture","system_prompt":"Role","mes_example":"Example"}""")
        openCardPicker()
        compose.runOnIdle { cardPicker.select(card) }
        val inPreview = hasAnyAncestor(isDialog())
        val title = compose.onNode(hasText(label(R.string.assistant_import_preview_title)) and inPreview)
        val preview = compose.onNode(hasText("Fixture · JSON V1") and inPreview)
        val confirm = compose.onNode(hasText(label(R.string.assistant_import_preview_confirm)) and inPreview)
        compose.waitUntil(5_000) { title.isDisplayed() && preview.isDisplayed() && confirm.isDisplayed() }
        title.assertIsDisplayed()
        val previewNodeId = preview.assertIsDisplayed().fetchSemanticsNode().id
        compose.onNodeWithText(compose.activity.getString(R.string.assistant_card_retained, "name, system_prompt")).assertIsDisplayed()
        compose.onNodeWithText(compose.activity.getString(R.string.assistant_card_skipped, "mes_example")).assertIsDisplayed()
        assertEquals(0, saveAttempts.get())

        try {
            confirm.performClick()
            compose.waitUntil(5_000) { saveAttempts.get() == 1 }
            confirm.assertIsNotEnabled()
            preview.assertIsDisplayed()
        } finally {
            releaseWrite.complete(Unit)
        }
        val failure = compose.onNode(hasText(label(R.string.assistant_character_card_save_failed)) and inPreview)
        compose.waitUntil(5_000) { failure.isDisplayed() }
        failure.assertIsDisplayed()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))
        assertEquals(previewNodeId, preview.assertIsDisplayed().fetchSemanticsNode().id)
        assertTrue(runBlocking { db.assistantDao().getAll() }.isEmpty())

        confirm.assertIsEnabled().performClick()
        waitForToast(compose.activity.getString(R.string.assistant_toast_sillytavern_imported, "Fixture"))
        compose.onNode(isDialog()).assertDoesNotExist()
        val saved = runBlocking { db.assistantDao().getAll().single() }
        assertEquals("Fixture", saved.name)
        assertEquals("Role", saved.systemPrompt)
        assertEquals(2, saveAttempts.get())
    }

    private fun focusKeyboardWindow() {
        compose.runOnIdle {
            val controller = ReflectionHelpers.getField<ActivityController<ComponentActivity>>(
                shadowOf(compose.activity),
                "controller",
            )
            controller.windowFocusChanged(true)
            InstrumentationRegistry.getInstrumentation().setInTouchMode(false)
            ReflectionHelpers.callInstanceMethod<Unit>(
                compose.activity.window.decorView.viewTreeObserver,
                "dispatchOnTouchModeChanged",
                ClassParameter.from(Boolean::class.java, false),
            )
        }
        compose.mainClock.advanceTimeByFrame()
    }

    private fun waitForToast(expected: String) {
        compose.waitUntil(5_000) { MuseToast.message.value?.text == expected }
    }

    private fun openCardPicker() {
        val importRow = hasText(label(R.string.assistant_import_sillytavern))
        compose.onNode(hasScrollToIndexAction()).performScrollToNode(importRow)
        compose.onNode(importRow).assertIsDisplayed().performClick()
    }

    private fun cardFile(content: String): Uri = Uri.fromFile(
        File.createTempFile("assistant-card-", ".json", compose.activity.cacheDir).apply { writeText(content) },
    )

    private fun showList(
        existing: List<AssistantEntity>,
        beforeSave: suspend (Int) -> Unit = {},
    ) {
        db = Room.inMemoryDatabaseBuilder(compose.activity, MuseDb::class.java).build()
        val assistantDao = db.assistantDao()
        runBlocking { assistantDao.insertAll(existing) }
        val guardedDao = object : AssistantDao by assistantDao {
            override suspend fun upsert(assistant: AssistantEntity) {
                beforeSave(saveAttempts.incrementAndGet())
                assistantDao.upsert(assistant)
            }
        }
        repository = AssistantRepository(guardedDao, compose.activity, settings, database = db)
        val chatState = state
        val chats = mockk<ChatViewModel> { every { state } returns chatState }
        val services = koinApplication {
            modules(
                module {
                    single { settings }
                    single { db }
                    single { repository }
                    single { mockk<PluginManager>() }
                    single {
                        mockk<io.zer0.muse.workspace.WorkspaceManager> {
                            coEvery { assistantDefaultDirectory(any(), any()) } returns
                                io.zer0.muse.workspace.AssistantWorkspaceDirectoryOptions(null, emptyList())
                        }
                    }
                    single {
                        mockk<UserPersonaStore> {
                            every { observeSelection(any()) } returns flowOf(UserPersonaSelection())
                        }
                    }
                },
            )
        }
        compose.setContent {
            LaunchedEffect(repository) {
                repository.observeAll.collect { rows ->
                    state.value = ChatUiState(agentState = ChatAgentState(assistants = rows, isAssistantsLoading = false))
                }
            }
            KoinIsolatedContext(services) {
                MuseTheme {
                    nav = rememberNavController()
                    CompositionLocalProvider(LocalActivityResultRegistryOwner provides cardPicker) {
                        NavHost(nav, startDestination = AssistantsRoute) {
                            assistantNavGraph(nav, chats)
                        }
                    }
                }
            }
        }
        compose.waitUntil(5_000) { !state.value.isAssistantsLoading }
    }

    private fun awaitCreated(): AssistantEntity {
        val name = label(R.string.assistant_new_default_name)
        compose.waitUntil(5_000) { state.value.assistants.any { it.name == name } }
        return state.value.assistants.single { it.name == name }
    }

    private fun assertDefaultValues(created: AssistantEntity) {
        assertEquals(label(R.string.assistant_new_default_name), created.name)
        assertTrue(created.enabled)
        assertEquals("", created.summary)
        assertTrue(created.systemPrompt.isNotBlank())
        assertEquals(repository.loadDefaultPrompt(), created.systemPrompt)
    }

    private fun assertDetailsShown() {
        val identity = label(R.string.ui106_assistant_identity)
        compose.waitUntil(5_000) { compose.onAllNodesWithText(identity).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText(identity).assertIsDisplayed()
    }

    private fun assertOnList() = compose.runOnIdle {
        assertTrue(nav.currentDestination?.hasRoute<AssistantsRoute>() == true)
    }

    private fun label(id: Int) = compose.activity.getString(id)
    private fun addButton() = compose.onNodeWithContentDescription(label(R.string.assistant_new_action))
    private fun newRow() = compose.onNodeWithText(label(R.string.assistant_new_default_name))

    private class CharacterCardPicker : ActivityResultRegistryOwner {
        var failLaunch = false
        private var requestCode: Int? = null

        override val activityResultRegistry = object : ActivityResultRegistry() {
            override fun <I, O> onLaunch(
                requestCode: Int,
                contract: ActivityResultContract<I, O>,
                input: I,
                options: ActivityOptionsCompat?,
            ) {
                if (failLaunch) throw ActivityNotFoundException("Injected picker failure")
                this@CharacterCardPicker.requestCode = requestCode
            }
        }

        fun select(uri: Uri) {
            check(activityResultRegistry.dispatchResult(checkNotNull(requestCode), Activity.RESULT_OK, Intent().setData(uri)))
            requestCode = null
        }
    }
}
