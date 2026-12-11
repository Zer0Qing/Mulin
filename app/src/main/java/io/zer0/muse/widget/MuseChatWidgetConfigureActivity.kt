package io.zer0.muse.widget

import android.app.Activity
import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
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
import io.zer0.muse.data.assistant.AssistantEntity
import io.zer0.muse.data.assistant.AssistantRepository
import io.zer0.muse.ui.common.form.MuseCapsuleButton
import io.zer0.muse.ui.common.form.MuseRadioIndicator
import io.zer0.muse.ui.common.navigation.MuseTopBar
import io.zer0.muse.ui.common.surface.MusePageScaffold
import io.zer0.muse.ui.theme.MuseIconSizes
import io.zer0.muse.ui.theme.MuseSpacing
import io.zer0.muse.ui.theme.MuseTheme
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
        val initialSelectedId = slot.read(this, widgetId)
        enableEdgeToEdge()
        setContent {
            MuseTheme {
                WidgetAssistantPicker(stringResource(slot.title), initialSelectedId, ::finish) { assistantId ->
                    if (manager.getAppWidgetInfo(widgetId)?.provider == provider) {
                        slot.save(this, widgetId, assistantId)
                        sendBroadcast(Intent(AppWidgetManager.ACTION_APPWIDGET_UPDATE).setComponent(provider).apply {
                            putExtra(AppWidgetManager.EXTRA_APPWIDGET_IDS, intArrayOf(widgetId))
                        })
                        setResult(Activity.RESULT_OK, result)
                    }
                    finish()
                }
            }
        }
    }
}

@Composable
private fun WidgetAssistantPicker(
    title: String,
    initialSelectedId: String,
    onCancel: () -> Unit,
    onAssistantSelected: (String) -> Unit,
) {
    val repository: AssistantRepository = koinInject()
    val records: List<AssistantEntity>? by repository.observeAll.collectAsStateWithLifecycle(initialValue = null)
    val assistants = remember(records) { records?.filter(AssistantEntity::enabled) }
    var selectedId by rememberSaveable { mutableStateOf(initialSelectedId) }
    val selected = assistants?.firstOrNull { it.id == selectedId }
    MusePageScaffold(
        topBar = { MuseTopBar(title, onBack = onCancel) },
        bottomBar = {
            MuseCapsuleButton(
                text = stringResource(R.string.common_confirm),
                onClick = { selected?.let { onAssistantSelected(it.id) } },
                enabled = selected != null,
                modifier = Modifier.navigationBarsPadding().padding(MuseSpacing.lg),
            )
        },
    ) { padding ->
        val options = assistants
        if (options.isNullOrEmpty()) {
            Box(Modifier.fillMaxSize().padding(padding), contentAlignment = Alignment.Center) {
                if (options == null) CircularProgressIndicator()
                else Text(stringResource(R.string.chat_switch_assistant_empty), style = MaterialTheme.typography.bodyMedium)
            }
        } else {
            LazyColumn(
                modifier = Modifier.fillMaxSize().padding(padding).selectableGroup(),
                contentPadding = PaddingValues(horizontal = MuseSpacing.lg),
            ) {
                items(options, key = { it.id }) { assistant ->
                    val checked = selectedId == assistant.id
                    Row(
                        modifier = Modifier.fillMaxWidth()
                            .heightIn(min = MuseIconSizes.touchTarget)
                            .selectable(checked, role = Role.RadioButton) { selectedId = assistant.id }
                            .padding(vertical = MuseSpacing.sm),
                        horizontalArrangement = Arrangement.spacedBy(MuseSpacing.md),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        MuseRadioIndicator(checked)
                        Text(
                            assistant.name.ifBlank { stringResource(R.string.chat_delegate_unnamed_assistant) },
                            style = MaterialTheme.typography.bodyLarge,
                        )
                    }
                }
            }
        }
    }
}
