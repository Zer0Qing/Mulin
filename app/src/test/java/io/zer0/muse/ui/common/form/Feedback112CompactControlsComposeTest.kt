package io.zer0.muse.ui.common.form

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.isPopup
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.dp
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.zer0.muse.R
import io.zer0.muse.data.SettingsRepository
import io.zer0.muse.data.skill.SkillDao
import io.zer0.muse.data.skill.SkillEntity
import io.zer0.muse.data.skill.SkillRepository
import io.zer0.muse.ui.common.icons.MuseIcons
import io.zer0.muse.ui.screen.SkillScreen
import io.zer0.muse.ui.settings.LanguageSection
import io.zer0.muse.ui.settings.Ui106ProviderSearchField
import io.zer0.muse.ui.settings.Ui106SearchLimit
import io.zer0.muse.ui.theme.MuseIconSizes
import io.zer0.muse.ui.theme.MuseTheme
import io.zer0.muse.util.AppLocales
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = Application::class, qualifiers = "en-rUS-w320dp-h480dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class Feedback112CompactControlsComposeTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    private val previousFontScale = RuntimeEnvironment.getFontScale()

    @After
    fun restoreFontScale() {
        RuntimeEnvironment.setFontScale(previousFontScale)
    }

    private val inDialog = hasAnyAncestor(isDialog())
    private val inPopup = hasAnyAncestor(isPopup())
    private val tabRole = SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Tab)
    private val radioRole = SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.RadioButton)

    @Test
    fun searchEllipsizesItsHintAndKeepsTheClearButtonReachableWithALongQuery() {
        val placeholder = "Search all installed and configured model providers"
        val queryText = "local provider for long context and document synthesis"
        val clearLabel = text(R.string.common_clear)
        var query by mutableStateOf("")
        setCompactContent(fontScale = 1.6f) {
            Ui106ProviderSearchField(query, { query = it }, placeholder)
        }

        val hint = compose.onNodeWithText(placeholder, useUnmergedTree = true).assertIsDisplayed()
        val initialLayout = textLayout(hint)
        assertEquals(1, initialLayout.lineCount)
        assertTrue(initialLayout.isLineEllipsized(0))
        val search = compose.onNodeWithContentDescription(placeholder, useUnmergedTree = true)
        val initialBounds = search.fetchSemanticsNode().boundsInRoot
        val field = compose.onNode(hasSetTextAction())

        field.performTouchInput { click() }
        field.assertIsFocused().performTextInput(queryText)
        compose.runOnIdle { assertEquals(queryText, query) }
        hint.assertDoesNotExist()
        val searchBounds = search.fetchSemanticsNode().boundsInRoot
        assertEquals(initialBounds.width, searchBounds.width, 1f)

        val clear = compose.onNodeWithContentDescription(clearLabel).assertIsDisplayed()
        assertTouchTarget(clear)
        val clearBounds = clear.fetchSemanticsNode().boundsInRoot
        assertTrue(clearBounds.right <= searchBounds.right && clearBounds.left > searchBounds.left)
        clear.performTouchInput { click(Offset(right - 2f, centerY)) }
        compose.runOnIdle { assertEquals("", query) }
        clear.assertDoesNotExist()
        assertTrue(textLayout(hint.assertIsDisplayed()).isLineEllipsized(0))
    }

    @Test
    @Config(qualifiers = "ru-rRU-w320dp-h480dp-mdpi")
    fun skillTabsScrollIntoReachAndChangeTheRealListFilter() {
        val activeSkill = SkillEntity("outline", "Outline", "", enabled = true)
        val inactiveSkill = SkillEntity("proofread", "Proofread", "", enabled = false)
        val allLabel = text(R.string.common_all)
        val inactiveLabel = text(R.string.common_state_disabled)
        val repository = skills(activeSkill, inactiveSkill)
        setCompactContent(fontScale = 2f) {
            SkillScreen(onBack = {}, skillRepository = repository)
        }

        val all = compose.onNode(tabRole and hasText(allLabel)).assertIsSelected()
        val inactive = compose.onNode(tabRole and hasText(inactiveLabel)).assertIsNotSelected()
        val initial = inactive.fetchSemanticsNode()
        assertTrue(initial.boundsInRoot.width < initial.size.width)
        inactive.performScrollTo().assertIsDisplayed()
        assertFullyVisible(inactive)
        assertTouchTarget(inactive)
        assertWholeText(inactiveLabel)
        inactive.performTouchInput { click(Offset(left + 2f, centerY)) }

        inactive.assertIsSelected()
        compose.onNodeWithText(inactiveSkill.name).assertIsDisplayed()
        compose.onNodeWithText(activeSkill.name).assertDoesNotExist()
        all.performScrollTo().assertIsNotSelected().performTouchInput { click() }
        all.assertIsSelected()
        compose.onNodeWithText(activeSkill.name).assertIsDisplayed()
    }

    @Test
    fun languageChoicesScrollWithoutMovingCancelAndPersistTheTappedRow() {
        val language = MutableStateFlow(AppLocales.SYSTEM)
        val settings = mockk<SettingsRepository> {
            every { getLanguageSync() } returns AppLocales.SYSTEM
            every { languageFlow } returns language
            coEvery { saveLanguage(any()) } coAnswers { language.value = firstArg() }
        }
        val title = text(R.string.settings_theme_language)
        val system = text(R.string.settings_theme_follow_system)
        val portuguese = text(AppLocales.Language.PT_BR.labelRes)
        setCompactContent(fontScale = 2f) { LanguageSection(settings) }

        val opener = compose.onNode(hasText(title) and hasClickAction())
        opener.performTouchInput { click() }
        compose.onNode(inDialog and radioRole and hasText(system)).assertIsSelected()
        val cancel = dialogAction(R.string.common_cancel).assertIsDisplayed()
        val cancelTop = cancel.fetchSemanticsNode().boundsInRoot.top
        val last = compose.onNode(inDialog and radioRole and hasText(portuguese)).assertIsNotSelected()
        val beforeScroll = last.fetchSemanticsNode()
        assertTrue(beforeScroll.boundsInRoot.height < beforeScroll.size.height)
        last.performScrollTo().assertIsDisplayed()
        assertFullyVisible(last)
        assertTouchTarget(last)
        assertEquals(2f, assertWholeText(portuguese, inDialog).layoutInput.density.fontScale)
        assertEquals(cancelTop, cancel.assertIsDisplayed().fetchSemanticsNode().boundsInRoot.top, 1f)

        last.performTouchInput { click(Offset(right - 2f, centerY)) }
        compose.onNode(isDialog()).assertDoesNotExist()
        opener.performTouchInput { click() }
        last.performScrollTo().assertIsSelected()
        cancel.performTouchInput { click() }
        compose.onNode(isDialog()).assertDoesNotExist()
        coVerify(exactly = 1) { settings.saveLanguage(AppLocales.Language.PT_BR.code) }
        coVerify(exactly = 1) { settings.saveLanguage(any()) }
    }

    @Test
    @Config(qualifiers = "es-rES-w320dp-h480dp-mdpi")
    fun longSearchLimitCaptionWrapsBesideTheValueAndTheTrailingAreaOpensTheMenu() {
        val labelId = R.string.settings_web_search_max_results
        val label = text(labelId)
        var selected by mutableIntStateOf(7)
        setCompactContent(fontScale = 2f) {
            Ui106SearchLimit(labelId, selected, listOf(3, 5, 8, 10)) { selected = it }
        }

        val trigger = compose.onNode(hasText(label) and hasText("7") and hasClickAction())
        val caption = compose.onNodeWithText(label, useUnmergedTree = true)
        val value = compose.onNodeWithText("7", useUnmergedTree = true)
        assertTrue(assertWholeText(label).lineCount > 1)
        assertWholeText("7")
        val captionBounds = caption.fetchSemanticsNode().boundsInRoot
        val valueBounds = value.fetchSemanticsNode().boundsInRoot
        assertTrue(captionBounds.right < valueBounds.left)
        assertTrue(captionBounds.top < valueBounds.bottom && valueBounds.top < captionBounds.bottom)

        assertTouchTarget(trigger)
        trigger.performTouchInput { click(Offset(right - 2f, centerY)) }
        compose.onNode(inPopup and hasText("7")).assertIsSelected()
        val option = compose.onNode(inPopup and hasText("8")).assertIsNotSelected()
        assertTouchTarget(option)
        option.performTouchInput { click() }
        compose.onNode(isPopup()).assertDoesNotExist()
        compose.onNode(hasText(label) and hasText("8") and hasClickAction()).assertIsDisplayed()
        compose.runOnIdle { assertEquals(8, selected) }
    }

    @Test
    fun consecutiveSkillActionsWrapWithoutSharingHitAreasAndOpenOnlyTheTappedDialog() {
        val repository = skills()
        setCompactContent(fontScale = 2f) {
            SkillScreen(onBack = {}, skillRepository = repository)
        }

        val manage = compose.onNodeWithContentDescription(text(R.string.ui106_extension_skill_actions))
        manage.performTouchInput { click() }
        val importFile = dialogAction(R.string.skill_import_cd)
        val install = dialogAction(R.string.skill_url_dialog_title)
        val export = dialogAction(R.string.skill_recipe_export_cd)
        val actions = listOf(importFile, install, export)
        val bounds = actions.map { it.assertIsDisplayed().fetchSemanticsNode().touchBoundsInRoot }
        assertTrue(bounds.zipWithNext().all { (before, after) -> before.bottom < after.top })
        actions.forEach(::assertTouchTarget)
        assertWholeText(text(R.string.skill_import_cd), inDialog)
        val installLayout = assertWholeText(text(R.string.skill_url_dialog_title), inDialog)
        assertEquals(2f, installLayout.layoutInput.density.fontScale)
        assertTrue(installLayout.lineCount > 1)
        assertWholeText(text(R.string.skill_recipe_export_cd), inDialog)

        install.performTouchInput { click(Offset(left + 2f, centerY)) }
        importFile.assertDoesNotExist()
        export.assertDoesNotExist()
        dialogAction(R.string.skill_link_read).assertIsNotEnabled()
        dialogAction(R.string.common_cancel).performTouchInput { click() }
        compose.onNode(isDialog()).assertDoesNotExist()
        manage.performTouchInput { click() }
        install.assertIsDisplayed()
        dialogAction(R.string.common_cancel).performTouchInput { click() }
        compose.onNode(isDialog()).assertDoesNotExist()
    }

    @Test
    fun lastLongActionInAScrollingMenuKeepsItsDistinctEndingAndHitArea() {
        val label = "Move conversation to another workspace"
        var tapped = false
        setCompactContent(fontScale = 1.6f) {
            MuseAnchoredMenuPanel(maxHeight = 260.dp) {
                repeat(6) { index -> MuseActionSheetRow("Action $index") { error("Wrong action") } }
                MuseActionSheetRow(label, icon = MuseIcons.check) { tapped = true }
            }
        }

        val action = compose.onNodeWithText(label)
        action.performScrollTo().assertIsDisplayed()
        assertTouchTarget(action)
        assertTrue(assertWholeText(label).lineCount > 1)
        action.performTouchInput { click() }
        compose.runOnIdle { assertTrue(tapped) }
    }

    private fun skills(vararg fixtures: SkillEntity): SkillRepository {
        val dao = mockk<SkillDao> {
            every { observeAll() } returns flowOf(fixtures.toList())
        }
        return SkillRepository(dao)
    }

    private fun setCompactContent(fontScale: Float, content: @Composable () -> Unit) {
        RuntimeEnvironment.setFontScale(fontScale)
        compose.setContent {
            check(LocalDensity.current.fontScale == fontScale)
            MuseTheme(darkTheme = true, content = content)
        }
    }

    private fun text(id: Int): String = compose.activity.getString(id)

    private fun dialogAction(id: Int): SemanticsNodeInteraction =
        compose.onNode(inDialog and hasText(text(id)) and hasClickAction())

    private fun assertTouchTarget(interaction: SemanticsNodeInteraction) {
        val node = interaction.assertIsDisplayed().fetchSemanticsNode()
        val minimum = with(compose.density) { MuseIconSizes.touchTarget.toPx() }
        val touchBounds = node.touchBoundsInRoot
        assertTrue("Touch bounds: $touchBounds", touchBounds.width >= minimum - 1f)
        assertTrue("Touch bounds: $touchBounds", touchBounds.height >= minimum - 1f)
    }

    private fun assertFullyVisible(interaction: SemanticsNodeInteraction) {
        val node = interaction.fetchSemanticsNode()
        assertEquals(node.size.width.toFloat(), node.boundsInRoot.width, 1f)
        assertEquals(node.size.height.toFloat(), node.boundsInRoot.height, 1f)
    }

    private fun assertWholeText(label: String, scope: SemanticsMatcher? = null): TextLayoutResult {
        val labelWithLayout = hasText(label) and SemanticsMatcher.keyIsDefined(SemanticsActions.GetTextLayoutResult)
        val node = compose.onNode(scope?.and(labelWithLayout) ?: labelWithLayout, useUnmergedTree = true).assertIsDisplayed()
        val layout = textLayout(node)
        // Semantics may rebuild a centered paragraph at the full constraint width.
        // Measure the actual line span against the visible text node instead of its offset.
        val bounds = node.fetchSemanticsNode().boundsInRoot
        assertFalse(label, layout.didOverflowHeight)
        for (line in 0 until layout.lineCount) {
            val span = layout.getLineRight(line) - layout.getLineLeft(line)
            assertTrue("$label line $line spans $span in $bounds", span <= bounds.width + 1f)
            assertTrue(label, layout.getLineBottom(line) <= bounds.height + 1f)
        }
        assertTrue(label, (0 until layout.lineCount).none(layout::isLineEllipsized))
        assertFullyVisible(node)
        return layout
    }

    private fun textLayout(interaction: SemanticsNodeInteraction): TextLayoutResult {
        val layouts = mutableListOf<TextLayoutResult>()
        interaction.performSemanticsAction(SemanticsActions.GetTextLayoutResult) { read ->
            assertTrue(read(layouts))
        }
        return layouts.single()
    }
}
