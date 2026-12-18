package io.zer0.muse.widget

import android.content.Context
import android.content.Intent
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
import io.zer0.muse.transformer.InternalMarkupSanitizer
import io.zer0.muse.ui.theme.MuseDateFormats
import io.zer0.muse.ui.theme.MuseIconSizes
import io.zer0.muse.ui.theme.MuseSpacing
import io.zer0.muse.ui.theme.MuseTypography
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class MuseChatWidget : GlanceAppWidget() {

    override val sizeMode: SizeMode = SizeMode.Exact

    @OptIn(ExperimentalCoroutinesApi::class)
    override suspend fun provideGlance(context: Context, id: GlanceId) {
        val widgetId = GlanceAppWidgetManager(context).getAppWidgetId(id)
        val slot = WidgetAssistantSlot.CHAT
        val unavailable = context.getString(R.string.ux89_widget_unavailable)
        val unnamed = context.getString(R.string.chat_delegate_unnamed_assistant)
        val noReply = context.getString(R.string.ux89_widget_no_reply)
        val initial = ChatWidgetData(unavailable)
        val replies = slot.observeChatConfig(context, widgetId).flatMapLatest { config ->
            flow {
                emit(initial)
                val db = MuseDb.get(context)
                val assistants = db.assistantDao().observeById(config.assistantId)
                val previews = when (config.mode) {
                    WidgetChatPreviewMode.NAME_ONLY -> flowOf(null)
                    WidgetChatPreviewMode.RECENT_REPLY -> db.messageDao().observeWidgetReply(config.assistantId, PREVIEW_SCAN_LEN)
                }
                emitAll(
                    assistants.combine(previews) { assistant, reply ->
                        if (assistant == null || !assistant.enabled) return@combine initial
                        val name = assistant.name.ifBlank { unnamed }
                        val preview = reply?.preview?.let(InternalMarkupSanitizer::exportContent)
                            ?.take(MAX_PREVIEW_LEN)?.takeIf(String::isNotBlank)
                        val target = if (reply != null && preview != null) WidgetChatReplyTarget(reply.sessionId, reply.messageId) else null
                        ChatWidgetData(
                            title = name,
                            assistantId = assistant.id,
                            reply = target,
                            preview = when (config.mode) {
                                WidgetChatPreviewMode.NAME_ONLY -> null
                                WidgetChatPreviewMode.RECENT_REPLY -> preview ?: noReply
                            },
                            updatedAt = if (target != null) reply?.createdAt else null,
                        )
                    },
                )
            }.catch { error ->
                Logger.w("MuseChatWidget", "读取组件内容失败", error)
                emit(initial)
            }
        }.distinctUntilChanged()
        provideContent {
            val data by replies.collectAsState(initial)
            MuseChatWidgetContent(data, buildActionParams(widgetId, data))
        }
    }

    override suspend fun onDelete(context: Context, glanceId: GlanceId) {
        WidgetAssistantSlot.CHAT.clear(context, GlanceAppWidgetManager(context).getAppWidgetId(glanceId))
    }

    private fun buildActionParams(widgetId: Int, data: ChatWidgetData): ActionParameters? = data.assistantId?.let { assistantId ->
        val keys = listOf(
            WidgetChatRequest.ActionKey to WidgetChatRequest.ACTION,
            WidgetChatRequest.WidgetIdKey to widgetId,
            WidgetChatRequest.AssistantIdKey to assistantId,
        )
        val replyKeys = data.reply?.let { reply ->
            listOf(WidgetChatRequest.SessionIdKey to reply.sessionId, WidgetChatRequest.MessageIdKey to reply.messageId)
        }.orEmpty()
        actionParametersOf(*(keys + replyKeys).toTypedArray())
    }

    private companion object {
        const val MAX_PREVIEW_LEN = 100
        const val PREVIEW_SCAN_LEN = 512
    }
}

private data class ChatWidgetData(
    val title: String,
    val assistantId: String? = null,
    val reply: WidgetChatReplyTarget? = null,
    val preview: String? = null,
    val updatedAt: Long? = null,
)

@Composable
private fun MuseChatWidgetContent(data: ChatWidgetData, params: ActionParameters?) {
    val tall = LocalSize.current.height >= MuseIconSizes.touchTarget * 2
    GlanceTheme {
        Column(
            modifier = GlanceModifier
                .fillMaxSize()
                .background(GlanceTheme.colors.widgetBackground)
                .padding(if (tall) MuseSpacing.md else MuseSpacing.sm)
                .then(if (params != null) GlanceModifier.clickable(actionStartActivity<MainActivity>(params)) else GlanceModifier),
        ) {
            Text(
                text = data.title,
                style = TextStyle(
                    color = GlanceTheme.colors.onSurface,
                    fontSize = MuseTypography.bodyMedium.fontSize,
                ),
                maxLines = if (data.preview == null) 2 else 1,
            )
            if (data.preview != null) {
                Text(
                    text = data.preview,
                    style = TextStyle(color = GlanceTheme.colors.onSurface, fontSize = MuseTypography.bodyMedium.fontSize),
                    maxLines = if (tall) 2 else 1,
                )
            }
            if (tall && data.updatedAt != null && data.updatedAt > 0L) {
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

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_MY_PACKAGE_REPLACED) {
            super.onReceive(context, intent)
            return
        }
        val pending = goAsync()
        CoroutineScope(Dispatchers.Default).launch {
            try {
                MuseWidgetRefresher.refreshChatWidget(context.applicationContext)
            } finally {
                pending.finish()
            }
        }
    }
}
