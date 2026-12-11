package io.zer0.muse.widget

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.glance.GlanceId
import androidx.glance.GlanceModifier
import androidx.glance.GlanceTheme
import androidx.glance.LocalSize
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
import androidx.glance.layout.Column
import androidx.glance.layout.Spacer
import androidx.glance.layout.fillMaxSize
import androidx.glance.layout.height
import androidx.glance.layout.padding
import androidx.glance.text.Text
import androidx.glance.text.TextStyle
import io.zer0.common.Logger
import io.zer0.muse.MainActivity
import io.zer0.muse.R
import io.zer0.muse.data.session.MuseDb
import io.zer0.muse.intent.ShareIntentHandler
import io.zer0.muse.ui.theme.MuseDateFormats
import io.zer0.muse.ui.theme.MuseIconSizes
import io.zer0.muse.ui.theme.MuseSpacing
import io.zer0.muse.ui.theme.MuseTypography
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class MuseChatWidget : GlanceAppWidget() {

    override val sizeMode: SizeMode = SizeMode.Exact

    @OptIn(ExperimentalCoroutinesApi::class)
    override suspend fun provideGlance(context: Context, id: GlanceId) {
        val widgetId = GlanceAppWidgetManager(context).getAppWidgetId(id)
        val slot = WidgetAssistantSlot.CHAT
        val noReply = context.getString(R.string.widget_chat_no_content)
        val initial = ChatWidgetData(slot.read(context, widgetId), null, noReply, 0)
        val replies = slot.observe(context, widgetId).flatMapLatest { assistantId ->
            val fallback = ChatWidgetData(assistantId, null, noReply, 0)
            flow {
                emit(fallback)
                emitAll(MuseDb.get(context).messageDao().observeWidgetReply(assistantId, MAX_PREVIEW_LEN).map { message ->
                    if (message == null) fallback else ChatWidgetData(
                        assistantId = assistantId,
                        sessionId = message.sessionId,
                        preview = message.preview,
                        updatedAt = message.createdAt,
                    )
                })
            }.catch { error ->
                Logger.w("MuseChatWidget", "读取助手最近回复失败", error)
                emit(fallback)
            }
        }.distinctUntilChanged()
        provideContent {
            val data by replies.collectAsState(initial)
            MuseChatWidgetContent(data, buildActionParams(data.sessionId, data.assistantId))
        }
    }

    override suspend fun onDelete(context: Context, glanceId: GlanceId) {
        WidgetAssistantSlot.CHAT.clear(context, GlanceAppWidgetManager(context).getAppWidgetId(glanceId))
    }

    private fun buildActionParams(sessionId: String?, assistantId: String): ActionParameters {
        return if (sessionId != null) {
            actionParametersOf(
                WidgetActionKey to ShareIntentHandler.WIDGET_ACTION_OPEN_SESSION,
                WidgetSessionIdKey to sessionId,
            )
        } else {
            // 没有历史消息时新建会话,但仍要带上是哪个助手 —— 否则点开就退回全局默认助手。
            actionParametersOf(
                WidgetActionKey to ShareIntentHandler.WIDGET_ACTION_NEW_SESSION,
                WidgetAssistantIdKey to assistantId,
            )
        }
    }

    private companion object {
        const val MAX_PREVIEW_LEN = 100
    }
}

private data class ChatWidgetData(
    val assistantId: String,
    val sessionId: String?,
    val preview: String,
    val updatedAt: Long,
)

@Composable
private fun MuseChatWidgetContent(data: ChatWidgetData, params: ActionParameters) {
    val tall = LocalSize.current.height >= MuseIconSizes.touchTarget * 2
    GlanceTheme {
        Column(
            modifier = GlanceModifier
                .fillMaxSize()
                .background(GlanceTheme.colors.widgetBackground)
                .padding(if (tall) MuseSpacing.md else MuseSpacing.sm)
                .clickable(actionStartActivity<MainActivity>(params)),
        ) {
            Text(
                text = data.preview,
                style = TextStyle(
                    color = GlanceTheme.colors.onSurface,
                    fontSize = MuseTypography.bodyMedium.fontSize,
                ),
                maxLines = if (tall) 3 else 2,
            )
            if (tall && data.updatedAt > 0L) {
                Spacer(GlanceModifier.height(MuseSpacing.xs))
                Text(
                    text = formatTime(data.updatedAt),
                    style = TextStyle(
                        color = GlanceTheme.colors.onSurfaceVariant,
                        fontSize = MuseTypography.labelSmall.fontSize,
                    ),
                    maxLines = 1,
                )
            }
        }
    }
}

private fun formatTime(timestamp: Long): String {
    if (timestamp <= 0L) return ""
    val sdf = SimpleDateFormat(MuseDateFormats.DATE_TIME_FULL, Locale.getDefault())
    return sdf.format(Date(timestamp))
}

class MuseChatWidgetReceiver : GlanceAppWidgetReceiver() {
    override val glanceAppWidget: GlanceAppWidget = MuseChatWidget()
}

private val WidgetActionKey =
    ActionParameters.Key<String>(ShareIntentHandler.EXTRA_WIDGET_ACTION)

private val WidgetSessionIdKey =
    ActionParameters.Key<String>(ShareIntentHandler.EXTRA_WIDGET_SESSION_ID)

private val WidgetAssistantIdKey =
    ActionParameters.Key<String>(ShareIntentHandler.EXTRA_WIDGET_ASSISTANT_ID)
