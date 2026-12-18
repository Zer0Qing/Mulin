package io.zer0.muse.widget

import android.app.Activity
import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.zer0.muse.R
import io.zer0.muse.data.AppearanceSettingsStore
import io.zer0.muse.data.SettingsRepository
import io.zer0.muse.data.assistant.AssistantEntity
import io.zer0.muse.data.assistant.AssistantRepository
import io.zer0.muse.ui.common.form.MuseCapsuleButton
import io.zer0.muse.ui.common.form.MuseRadioIndicator
import io.zer0.muse.ui.common.navigation.MuseTopBar
import io.zer0.muse.ui.common.surface.MusePageScaffold
import io.zer0.muse.ui.theme.LiquidGlassConfig
import io.zer0.muse.ui.theme.LocalEffectiveThemeDecision
import io.zer0.muse.ui.theme.LocalLiquidGlass
import io.zer0.muse.ui.theme.MuseIconSizes
import io.zer0.muse.ui.theme.MuseSpacing
import io.zer0.muse.ui.theme.MuseTheme
import io.zer0.muse.ui.theme.rememberAppFontFamily
import io.zer0.muse.ui.theme.rememberEffectiveThemeDecision
import io.zer0.muse.util.RuntimeLocaleProvider
import org.koin.compose.koinInject

internal class MuseChatWidgetConfigureActivity : WidgetAssistantConfigureActivity(WidgetAssistantSlot.CHAT)

internal abstract class WidgetAssistantConfigureActivity(private val slot: WidgetAssistantSlot) : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val widgetId = intent.getIntExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, AppWidgetManager.INVALID_APPWIDGET_ID)
        val result = Intent().putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, widgetId)
        setResult(Activity.RESULT_CANCELED, result)
        val manager = AppWidgetManager.getInstance(this)
        val provider = ComponentName(this, slot.provider)
        if (manager.getAppWidgetInfo(widgetId)?.provider != provider) {
            finish()
            return
        }
        val initialChatConfig = if (slot == WidgetAssistantSlot.CHAT) slot.readChatConfig(this, widgetId) else null
        val initialSelectedId = initialChatConfig?.assistantId ?: slot.read(this, widgetId)
        enableEdgeToEdge()
        setContent {
            WidgetPickerTheme {
                WidgetAssistantPicker(
                    stringResource(slot.title),
                    initialSelectedId,
                    initialChatConfig?.mode,
                    ::finish,
                ) { assistantId, mode ->
                    if (manager.getAppWidgetInfo(widgetId)?.provider == provider) {
                        if (mode == null) {
                            slot.save(this, widgetId, assistantId)
                        } else {
                            slot.saveChatConfig(this, widgetId, WidgetChatConfig(assistantId, mode))
                        }
                        sendBroadcast(
                            Intent(AppWidgetManager.ACTION_APPWIDGET_UPDATE).setComponent(provider).apply {
                                putExtra(AppWidgetManager.EXTRA_APPWIDGET_IDS, intArrayOf(widgetId))
                            },
                        )
                        setResult(Activity.RESULT_OK, result)
                    }
                    finish()
                }
            }
        }
    }
}

@Composable
internal fun WidgetPickerTheme(content: @Composable () -> Unit) {
    val settings: SettingsRepository = koinInject()
    val language by settings.languageFlow.collectAsStateWithLifecycle(initialValue = settings.getLanguageSync())
    RuntimeLocaleProvider(lang = language) {
        val decision = rememberEffectiveThemeDecision(settings, isSystemInDarkTheme())
        val themeId by settings.themeIdFlow.collectAsStateWithLifecycle(initialValue = AppearanceSettingsStore.DEFAULT_THEME_ID)
        val dynamic by settings.dynamicColorFlow.collectAsStateWithLifecycle(initialValue = false)
        val scale by settings.fontSizeScaleFlow.collectAsStateWithLifecycle(initialValue = "medium")
        val themes by settings.customThemesFlow.collectAsStateWithLifecycle(initialValue = emptyList())
        val glass by settings.liquidGlassFlow.collectAsStateWithLifecycle(initialValue = LiquidGlassConfig())
        CompositionLocalProvider(LocalEffectiveThemeDecision provides decision, LocalLiquidGlass provides glass) {
            MuseTheme(
                darkTheme = decision.isDark,
                themeId = themeId,
                darkThemeId = "",
                fontSizeScale = scale,
                dynamicColor = dynamic,
                customThemes = themes,
                bodyFontFamily = rememberAppFontFamily(settings),
                highContrast = glass.highContrast,
                content = content,
            )
        }
    }
}

