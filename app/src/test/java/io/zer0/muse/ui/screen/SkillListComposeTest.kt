package io.zer0.muse.ui.screen

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.zer0.muse.R
import io.zer0.muse.data.skill.SkillDao
import io.zer0.muse.data.skill.SkillEntity
import io.zer0.muse.data.skill.SkillRepository
import io.zer0.muse.tools.SkillExecutor
import io.zer0.muse.ui.theme.MuseTheme
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = Application::class, qualifiers = "en-rUS-w411dp-h891dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class SkillListComposeTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    private val detailRole = SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button)
    private val tabRole = SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Tab)
    private val switchRole = SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Switch)
    private val inDialog = hasAnyAncestor(isDialog())
    private val builtIn = SkillExecutor.BUILT_IN_SKILLS.first { it.id == "read_file" }
        .copy(name = "Read files", enabled = false)
    private val custom = SkillEntity(
        id = "my_notes",
        name = builtIn.name,
        description = "Read meeting notes and find unresolved decisions. " +
            "This long description guides the assistant through background, owners, and due dates.",
    )
    private val plugin = SkillEntity(
        id = "plugin_notes",
        name = "Meeting agenda",
        description = "Read the agenda for a meeting.",
        implementationKotlin = "plugin:meetings:agenda",
    )

    @Test
    fun purposeLabelsCoverEveryBuiltInDefinition() {
        assertEquals(SkillExecutor.BUILT_IN_SKILLS.map { it.id }.toSet(), builtInSkillPurposeStrings.keys)
    }

    @Test
    fun listAndDetailsKeepPurposeSourceAndSwitchActionsIndependent() {
        val dao = showSkills()
        val builtInTitle = text(R.string.skill_list_name_with_id, builtIn.name, builtIn.id)
        val customTitle = text(R.string.skill_list_name_with_id, custom.name, custom.id)
        val builtInDetail = compose.onNode(detailRole and hasText(builtInTitle))
        val builtInSwitch = compose.onNode(switchRole and hasContentDescription(builtInTitle))
        val pluginSwitch = compose.onNode(switchRole and hasContentDescription(plugin.name))

        builtInDetail.assert(hasText(text(R.string.skill_list_purpose_read_file)))
        builtInDetail.assert(!hasText(builtIn.description))
        compose.onNode(hasText(text(R.string.skill_built_in))).assertDoesNotExist()
        compose.onNode(detailRole and hasText(plugin.name)).assert(hasText(text(R.string.skill_list_plugin_managed)))
        compose.onNode(switchRole and hasContentDescription(customTitle)).assertIsOn().assertIsEnabled()
        pluginSwitch.assertIsOn().assertIsNotEnabled().assert(
            SemanticsMatcher.expectValue(
                SemanticsProperties.StateDescription,
                text(
                    R.string.skill_list_managed_switch_state,
                    text(R.string.common_state_enabled),
                    text(R.string.skill_list_plugin_managed),
                ),
            ),
        )
        builtInSwitch.assertIsOff().assertIsEnabled().performClick().assertIsOn()
        compose.onNode(isDialog()).assertDoesNotExist()
        coVerify(exactly = 1) { dao.setEnabled(builtIn.id, true, any()) }

        builtInDetail.performClick()
        compose.onNode(inDialog and hasText(builtInTitle)).assertIsDisplayed()
        compose.onNode(inDialog and hasText(text(R.string.skill_built_in))).assertIsDisplayed()
        compose.onNode(inDialog and hasText(builtIn.description)).assertIsDisplayed()
        compose.onNode(inDialog and hasText(text(R.string.ui106_extension_skill_technical))).performScrollTo().performClick()
        compose.onNode(inDialog and hasText("offset_chars")).performScrollTo().assertIsDisplayed()
    }

    @Test
    fun searchUsesBothVisiblePurposeAndOriginalMetadataWhileKeepingSameNamesDistinct() {
        showSkills()
        val builtInTitle = text(R.string.skill_list_name_with_id, builtIn.name, builtIn.id)
        val customTitle = text(R.string.skill_list_name_with_id, custom.name, custom.id)
        val search = compose.onNode(hasSetTextAction())
        compose.onNode(detailRole and hasText(builtInTitle)).assertIsDisplayed()
        compose.onNode(detailRole and hasText(customTitle)).assertIsDisplayed()

        compose.onNode(tabRole and hasText(text(R.string.common_state_disabled))).performClick()
        compose.onNode(detailRole and hasText(builtInTitle)).assertIsDisplayed()
        compose.onNode(detailRole and hasText(customTitle)).assertDoesNotExist()
        compose.onNode(tabRole and hasText(text(R.string.common_all))).performClick()

        search.performTextReplacement("offset_chars")
        compose.onNode(detailRole and hasText(builtInTitle)).assertIsDisplayed()
        compose.onNode(detailRole and hasText(customTitle)).assertDoesNotExist()
        search.performTextReplacement(text(R.string.skill_list_purpose_read_file))
        compose.onNode(detailRole and hasText(builtInTitle)).assertIsDisplayed()

        search.performTextReplacement("due dates")
        compose.onNode(detailRole and hasText(builtInTitle)).assertDoesNotExist()
        compose.onNode(detailRole and hasText(customTitle)).assertIsDisplayed().performClick()
        compose.onNode(inDialog and hasText(custom.description)).assertIsDisplayed()
    }

    @Test
    fun thirdPartyRowsShowAnAuthoredPurposeAndKeepTechnicalDescriptionsInSearchAndDetails() {
        val technical = custom.copy(
            description = "lookup_note(record_id)\nrecord_id: stable note identifier",
            parametersJson = """{"properties":{"record_id":{"type":"string"}}}""",
            implementationKotlin = "prompt:lookup_note",
        )
        val purpose = "前回の会議で決めたことを確認する。"
        val managed = plugin.copy(description = "パラメータ：calendar_ref を指定します。\n用途：$purpose")
        showSkills(listOf(technical, managed))

        val technicalRow = compose.onNode(detailRole and hasText(technical.name))
        val managedRow = compose.onNode(detailRole and hasText(managed.name))
        technicalRow.assertIsDisplayed().assert(!hasText("record_id", substring = true))
        managedRow.assert(hasText(purpose)).assert(!hasText("calendar_ref", substring = true))
        compose.onNode(switchRole and hasContentDescription(managed.name)).assertIsNotEnabled()

        compose.onNode(hasSetTextAction()).performTextReplacement("stable note identifier")
        managedRow.assertDoesNotExist()
        technicalRow.assertIsDisplayed().performClick()
        compose.onNode(inDialog and hasText(technical.description)).assertIsDisplayed()
        compose.onNode(inDialog and hasText(text(R.string.common_close)) and hasClickAction()).performClick()

        compose.onNode(hasSetTextAction()).performTextReplacement("calendar_ref")
        technicalRow.assertDoesNotExist()
        managedRow.assert(hasText(purpose)).performClick()
        compose.onNode(inDialog and hasText(managed.description)).assertIsDisplayed()
    }

    private fun showSkills(fixtures: List<SkillEntity> = listOf(custom, plugin, builtIn)): SkillDao {
        val skills = MutableStateFlow(fixtures)
        val dao = mockk<SkillDao> {
            every { observeAll() } returns skills
            coEvery { getById(any()) } coAnswers { skills.value.firstOrNull { it.id == firstArg<String>() } }
            coEvery { setEnabled(any(), any(), any()) } coAnswers {
                val id = firstArg<String>()
                val enabled = secondArg<Boolean>()
                skills.value = skills.value.map { if (it.id == id) it.copy(enabled = enabled) else it }
            }
        }
        val repository = SkillRepository(dao)
        compose.setContent { MuseTheme { SkillScreen(onBack = {}, skillRepository = repository) } }
        return dao
    }

    private fun text(id: Int, vararg args: String): String = compose.activity.getString(id, *args)
}
