package io.zer0.muse.ui.settings

import android.content.Context
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.test.core.app.ApplicationProvider
import io.zer0.muse.R
import io.zer0.muse.ui.navigation.AssistantsRoute
import io.zer0.muse.ui.navigation.SettingsAppearanceRoute
import io.zer0.muse.ui.navigation.SettingsChatRoute
import io.zer0.muse.ui.navigation.SettingsDirectoryGroupRoute
import io.zer0.muse.ui.navigation.SettingsProxyRoute
import io.zer0.muse.ui.navigation.UserProfileEditRoute
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * 首页与分类页的可发现入口和路由回归。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w411dp-h891dp-xhdpi")
class SettingsGroupScreenTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    private val context: Context = ApplicationProvider.getApplicationContext()

    private fun string(resId: Int): String = context.getString(resId)

    @Test
    fun allHomeRowsDispatchTheirDeclaredDestinations() {
        val destinations = mutableListOf<SettingsEntryAction.Navigate>()
        composeTestRule.setContent {
            MaterialTheme {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    RenderDirectory { destinations.add(SettingsEntryAction.Navigate(it)) }
                }
            }
        }
        val rows = SettingsDirectory.home.flatMap { it.rows }
        assertEquals(25, rows.size)
        rows.forEachIndexed { index, row ->
            val (label, expected) = when (row) {
                is SettingsDirectoryRow.Entry -> SettingsDirectory.title(row.id) to SettingsCatalog.entry(row.id).action
                is SettingsDirectoryRow.Page -> row.titleRes to row.action
                is SettingsDirectoryRow.Group -> row.titleRes to SettingsEntryAction.Navigate(SettingsDirectory.route(row))
            }
            composeTestRule.onNodeWithText(string(label)).performScrollTo().assertIsDisplayed().performClick()
            assertEquals(index + 1, destinations.size)
            assertEquals(string(label), expected, destinations.last())
        }
    }

    @Test
    fun everyDirectoryGroupDispatchesTheRightActionAndOnlyPrivacyChangesInline() {
        val groups = SettingsDirectory.home.flatMap { it.rows }.filterIsInstance<SettingsDirectoryRow.Group>()
        val current = mutableStateOf(groups.first())
        val routes = mutableListOf<SettingsEntryAction.Navigate>()
        val toggles = mutableListOf<SettingsToggleKey>()
        composeTestRule.setContent {
            MaterialTheme {
                val group = current.value
                key(group.routeName) {
                    SettingsGroupScreen(
                        kind = group.kind,
                        fromDirectory = true,
                        directoryKey = group.routeName,
                        onBack = {},
                        onNavigate = { routes.add(SettingsEntryAction.Navigate(it)) },
                        toggleState = { toggle -> SettingsToggleUiState(false) { toggles.add(toggle) } },
                    )
                }
            }
        }
        assertEquals(9, groups.size)
        var total = 0
        for (group in groups) {
            composeTestRule.runOnIdle { current.value = group }
            composeTestRule.onNodeWithText(string(group.titleRes)).assertIsDisplayed()
            for (entry in SettingsDirectory.sections(group).flatMap { it.entries }) {
                val label = string(SettingsDirectory.title(entry.id))
                val row = hasTestTag(SETTINGS_ENTRY_ROW_TAG) and hasText(label)
                composeTestRule.onNodeWithTag(SETTINGS_SCROLL_CONTAINER_TAG).performScrollToNode(row)
                composeTestRule.onNode(row).performScrollTo().assertIsDisplayed().performClick()
                when (val action = entry.action) {
                    is SettingsEntryAction.Navigate -> assertEquals(label, action, routes.last())
                    is SettingsEntryAction.Toggle -> assertEquals(SettingsToggleKey.PII_GUARD, toggles.single())
                    is SettingsEntryAction.Action -> error("Unexpected direct command for $label")
                }
                total++
                assertEquals(label, total, routes.size + toggles.size)
            }
        }
        assertEquals(41, total)
        assertEquals(listOf(SettingsToggleKey.PII_GUARD), toggles)
    }

    @Test
    fun `home shows the grouped category rows in the intended order`() {
        composeTestRule.setContent {
            MaterialTheme {
                Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                    RenderDirectory()
                }
            }
        }

        val intendedGroups = listOf(
            R.string.settings_group_memory,
            R.string.settings_paper_media,
            R.string.settings_nav_browser_proxy,
            R.string.settings_nav_connections,
            R.string.settings_group_tools,
            R.string.settings_paper_automation,
            R.string.settings_directory_manage_data,
            R.string.settings_group_privacy_security,
            R.string.settings_directory_diagnostics,
        )
        val rows = composeTestRule.onAllNodesWithTag(SETTINGS_GROUP_ROW_TAG)
        rows.assertCountEquals(intendedGroups.size)
        intendedGroups.forEachIndexed { index, title ->
            rows[index].assert(hasText(string(title))).performScrollTo().assertIsDisplayed()
        }
    }

    @Test
    fun `home keeps sub page entries inside their category`() {
        composeTestRule.setContent {
            MaterialTheme {
                RenderDirectory()
            }
        }

        // 这些是分类页里的条目，不该作为一级分类行出现。
        listOf(
            R.string.permission_wizard_title,
            R.string.settings_audit_log,
            R.string.settings_screen_pii_guard,
        ).forEach { titleRes ->
            composeTestRule
                .onAllNodesWithText(string(titleRes))
                .assertCountEquals(0)
        }
    }

    @Test
    fun `clicking a category row opens that category`() {
        var opened: SettingsGroupKind? = null
        composeTestRule.setContent {
            MaterialTheme {
                Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                    RenderDirectory { route ->
                        opened = (route as? SettingsDirectoryGroupRoute)?.kind?.let(SettingsDirectory::groupKind)
                    }
                }
            }
        }

        composeTestRule.onNodeWithText(string(SettingsDirectory.title(SettingsGroupKind.DATA_STORAGE)))
            .performScrollTo()
            .performClick()

        assertEquals(SettingsGroupKind.DATA_STORAGE, opened)
    }

    @Test
    fun `appearance and chat open their actual settings routes directly`() {
        var navigated: Any? = null
        composeTestRule.setContent {
            MaterialTheme {
                Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                    RenderDirectory { navigated = it }
                }
            }
        }
        composeTestRule.onNodeWithText(string(R.string.settings_screen_appearance_label)).performScrollTo().performClick()
        assertEquals(SettingsAppearanceRoute, navigated)
        composeTestRule.onNodeWithText(string(R.string.settings_paper_chat)).performScrollTo().performClick()
        assertEquals(SettingsChatRoute, navigated)
        composeTestRule.onNodeWithText(string(SettingsDirectory.title(SettingsEntryId.AGENT))).performScrollTo().performClick()
        assertEquals(io.zer0.muse.ui.navigation.SettingsAgentRoute, navigated)
        composeTestRule.onNodeWithText(string(R.string.ux89_settings_proactive_reminders)).performScrollTo().performClick()
        assertEquals(io.zer0.muse.ui.navigation.SettingsProactiveRoute, navigated)
        composeTestRule.onNodeWithText(string(R.string.settings_chat_sticker_section)).assertDoesNotExist()
        composeTestRule.onNodeWithText(string(R.string.desktop_pet_title)).assertDoesNotExist()
    }

    @Test
    fun focusingThePrivacySwitchShowsItsScopeWithoutChangingTheValue() {
        var writes = 0
        composeTestRule.setContent {
            MaterialTheme {
                SettingsGroupScreen(
                    kind = SettingsGroupKind.PRIVACY_SECURITY,
                    fromDirectory = true,
                    focusEntryId = SettingsEntryId.PII_GUARD.name,
                    onBack = {},
                    onNavigate = {},
                    toggleState = { SettingsToggleUiState(true) { writes++ } },
                )
            }
        }
        val toggle = composeTestRule.onNodeWithText(string(R.string.settings_screen_pii_guard))
        toggle.assertIsDisplayed()
        composeTestRule.onNodeWithText(string(R.string.ux89_settings_pii_scope)).assertIsDisplayed()
        assertEquals(0, writes)
        toggle.performClick()
        assertEquals(1, writes)
    }

    @Composable
    private fun RenderDirectory(onNavigate: (Any) -> Unit = {}) {
        SettingsDirectory.home.forEach { SettingsHomeSection(it, SettingsHomeValues(), onNavigate) }
    }

    @Test
    fun `memory category renders exactly its declared entries`() {
        composeTestRule.setContent {
            MaterialTheme {
                SettingsGroupScreen(kind = SettingsGroupKind.MEMORY, onBack = {}, onNavigate = {})
            }
        }

        composeTestRule.onAllNodesWithTag(SETTINGS_ENTRY_ROW_TAG).assertCountEquals(6)
        listOf(
            SettingsEntryId.MEMORY, SettingsEntryId.MEMORY_CONFIG, SettingsEntryId.PREFERENCES,
            SettingsEntryId.SESSION_TERMS, SettingsEntryId.KNOWLEDGE_MANAGE, SettingsEntryId.RAG,
        ).forEach { id ->
            val title = string(SettingsDirectory.title(id))
            composeTestRule.onNode(hasTestTag(SETTINGS_ENTRY_ROW_TAG) and hasText(title)).performScrollTo().assertIsDisplayed()
        }
    }

    @Test
    fun `data and backup category renders all of its entries`() {
        composeTestRule.setContent {
            MaterialTheme {
                SettingsGroupScreen(kind = SettingsGroupKind.DATA_STORAGE, onBack = {}, onNavigate = {})
            }
        }

        composeTestRule.onAllNodesWithTag(SETTINGS_ENTRY_ROW_TAG).assertCountEquals(8)
        composeTestRule.onNodeWithText(string(R.string.groupchat_archived_title)).performScrollTo().assertIsDisplayed()
        composeTestRule.onNodeWithText(string(R.string.recently_deleted_title)).performScrollTo().assertIsDisplayed()
        composeTestRule.onNodeWithText(string(R.string.settings_directory_usage)).performScrollTo().assertIsDisplayed()
    }

    @Test
    fun `clicking an entry navigates to its own page`() {
        var navigated: Any? = null
        composeTestRule.setContent {
            MaterialTheme {
                SettingsGroupScreen(
                    kind = SettingsGroupKind.GENERAL,
                    onBack = {},
                    onNavigate = { navigated = it },
                )
            }
        }

        composeTestRule
            .onNode(hasTestTag(SETTINGS_ENTRY_ROW_TAG) and hasText(string(R.string.settings_user_profile_title)))
            .performScrollTo()
            .performClick()
        assertEquals(UserProfileEditRoute, navigated)

        navigated = null
        composeTestRule
            .onNode(hasTestTag(SETTINGS_ENTRY_ROW_TAG) and hasText(string(R.string.settings_screen_appearance_label)))
            .performScrollTo()
            .performClick()
        assertEquals(io.zer0.muse.ui.navigation.SettingsAppearanceRoute, navigated)
    }

    @Test
    fun `clicking an entry in another category navigates too`() {
        var navigated: Any? = null
        composeTestRule.setContent {
            MaterialTheme {
                SettingsGroupScreen(
                    kind = SettingsGroupKind.CONNECTION,
                    onBack = {},
                    onNavigate = { navigated = it },
                )
            }
        }

        composeTestRule
            .onNode(hasTestTag(SETTINGS_ENTRY_ROW_TAG) and hasText(string(R.string.proxy_title)))
            .performScrollTo()
            .performClick()
        assertEquals(SettingsProxyRoute, navigated)
    }

    @Test
    fun `assistant category declares the assistants entry route`() {
        // 助手管理指向助手列表，且这一项在清单里属于「助手与角色」。
        val entry = SettingsCatalog.entries.first { it.id == SettingsEntryId.ASSISTANTS }
        assertEquals(SettingsEntryAction.Navigate(AssistantsRoute), entry.action)
    }
}