@Composable
private fun WidgetAssistantPicker(
    title: String,
    initialSelectedId: String,
    initialMode: WidgetChatPreviewMode?,
    onCancel: () -> Unit,
    onAssistantSelected: (String, WidgetChatPreviewMode?) -> Unit,
) {
    val repository: AssistantRepository = koinInject()
    val records: List<AssistantEntity>? by repository.observeAll.collectAsStateWithLifecycle(initialValue = null)
    val assistants = remember(records) { records?.filter(AssistantEntity::enabled) }
    var selectedId by rememberSaveable { mutableStateOf(initialSelectedId) }
    var mode by rememberSaveable { mutableStateOf(initialMode) }
    val selected = assistants?.firstOrNull { it.id == selectedId }
    MusePageScaffold(
        topBar = { MuseTopBar(title, onBack = onCancel) },
        bottomBar = {
            MuseCapsuleButton(
                text = stringResource(R.string.common_confirm),
                onClick = { selected?.let { onAssistantSelected(it.id, mode) } },
                enabled = selected != null,
                modifier = Modifier.navigationBarsPadding().padding(MuseSpacing.lg),
            )
        },
    ) { padding ->
        val options = assistants
        if (options.isNullOrEmpty()) {
            Box(Modifier.fillMaxSize().padding(padding), contentAlignment = Alignment.Center) {
                if (options == null) {
                    CircularProgressIndicator()
                } else {
                    Text(stringResource(R.string.chat_switch_assistant_empty), style = MaterialTheme.typography.bodyMedium)
                }
            }
        } else {
            LazyColumn(
                modifier = Modifier.fillMaxSize().padding(padding).selectableGroup(),
                contentPadding = PaddingValues(horizontal = MuseSpacing.lg),
            ) {
                if (initialMode != null) {
                    item {
                        Column(Modifier.selectableGroup()) {
                            Text(stringResource(R.string.ux89_widget_display), style = MaterialTheme.typography.titleSmall)
                            WidgetPickerOption(stringResource(R.string.ux89_widget_name_only), mode == WidgetChatPreviewMode.NAME_ONLY) {
                                mode = WidgetChatPreviewMode.NAME_ONLY
                            }
                            WidgetPickerOption(
                                stringResource(R.string.ux89_widget_recent_reply),
                                mode == WidgetChatPreviewMode.RECENT_REPLY,
                            ) {
                                mode = WidgetChatPreviewMode.RECENT_REPLY
                            }
                        }
                    }
                }
                items(options, key = { it.id }) { assistant ->
                    WidgetPickerOption(
                        label = assistant.name.ifBlank { stringResource(R.string.chat_delegate_unnamed_assistant) },
                        checked = selectedId == assistant.id,
                    ) {
                        selectedId = assistant.id
                    }
                }
            }
        }
    }
}

@Composable
private fun WidgetPickerOption(label: String, checked: Boolean, onClick: () -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth()
            .heightIn(min = MuseIconSizes.touchTarget)
            .selectable(checked, role = Role.RadioButton, onClick = onClick)
            .padding(vertical = MuseSpacing.sm),
        horizontalArrangement = Arrangement.spacedBy(MuseSpacing.md),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        MuseRadioIndicator(checked)
        Text(label, style = MaterialTheme.typography.bodyLarge)
    }
}
