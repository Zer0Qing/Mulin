package io.zer0.muse.widget

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.glance.ColorFilter
import androidx.glance.GlanceId
import androidx.glance.GlanceModifier
import androidx.glance.GlanceTheme
import androidx.glance.Image
import androidx.glance.ImageProvider
import androidx.glance.LocalContext
import androidx.glance.LocalSize
import androidx.glance.action.Action
import androidx.glance.action.ActionParameters
import androidx.glance.action.actionParametersOf
import androidx.glance.action.actionStartActivity
import androidx.glance.action.clickable
import androidx.glance.appwidget.GlanceAppWidget
import androidx.glance.appwidget.GlanceAppWidgetManager
import androidx.glance.appwidget.GlanceAppWidgetReceiver
import androidx.glance.appwidget.SizeMode
import androidx.glance.appwidget.provideContent
import androidx.glance.background
import androidx.glance.layout.Alignment
import androidx.glance.layout.Box
import androidx.glance.layout.Column
import androidx.glance.layout.Row
import androidx.glance.layout.fillMaxHeight
import androidx.glance.layout.fillMaxSize
import androidx.glance.layout.fillMaxWidth
import androidx.glance.layout.padding
import androidx.glance.layout.size
import androidx.glance.text.FontWeight
import androidx.glance.text.Text
import androidx.glance.text.TextAlign
import androidx.glance.text.TextStyle
import io.zer0.common.Logger
import io.zer0.muse.MainActivity
import io.zer0.muse.R
import io.zer0.muse.intent.ShareIntentHandler
import io.zer0.muse.quicktask.QuickTaskActivity
import io.zer0.muse.quicktask.QuickTaskStore
import io.zer0.muse.quicktask.QuickTaskTemplate
import io.zer0.muse.ui.theme.MuseIconSizes
import io.zer0.muse.ui.theme.MuseSpacing
import io.zer0.muse.ui.theme.MuseTypography
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map

class MuseQuickWidget : GlanceAppWidget() {

    override val sizeMode: SizeMode = SizeMode.Exact

    override suspend fun provideGlance(context: Context, id: GlanceId) {
        val widgetId = GlanceAppWidgetManager(context).getAppWidgetId(id)
        val slot = WidgetAssistantSlot.QUICK
        val initialAssistant = slot.read(context, widgetId)
        val selectedAssistant = slot.observe(context, widgetId)
        val selectedTemplate = QuickTaskStore(context).library.map { library ->
            library.templates.firstOrNull { it.id == library.widgetTemplateId }
        }.catch { error ->
            Logger.w("MuseQuickWidget", "读取任务模板失败", error)
            emit(null)
        }.distinctUntilChanged()
        val initialTemplate = selectedTemplate.first()
        provideContent {
            val template by selectedTemplate.collectAsState(initialTemplate)
            val assistantId by selectedAssistant.collectAsState(initialAssistant)
            MuseQuickWidgetContent(assistantId, template)
        }
    }

    override suspend fun onDelete(context: Context, glanceId: GlanceId) {
        WidgetAssistantSlot.QUICK.clear(context, GlanceAppWidgetManager(context).getAppWidgetId(glanceId))
    }
}

@Composable
private fun MuseQuickWidgetContent(assistantId: String, template: QuickTaskTemplate?) {
    val context = LocalContext.current
    val actions = buildList {
        if (template != null) {
            add(
                WidgetQuickAction(
                    template.name,
                    R.drawable.onboarding_mulin_mark,
                    actionStartActivity<QuickTaskActivity>(
                        actionParametersOf(WidgetTemplateIdKey to template.id),
                    ),
                ),
            )
        }
        add(
            WidgetQuickAction(
                context.getString(R.string.widget_new_session),
                R.drawable.ic_shortcut_note,
                actionStartActivity<MainActivity>(
                    actionParametersOf(
                        WidgetActionKey to ShareIntentHandler.WIDGET_ACTION_NEW_SESSION,
                        WidgetAssistantIdKey to assistantId,
                    ),
                ),
            ),
        )
        add(
            WidgetQuickAction(
                context.getString(R.string.widget_quick_ask),
                R.drawable.ic_shortcut_note,
                actionStartActivity<MainActivity>(
                    actionParametersOf(
                        WidgetActionKey to ShareIntentHandler.WIDGET_ACTION_QUICK_ASK,
                        WidgetAssistantIdKey to assistantId,
                    ),
                ),
            ),
        )
        add(
            WidgetQuickAction(
                context.getString(R.string.widget_recent_sessions),
                R.drawable.ic_shortcut_chat,
                actionStartActivity<MainActivity>(
                    actionParametersOf(WidgetActionKey to ShareIntentHandler.WIDGET_ACTION_OPEN_CHATS),
                ),
            ),
        )
        add(
            WidgetQuickAction(
                context.getString(R.string.widget_voice_input),
                R.drawable.ic_shortcut_mic,
                actionStartActivity<MainActivity>(
                    actionParametersOf(
                        WidgetActionKey to ShareIntentHandler.WIDGET_ACTION_VOICE_INPUT,
                        WidgetAssistantIdKey to assistantId,
                    ),
                ),
            ),
        )
    }
    val size = LocalSize.current
    val rows = actions.chunked(if (size.height >= MuseIconSizes.touchTarget * 2) 2 else actions.size)
    val fontScale = context.resources.configuration.fontScale
    GlanceTheme {
        Column(GlanceModifier.fillMaxSize().background(GlanceTheme.colors.widgetBackground)) {
            rows.forEach { row ->
                Row(GlanceModifier.fillMaxWidth().defaultWeight()) {
                    row.forEach { item ->
                        Box(
                            modifier = GlanceModifier.fillMaxHeight().defaultWeight().clickable(item.action)
                                .padding(horizontal = MuseSpacing.xs),
                            contentAlignment = Alignment.Center,
                        ) {
                            if (useQuickWidgetIcons(size.width, row.size, fontScale)) {
                                Image(
                                    provider = ImageProvider(item.icon),
                                    contentDescription = item.label,
                                    modifier = GlanceModifier.size(MuseIconSizes.icon),
                                    colorFilter = ColorFilter.tint(GlanceTheme.colors.onSurface),
                                )
                            } else {
                                Text(
                                    text = item.label,
                                    maxLines = 2,
                                    style = TextStyle(
                                        color = GlanceTheme.colors.onSurface,
                                        fontSize = MuseTypography.labelMedium.fontSize,
                                        fontWeight = FontWeight.Medium,
                                        textAlign = TextAlign.Center,
                                    ),
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

internal fun useQuickWidgetIcons(width: androidx.compose.ui.unit.Dp, count: Int, fontScale: Float): Boolean =
    width < MuseIconSizes.touchTarget * 2 * count * fontScale.coerceAtLeast(1f)

private data class WidgetQuickAction(val label: String, val icon: Int, val action: Action)

class MuseQuickWidgetReceiver : GlanceAppWidgetReceiver() {
    override val glanceAppWidget: GlanceAppWidget = MuseQuickWidget()
}

private val WidgetActionKey =
    ActionParameters.Key<String>(ShareIntentHandler.EXTRA_WIDGET_ACTION)

private val WidgetAssistantIdKey =
    ActionParameters.Key<String>(ShareIntentHandler.EXTRA_WIDGET_ASSISTANT_ID)

private val WidgetTemplateIdKey =
    ActionParameters.Key<String>(QuickTaskActivity.EXTRA_TEMPLATE_ID)
