package io.zer0.muse.ui.chat

import android.Manifest
import android.app.Application
import android.content.ContentProvider
import android.content.ContentUris
import android.content.ContentValues
import android.database.MatrixCursor
import android.graphics.Bitmap
import android.graphics.Canvas
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.MediaStore
import android.provider.Settings
import android.view.inspector.WindowInspector
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.MutableWindowInsets
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusManager
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotFocused
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import io.zer0.ai.core.MessageRole
import io.zer0.ai.core.UIMessage
import io.zer0.muse.R
import io.zer0.muse.ui.taskcard.AgentPlan
import io.zer0.muse.ui.taskcard.AgentPlanStep
import io.zer0.muse.ui.taskcard.AgentPlanStepStatus
import io.zer0.muse.ui.taskcard.PlanCard
import io.zer0.muse.ui.theme.MuseTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowContentResolver
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = Application::class, qualifiers = "zh-rCN-w390dp-h840dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ConversationComposerComposeTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test fun cameraAndGalleryLeadTheSameSheetAsFeaturedToolsAndAttachments() = verifyToolSheet(false, 1f)

    @Config(qualifiers = "zh-rCN-w320dp-h640dp-mdpi")
    @Test fun featuredToolsStayUsableAtLargeFontScale() = verifyToolSheet(true, 1.4f)

    @Config(qualifiers = "en-rUS-w320dp-h640dp-mdpi")
    @Test fun featuredEnglishLabelsKeepWholeWordsAtLargeFontScale() = verifyToolSheet(true, 1.5f, "-en")

    @Test fun closingComposerMovesTheEditorAndToolbarAndCanReverse() = verifyComposerMotion(reduced = false)

    @Test fun reducedMotionComposerChangesSizeWithoutIntermediateFrames() = verifyComposerMotion(reduced = true)

    private fun verifyComposerMotion(reduced: Boolean) {
        val resolver = compose.activity.contentResolver
        val previousScale = Settings.Global.getFloat(resolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f)
        Settings.Global.putFloat(resolver, Settings.Global.ANIMATOR_DURATION_SCALE, if (reduced) 0f else 1f)
        try {
            val draft = "First line\nSecond line\nThird line"
            lateinit var focusManager: FocusManager
            compose.setContent {
                MuseTheme {
                    focusManager = LocalFocusManager.current
                    InputBar(state = MuseInputState(text = draft, autoFocus = false), callbacks = InputBarCallbacks())
                }
            }
            val field = compose.onNode(hasSetTextAction())
            val send = compose.onNodeWithContentDescription(label(R.string.action_send))
            val compactField = field.fetchSemanticsNode().boundsInRoot
            val compactSend = send.fetchSemanticsNode().boundsInRoot
            field.performClick().assertIsFocused()
            val openField = field.fetchSemanticsNode().boundsInRoot
            val openSend = send.fetchSemanticsNode().boundsInRoot
            assertTrue(openField.width > compactField.width)
            assertTrue(openField.height > compactField.height)
            assertTrue(openSend.top > compactSend.top)

            compose.mainClock.autoAdvance = false
            compose.runOnIdle { focusManager.clearFocus() }
            compose.mainClock.advanceTimeByFrame()
            compose.mainClock.advanceTimeBy(48)
            val closingField = field.fetchSemanticsNode().boundsInRoot
            val closingSend = send.fetchSemanticsNode().boundsInRoot
            if (reduced) {
                assertEquals(compactField, closingField)
                assertEquals(compactSend, closingSend)
            } else {
                assertTrue("Editor width ${closingField.width} must be between ${compactField.width} and ${openField.width}",
                    closingField.width in (compactField.width + 1)..(openField.width - 1),
                )
                assertTrue("Toolbar position ${closingSend.top} must be between ${compactSend.top} and ${openSend.top}",
                    closingSend.top > compactSend.top && closingSend.top < openSend.top,
                )
            }
            field.performClick()
            compose.mainClock.autoAdvance = true
            field.assertIsFocused()
            assertEquals(openField, field.fetchSemanticsNode().boundsInRoot)
            compose.onNodeWithText(draft).assertExists()
        } finally {
            compose.mainClock.autoAdvance = true
            Settings.Global.putFloat(resolver, Settings.Global.ANIMATOR_DURATION_SCALE, previousScale)
        }
    }

    @OptIn(ExperimentalLayoutApi::class)
    @Test fun imeTargetStartsCloseWhileReversalKeepsFocus() {
        val visible = WindowInsets(bottom = 240)
        val hidden = WindowInsets(bottom = 0)
        val current = MutableWindowInsets(hidden)
        val target = MutableWindowInsets(hidden)
        var expanded = false
        compose.setContent {
            val focused = remember { mutableStateOf(false) }
            val value = rememberComposerExpanded(focused, current, target)
            SideEffect { expanded = value }
            BasicTextField("draft", {}, modifier = Modifier.onFocusChanged { focused.value = it.hasFocus })
        }
        val field = compose.onNode(hasSetTextAction())
        field.performClick().assertIsFocused()
        compose.runOnIdle {
            assertTrue(expanded)
            current.insets = visible
            target.insets = visible
        }
        compose.waitForIdle()
        compose.runOnIdle { target.insets = hidden }
        compose.waitUntil { !expanded }
        field.assertIsFocused()
        compose.runOnIdle { target.insets = visible }
        compose.waitUntil { expanded }
        field.assertIsFocused()
        compose.runOnIdle {
            target.insets = hidden
            current.insets = hidden
        }
        field.assertIsNotFocused()
    }

    @Test fun planUsesOneDisclosureAndAnnouncesStepsWithTheirStatuses() {
        val plan = AgentPlan("plan", "Organize files", listOf(
            AgentPlanStep("one", "Read files", status = AgentPlanStepStatus.DONE, result = "Files read"),
            AgentPlanStep("two", "Sort files", status = AgentPlanStepStatus.TIMED_OUT),
        ))
        compose.setContent { MuseTheme { PlanCard(plan) } }
        val header = compose.onNodeWithText(plan.title)
        val expectedStatus = "${compose.activity.getString(R.string.code_more_plan_steps, 1, 2)} · " +
            compose.activity.getString(R.string.code_more_plan_failed, 1)
        header.assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, expectedStatus))
        compose.onNodeWithText("Read files").assertDoesNotExist()
        header.performClick()
        compose.onNodeWithText("Files read").assertIsDisplayed()
        compose.onNodeWithText("Sort files").assert(
            SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, label(R.string.task_plan_status_timed_out)),
        )
        header.performClick()
        compose.onNodeWithText("Sort files").assertDoesNotExist()
    }

    @Test fun recentGalleryKeepsSelectionOrderWhenPassingImagesToTheComposer() {
        val application = compose.activity.application
        val gallery = MediaStore.Images.Media.EXTERNAL_CONTENT_URI
        val ids = listOf(82L, 64L)
        val thumbnail = File.createTempFile("gallery-thumbnail", ".png", application.cacheDir)
        try {
            Bitmap.createBitmap(16, 16, Bitmap.Config.ARGB_8888).also { image ->
                image.eraseColor(android.graphics.Color.LTGRAY)
                thumbnail.outputStream().use { image.compress(Bitmap.CompressFormat.PNG, 100, it) }
                image.recycle()
            }
            shadowOf(application).grantPermissions(Manifest.permission.READ_MEDIA_IMAGES)
            ShadowContentResolver.registerProviderInternal(MediaStore.AUTHORITY, object : ContentProvider() {
                override fun onCreate() = true
                override fun getType(uri: Uri) = "image/png"
                override fun insert(uri: Uri, values: ContentValues?): Uri = error("Fixture is read-only")
                override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = error("Fixture is read-only")
                override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int =
                    error("Fixture is read-only")
                override fun query(
                    uri: Uri,
                    projection: Array<out String>?,
                    selection: String?,
                    selectionArgs: Array<out String>?,
                    sortOrder: String?,
                ): MatrixCursor = MatrixCursor(arrayOf(MediaStore.Images.Media._ID)).apply {
                    if (uri == gallery) ids.forEach { addRow(arrayOf(it)) }
                }
                override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor =
                    ParcelFileDescriptor.open(thumbnail, ParcelFileDescriptor.MODE_READ_ONLY)
            })
            var picked = emptyList<Uri>()
            compose.setContent {
                MuseTheme {
                    MuseToolSheet(
                        hapticFeedback = LocalHapticFeedback.current,
                        onPickImage = {},
                        onPickGalleryImages = { picked = it },
                        onCapturePhoto = {},
                        entries = emptyList(),
                        onDismiss = {},
                    )
                }
            }
            val images = compose.onAllNodesWithContentDescription(label(R.string.chat_gallery_image_cd))
            compose.waitUntil { images.fetchSemanticsNodes().size == ids.size }
            images[1].performClick().assertIsSelected()
            images[0].performClick().assertIsSelected()
            compose.onNodeWithText(application.getString(R.string.code_gap_gallery_selected, 2)).assertIsDisplayed()
            saveWindow("tool-sheet-gallery-selection.png")
            compose.onNodeWithText(label(R.string.action_send)).performClick()
            compose.runOnIdle { assertEquals(ids.reversed().map { ContentUris.withAppendedId(gallery, it) }, picked) }
        } finally {
            thumbnail.delete()
        }
    }

    private fun verifyToolSheet(dark: Boolean, fontScale: Float, captureSuffix: String = "") {
        var attachmentOpened = false
        var sendRequested = false
        compose.setContent {
            MuseTheme(darkTheme = dark, themeId = "forest") {
                CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, fontScale)) {
                    Surface(color = MaterialTheme.colorScheme.background) {
                        Column(Modifier.fillMaxSize()) {
                            RenderMessage(MessageRole.USER, "帮我整理白板上的待办。")
                            RenderMessage(MessageRole.ASSISTANT, "先核对负责人，再把剩下的三项按截止时间排序。")
                            Spacer(Modifier.weight(1f))
                            var search by remember { mutableStateOf(false) }
                            var thinking by remember { mutableStateOf(false) }
                            InputBar(
                                state = MuseInputState(
                                    text = "帮我整理照片里的待办",
                                    autoFocus = false,
                                    showMic = true,
                                    isWebSearchEnabled = search,
                                    isDeepThinkingEnabled = thinking,
                                ),
                                callbacks = InputBarCallbacks(
                                    onToggleWebSearch = { search = !search },
                                    onToggleDeepThinking = { thinking = !thinking },
                                    onPickDocument = { attachmentOpened = true },
                                    onSend = { sendRequested = true },
                                ),
                            )
                        }
                    }
                }
            }
        }
        compose.onNodeWithContentDescription(label(R.string.action_send)).assertIsDisplayed().performClick()
        compose.onNodeWithContentDescription(label(R.string.chat_hold_to_record_cd)).assertDoesNotExist()
        compose.onNode(hasSetTextAction()).performClick()
        compose.onNodeWithContentDescription(label(R.string.chat_hold_to_record_cd)).assertIsDisplayed()
        compose.runOnIdle { assertTrue(sendRequested) }
        saveWindow(if (dark) "chat-components-dark-large$captureSuffix.png" else "chat-components-light.png")
        compose.onNodeWithContentDescription(label(R.string.chat_tools_cd)).performClick()
        val camera = compose.onNodeWithText(label(R.string.chat_tool_camera)).assertIsDisplayed()
        compose.onNodeWithText(label(R.string.native_chat_gallery)).assertExists()
        val search = compose.onNodeWithText(label(R.string.chat_web_search_cd)).assertIsDisplayed()
        val thinking = compose.onNodeWithText(label(R.string.chat_deep_thinking_cd), substring = true).assertIsDisplayed()
        val attachment = compose.onNodeWithText(label(R.string.chat_tool_attachment)).assertIsDisplayed()
        assertTrue(camera.fetchSemanticsNode().boundsInRoot.bottom <= search.fetchSemanticsNode().boundsInRoot.top)
        assertTrue(search.fetchSemanticsNode().boundsInRoot.right <= thinking.fetchSemanticsNode().boundsInRoot.left)
        assertTrue(thinking.fetchSemanticsNode().boundsInRoot.bottom <= attachment.fetchSemanticsNode().boundsInRoot.top)
        if (fontScale > 1f) {
            assertFeaturedLabelFits(label(R.string.chat_web_search_cd))
            assertFeaturedLabelFits(label(R.string.chat_deep_thinking_cd))
        }
        search.assertIsNotSelected().performClick().assertIsSelected()
        thinking.performClick().assertIsSelected()
        saveWindow(if (dark) "tool-sheet-dark-large$captureSuffix.png" else "tool-sheet-light.png")
        attachment.performClick()
        compose.runOnIdle { assertTrue(attachmentOpened) }
    }

    private fun assertFeaturedLabelFits(label: String) {
        val layouts = mutableListOf<TextLayoutResult>()
        compose.onNodeWithText(label, useUnmergedTree = true)
            .performSemanticsAction(SemanticsActions.GetTextLayoutResult) { read -> assertTrue(read(layouts)) }
        val layout = layouts.single()
        assertTrue("$label fits in two lines", !layout.hasVisualOverflow && layout.lineCount <= 2)
        if (layout.lineCount == 2 && ' ' in label) {
            val end = layout.getLineEnd(0)
            assertTrue("$label wraps at a word boundary", label.getOrNull(end - 1)?.isWhitespace() == true || label.getOrNull(end)?.isWhitespace() == true)
        }
    }

    private fun label(resource: Int): String = compose.activity.getString(resource)

    @androidx.compose.runtime.Composable
    private fun RenderMessage(role: MessageRole, body: String) {
        val message = remember(role, body) { UIMessage(role = role, content = body) }
        MessageBubble(
            msg = message,
            isStreaming = false,
            isLastAssistant = false,
            isTranslating = false,
            onEdit = null,
            onQuote = {},
            onRegenerate = null,
            onTranslate = {},
            showAvatar = false,
        )
    }

    private fun saveWindow(name: String) {
        val directory = System.getenv("MULIN_PHASE3_CHAT_CAPTURE_DIR") ?: return
        compose.runOnIdle {
            val window = WindowInspector.getGlobalWindowViews().last { it.isShown && it.width > 0 && it.height > 0 }
            val image = Bitmap.createBitmap(window.width, window.height, Bitmap.Config.ARGB_8888)
            window.draw(Canvas(image))
            File(directory, name).outputStream().use { image.compress(Bitmap.CompressFormat.PNG, 100, it) }
        }
    }
}
