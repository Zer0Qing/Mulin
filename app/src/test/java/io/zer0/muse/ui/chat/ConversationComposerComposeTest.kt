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
import androidx.compose.foundation.layout.height
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.unit.dp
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
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotFocused
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.click
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import io.zer0.ai.core.MessageRole
import io.zer0.ai.core.UIMessage
import io.zer0.muse.R
import io.zer0.muse.asr.ASRStatus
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

    @Test
    fun cameraTileStartsIdleEvenWithCameraPermission() = verifyCameraTile(direct = false)

    @Test
    fun groupCameraOpensCaptureOnlyOnExplicitTap() = verifyCameraTile(direct = true)

    private fun verifyCameraTile(direct: Boolean) {
        var captured = false
        val application = compose.activity.application
        shadowOf(application).grantPermissions(Manifest.permission.CAMERA)
        try {
            compose.setContent {
                MuseTheme {
                    MuseToolSheet(
                        hapticFeedback = LocalHapticFeedback.current,
                        onPickImage = {},
                        onCapturePhoto = { captured = true },
                        captureWithoutPreview = direct,
                        entries = emptyList(),
                        onDismiss = {},
                    )
                }
            }

            val tile = compose.onNodeWithText(label(R.string.chat_tool_camera)).assertIsDisplayed()
            compose.runOnIdle { assertTrue(!captured) }
            if (direct) {
                tile.performClick()
                compose.runOnIdle { assertTrue(captured) }
            }
        } finally {
            shadowOf(application).denyPermissions(Manifest.permission.CAMERA)
        }
    }

    @Config(qualifiers = "zh-rCN-w320dp-h640dp-mdpi")
    @Test
    fun featuredToolsStayUsableAtLargeFontScale() = verifyToolSheet(true, 1.4f)

    @Config(qualifiers = "en-rUS-w320dp-h640dp-mdpi")
    @Test
    fun featuredEnglishLabelsKeepWholeWordsAtLargeFontScale() = verifyToolSheet(true, 1.5f, "-en")

    @Test
    fun voiceStatusReleasesTheComposerAndRestoresItsDraftAfterRecognition() {
        val draft = "Keep this draft"
        var status by mutableStateOf(ASRStatus.Idle)
        compose.setContent {
            MuseTheme {
                InputBar(
                    state = MuseInputState(
                        text = draft,
                        isRecording = status == ASRStatus.Listening,
                        asrStatus = status,
                        autoFocus = false,
                    ),
                )
            }
        }

        val draftNode = compose.onNodeWithText(draft)
        val send = compose.onNodeWithContentDescription(label(R.string.action_send))
        draftNode.assertIsDisplayed()
        send.assertIsDisplayed()
        compose.runOnIdle { status = ASRStatus.Listening }
        compose.onNodeWithText(label(R.string.chat_voice_hold_send)).assertIsDisplayed()
        send.assertDoesNotExist()
        compose.runOnIdle { status = ASRStatus.Stopping }
        compose.onNodeWithText(label(R.string.voice_recognizing)).assertIsDisplayed()
        send.assertDoesNotExist()
        compose.runOnIdle { status = ASRStatus.Idle }
        draftNode.assertIsDisplayed()
        send.assertIsDisplayed()
        compose.onNodeWithText(label(R.string.voice_recognizing)).assertDoesNotExist()
    }

    @Test
    fun tapRecordingFinishesOnSecondTapEvenWhenTheEditorCollapses() {
        var starts = 0
        var stops = 0
        var cancelled = 0
        compose.setContent {
            MuseTheme {
                var recording by remember { mutableStateOf(false) }
                ComposerVoiceButton(
                    isRecording = recording,
                    status = if (recording) ASRStatus.Listening else ASRStatus.Idle,
                    cancelling = false,
                    cancelApproach = { 0f },
                    onSlide = { _, _ -> },
                    onStart = { starts++; recording = true; true },
                    onStop = { stops++; recording = false },
                    onCancel = { cancelled++; recording = false },
                    enabled = !recording,
                    tapToRecord = !recording,
                )
            }
        }
        compose.runOnIdle { compose.activity.window.decorView.dispatchWindowFocusChanged(true) }
        compose.onNodeWithContentDescription(label(R.string.chat_voice_start_accessible))
            .performTouchInput { click() }
        compose.runOnIdle { assertEquals(1, starts); assertEquals(0, stops) }
        compose.onNodeWithContentDescription(label(R.string.chat_voice_send_accessible))
            .performTouchInput { click() }
        compose.runOnIdle {
            assertEquals(1, starts)
            assertEquals(1, stops)
            assertEquals(0, cancelled)
        }
    }

    @Test
    fun noticeAndComposerShareEveryMeasuredWidth() {
        var fraction by mutableStateOf(0f)
        var notice = -1
        var bar = -1
        compose.setContent {
            val animation = remember { androidx.compose.runtime.derivedStateOf { fraction } }
            Column {
                Spacer(Modifier.composerWidth(animation, null).onSizeChanged { notice = it.width }.height(10.dp))
                ComposerWidth(animation) { width -> Spacer(width.onSizeChanged { bar = it.width }.height(10.dp)) }
            }
        }
        var prior = 0
        for (value in listOf(0f, 0.35f, 0.65f, 1f)) {
            compose.runOnIdle { fraction = value }
            compose.waitForIdle()
            assertEquals(notice, bar)
            assertTrue(bar > prior)
            prior = bar
        }
    }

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
                assertTrue(
                    "Editor width ${closingField.width} must be between ${compactField.width} and ${openField.width}",
                    closingField.width in (compactField.width + 1)..(openField.width - 1),
                )
                assertTrue(
                    "Toolbar position ${closingSend.top} must be between ${compactSend.top} and ${openSend.top}",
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
    @Test
    fun imeTargetStartsCloseWhileReversalKeepsFocus() {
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

    @Test fun shortMultilineResultCanBeOpenedAndClosed() {
        val result = "a\nb\nc\nd"
        val step = AgentPlanStep("one", "Read files", status = AgentPlanStepStatus.DONE, result = result)
        val plan = AgentPlan("plan", "Organize", listOf(step))
        compose.setContent { MuseTheme { PlanCard(plan) } }
        compose.onNodeWithText(plan.title).performClick()
        val output = compose.onNodeWithText(result)
        output.assertDoesNotExist()
        val viewResult = compose.onNodeWithText(label(R.string.ux91_planui_view_result))
        viewResult.performClick()
        compose.onNode(hasText(result) and hasAnyAncestor(isDialog())).assertIsDisplayed()
        compose.onNodeWithText(label(R.string.common_close)).performClick()
        output.assertDoesNotExist()
        viewResult.assertIsDisplayed()
    }

    @Test fun planUsesOneDisclosureAndAnnouncesStepsWithTheirStatuses() {
        val plan = AgentPlan(
            "plan",
            "Organize files",
            listOf(
                AgentPlanStep("one", "Read files", status = AgentPlanStepStatus.DONE, result = "Files read"),
                AgentPlanStep("two", "Sort files", status = AgentPlanStepStatus.TIMED_OUT),
            ),
        )
        compose.setContent { MuseTheme { PlanCard(plan) } }
        val header = compose.onNodeWithText(plan.title)
        val expectedStatus = listOf(
            label(R.string.ux91_planui_ended),
            compose.activity.getString(R.string.ux91_planui_completed_count, 1, 2),
            compose.activity.getString(R.string.ux91_planui_timeout_count, 1),
        ).joinToString(" · ")
        compose.onNode(hasText(plan.title) and hasText(expectedStatus)).assertIsDisplayed()
        compose.onNodeWithText("Read files").assertDoesNotExist()
        header.performClick()
        compose.onNode(hasText("Read files") and hasText(label(R.string.common_done))).assertIsDisplayed()
        compose.onNodeWithText("Sort files").assertIsDisplayed()
        compose.onNodeWithText(label(R.string.task_plan_status_timed_out)).assertIsDisplayed()
        compose.onNodeWithText(label(R.string.ux91_planui_view_result)).performClick()
        compose.onNode(hasText("Files read") and hasAnyAncestor(isDialog())).assertIsDisplayed()
        compose.onNodeWithText(label(R.string.common_close)).performClick()
        header.performClick()
        compose.onNodeWithText("Sort files").assertDoesNotExist()
        compose.onNodeWithText(label(R.string.task_plan_status_timed_out)).assertDoesNotExist()
    }

    @Test
    @Config(sdk = [35])
    fun recentGalleryKeepsSelectionOrderWhenPassingImagesToTheComposer() {
        val application = compose.activity.application
        val gallery = MediaStore.Images.Media.EXTERNAL_CONTENT_URI
        val ids = List(13) { 82L - it }
        val thumbnail = File.createTempFile("gallery-thumbnail", ".png", application.cacheDir)
        try {
            Bitmap.createBitmap(16, 16, Bitmap.Config.ARGB_8888).also { image ->
                image.eraseColor(android.graphics.Color.LTGRAY)
                thumbnail.outputStream().use { image.compress(Bitmap.CompressFormat.PNG, 100, it) }
                image.recycle()
            }
            shadowOf(application).denyPermissions(Manifest.permission.READ_MEDIA_IMAGES)
            shadowOf(application).grantPermissions(Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED)
            ShadowContentResolver.registerProviderInternal(
                MediaStore.AUTHORITY,
                object : ContentProvider() {
                    override fun onCreate() = true
                    override fun getType(uri: Uri) = "image/png"
                    override fun insert(uri: Uri, values: ContentValues?): Uri = error("Fixture is read-only")
                    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int =
                        error("Fixture is read-only")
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
                },
            )
            var picked = emptyList<Uri>()
            val systemGalleryRequests = mutableListOf<Boolean>()
            compose.setContent {
                MuseTheme {
                    MuseToolSheet(
                        hapticFeedback = LocalHapticFeedback.current,
                        onPickImage = { systemGalleryRequests += it },
                        onPickGalleryImages = { picked = it },
                        onCapturePhoto = {},
                        entries = emptyList(),
                        onDismiss = {},
                    )
                }
            }
            val media = compose.onNodeWithTag(TOOL_SHEET_MEDIA_TAG)
            fun imageLabel(position: Int) = application.getString(R.string.composer_gallery_image_position, position)
            fun visitImage(position: Int): SemanticsNodeInteraction {
                val name = imageLabel(position)
                media.performScrollToNode(hasContentDescription(name))
                return compose.onNodeWithContentDescription(name)
                    .assertIsDisplayed()
                    .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Checkbox))
            }
            fun selectionOrder(position: Int) = SemanticsMatcher.expectValue(
                SemanticsProperties.StateDescription,
                application.getString(R.string.composer_gallery_selection_order, position),
            )

            compose.waitUntil(5_000) {
                compose.onAllNodes(hasContentDescription(imageLabel(1))).fetchSemanticsNodes().isNotEmpty()
            }
            compose.onNodeWithText(label(R.string.chat_authorize_gallery)).assertDoesNotExist()
            visitImage(2).assertIsOff().performClick().assertIsOn().assert(selectionOrder(1))
            visitImage(1).assertIsOff().performClick().assertIsOn().assert(selectionOrder(2))
            visitImage(13).assertIsOff().performClick().assertIsOn().assert(selectionOrder(3))
            compose.onNodeWithText(application.getString(R.string.code_gap_gallery_selected, 3)).assertIsDisplayed()

            visitImage(1).assertIsOn().performClick().assertIsOff()
                .assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.StateDescription))
            visitImage(2).assertIsOn().assert(selectionOrder(1))
            saveWindow("tool-sheet-gallery-selection.png")
            visitImage(13).assertIsOn().assert(selectionOrder(2))
            compose.onNodeWithText(application.getString(R.string.code_gap_gallery_selected, 2)).assertIsDisplayed()
            media.performScrollToNode(hasText(label(R.string.native_chat_gallery)))
            compose.onNodeWithText(label(R.string.native_chat_gallery)).performClick()
            compose.runOnIdle {
                assertEquals(listOf(false), systemGalleryRequests)
                assertEquals(emptyList<Uri>(), picked)
            }
            compose.onNodeWithText(label(R.string.action_send)).assertDoesNotExist()
            compose.onNodeWithText(label(R.string.settings_common_add)).performClick()
            compose.runOnIdle {
                assertEquals(listOf(ids[1], ids[12]).map { ContentUris.withAppendedId(gallery, it) }, picked)
            }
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
        compose.onNodeWithContentDescription(label(R.string.chat_hold_to_record_cd)).assertIsDisplayed()
        compose.onNode(hasSetTextAction()).performClick()
        compose.onNodeWithContentDescription(label(R.string.chat_voice_start_accessible)).assertIsDisplayed()
        compose.runOnIdle { assertTrue(sendRequested) }
        saveWindow(if (dark) "chat-components-dark-large$captureSuffix.png" else "chat-components-light.png")
        compose.onNodeWithContentDescription(label(R.string.chat_tools_cd)).performClick()
        val toolPane = SemanticsMatcher.expectValue(SemanticsProperties.PaneTitle, label(R.string.chat_tools_cd))
        val mediaAction = SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button)
        compose.onNode(toolPane, useUnmergedTree = true).assertExists()
        compose.onNodeWithText(label(R.string.native_chat_tool_caption)).assertDoesNotExist()
        val camera = compose.onNodeWithText(label(R.string.chat_tool_camera)).assertIsDisplayed().assert(mediaAction)
        compose.onNodeWithText(label(R.string.native_chat_gallery)).assert(mediaAction)
        val search = compose.onNodeWithText(label(R.string.chat_web_search_cd)).assertIsDisplayed()
        search.assert(hasText(label(R.string.settings141_chat_global)))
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
            assertTrue(
                "$label wraps at a word boundary",
                label.getOrNull(end - 1)?.isWhitespace() == true || label.getOrNull(end)?.isWhitespace() == true,
            )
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
            val window = WindowInspector.getGlobalWindowViews().last {
                it.isShown && it.width >= compose.activity.window.decorView.width / 2 && it.height > 0
            }
            val image = Bitmap.createBitmap(window.width, window.height, Bitmap.Config.ARGB_8888)
            window.draw(Canvas(image))
            File(directory, name).outputStream().use { image.compress(Bitmap.CompressFormat.PNG, 100, it) }
        }
    }
}
