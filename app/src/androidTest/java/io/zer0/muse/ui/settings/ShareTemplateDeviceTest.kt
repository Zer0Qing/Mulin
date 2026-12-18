package io.zer0.muse.ui.settings

import android.content.Context
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.unit.Density
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.zer0.muse.R
import io.zer0.muse.data.ShareTemplateConfig
import io.zer0.muse.ui.theme.MuseTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ShareTemplateDeviceTest {
    @get:Rule val compose = createComposeRule()
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val switchRole = SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Switch)

    @Test
    fun eachFormatShowsItsControlsAndLeavingMarkdownKeepsItsChoices() {
        val saved = ShareTemplateConfig(
            includeTimestamp = false,
            includeModelName = true,
            includeTokenCount = true,
            includeMoodBlock = false,
            includeReasoning = true,
            customTitle = "Saved title",
        )
        var template by mutableStateOf(saved)
        var reasoningVisible by mutableStateOf(true)
        compose.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, 1.6f)) {
                MuseTheme {
                    SecuritySettingsContent(template, reasoningVisible, onBack = {}, updateTemplate = { template = it(template) })
                }
            }
        }

        val timestamp = R.string.ux89_share_timestamp
        val model = R.string.ux89_share_model
        val usage = R.string.settings_share_template_usage
        val mood = R.string.chat_mood_label
        val reasoning = R.string.chat_reasoning_title
        switch(timestamp).assertIsOff()
        switch(model).assertIsOn()
        switch(usage).assertIsOn()
        switch(mood).assertIsOff()
        switch(reasoning).assertIsOn()

        select("HTML")
        switch(reasoning).assertIsOn()
        compose.onNode(switchRole and hasText(label(timestamp))).assertDoesNotExist()
        compose.onNode(switchRole and hasText(label(model))).assertDoesNotExist()
        assertPreview(fieldSummary(timestamp, R.string.settings_share_template_always_included))
        assertPreview(fieldSummary(reasoning, R.string.settings_share_template_visible_reasoning))

        compose.runOnIdle { reasoningVisible = false }
        assertPreview(hasText(label(R.string.settings_share_template_message_scope)))
        compose.onNode(switchRole).assertDoesNotExist()
        compose.onNode(fieldSummary(reasoning, R.string.settings_share_template_visible_reasoning)).assertDoesNotExist()
        compose.runOnIdle {
            assertEquals(saved.copy(format = "html"), template)
            reasoningVisible = true
        }

        select(label(R.string.settings_security_format_plain_text))
        assertPreview(hasText(label(R.string.settings_share_template_message_scope)))
        compose.onNode(switchRole).assertDoesNotExist()
        compose.onNode(fieldSummary(timestamp, R.string.settings_share_template_always_included)).assertDoesNotExist()
        compose.runOnIdle { assertEquals(saved.copy(format = "plain_text"), template) }

        select("Markdown")
        switch(timestamp).assertIsOff()
        switch(model).assertIsOn()
        switch(usage).assertIsOn()
        switch(mood).assertIsOff()
        switch(reasoning).assertIsOn()
        compose.runOnIdle { assertEquals(saved, template) }

        switch(timestamp).performClick().assertIsOn()
        assertPreview(fieldSummary(timestamp, R.string.ux89_share_included))
        compose.runOnIdle { assertEquals(saved.copy(includeTimestamp = true), template) }
    }

    private fun select(label: String) {
        list().performScrollToIndex(0)
        val tab = compose.onNode(hasText(label) and SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Tab))
        tab.performScrollTo().performClick().assertIsSelected()
    }

    private fun switch(resource: Int): SemanticsNodeInteraction {
        val matcher = switchRole and hasText(label(resource))
        list().performScrollToNode(matcher)
        return compose.onNode(matcher).assertIsDisplayed()
    }

    private fun assertPreview(matcher: SemanticsMatcher) {
        list().performScrollToNode(matcher)
        compose.onNode(matcher).assertIsDisplayed()
    }

    private fun list() = compose.onNodeWithTag(SETTINGS_SCROLL_CONTAINER_TAG)

    private fun label(resource: Int) = context.getString(resource)

    private fun fieldSummary(field: Int, status: Int) = hasText(label(field)) and hasText(label(status))
}
