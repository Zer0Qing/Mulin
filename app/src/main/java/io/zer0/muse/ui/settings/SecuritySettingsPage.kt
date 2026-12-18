package io.zer0.muse.ui.settings

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.zer0.muse.R
import io.zer0.muse.data.SettingsRepository
import io.zer0.muse.data.ShareTemplateConfig
import io.zer0.muse.data.export.SessionShareField
import io.zer0.muse.ui.chat.preferredShareFormat
import io.zer0.muse.ui.common.form.MusePageTabs
import io.zer0.muse.ui.common.state.MuseLoadingState
import io.zer0.muse.ui.common.surface.CardGroup
import io.zer0.muse.ui.common.surface.switchItem
import org.koin.compose.koinInject

private val ShareTemplateFormats = listOf("markdown", "plain_text", "html")

@Composable
fun SecuritySettingsPage(onBack: () -> Unit) {
    val settings: SettingsRepository = koinInject()
    val shareTemplate by settings.shareTemplateFlow.collectAsStateWithLifecycle(initialValue = null)
    val chatPreferences by settings.chatPreferencesFlow.collectAsStateWithLifecycle(initialValue = null)
    val persist = rememberSettingWrite()

    SecuritySettingsContent(
        template = shareTemplate,
        reasoningVisible = chatPreferences?.showReasoning == true,
        onBack = onBack,
        updateTemplate = { transform -> persist { settings.updateShareTemplate(transform) } },
    )
}

@Composable
internal fun SecuritySettingsContent(
    template: ShareTemplateConfig?,
    reasoningVisible: Boolean,
    onBack: () -> Unit,
    updateTemplate: ((ShareTemplateConfig) -> ShareTemplateConfig) -> Unit,
) {
    SettingsSubPageScaffold(title = stringResource(R.string.settings_security_share_template_section), onBack = onBack) {
        if (template == null) {
            item { MuseLoadingState() }
        } else {
            val format = preferredShareFormat(template.format)
            val fields = SessionShareField.entries.filter { it.isConfigurable(format, reasoningVisible) }
            item(key = "share_format") {
                MusePageTabs(
                    tabs = listOf("Markdown", stringResource(R.string.settings_security_format_plain_text), "HTML"),
                    selectedIndex = ShareTemplateFormats.indexOf(template.format).coerceAtLeast(0),
                    onSelect = { index ->
                        val value = ShareTemplateFormats[index]
                        if (value != template.format) {
                            updateTemplate { it.copy(format = value) }
                        }
                    },
                )
            }
            if (fields.isNotEmpty()) {
                item(key = "share_template") {
                    CardGroup {
                        fields.forEach { field ->
                            switchItem(
                                key = field,
                                title = stringResource(field.shareTemplateLabel),
                                titleMaxLines = Int.MAX_VALUE,
                                checked = field.isSelected(template),
                                onCheckedChange = { checked -> updateTemplate { field.update(it, checked) } },
                            )
                        }
                    }
                }
            }
            item(key = "share_preview") {
                Ui106ShareTemplatePreview(format, template, reasoningVisible)
            }
        }
    }
}
