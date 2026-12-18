package io.zer0.muse.widget

import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import androidx.glance.action.ActionParameters
import io.zer0.muse.data.session.MuseDb
import io.zer0.muse.intent.ShareIntentHandler

internal data class WidgetChatRequest(
    val widgetId: Int,
    val assistantId: String?,
    val reply: WidgetChatReplyTarget?,
) {
    companion object {
        const val ACTION = "open_chat_widget"
        private const val EXTRA_ID = "chat_widget_id"
        private const val EXTRA_REPLY = "chat_widget_message_id"

        val ActionKey = ActionParameters.Key<String>(ShareIntentHandler.EXTRA_WIDGET_ACTION)
        val WidgetIdKey = ActionParameters.Key<Int>(EXTRA_ID)
        val AssistantIdKey = ActionParameters.Key<String>(ShareIntentHandler.EXTRA_WIDGET_ASSISTANT_ID)
        val SessionIdKey = ActionParameters.Key<String>(ShareIntentHandler.EXTRA_WIDGET_SESSION_ID)
        val MessageIdKey = ActionParameters.Key<String>(EXTRA_REPLY)

        fun parse(intent: Intent?): WidgetChatRequest? {
            val action = intent?.getStringExtra(ShareIntentHandler.EXTRA_WIDGET_ACTION) ?: return null
            if (action == ShareIntentHandler.WIDGET_ACTION_OPEN_SESSION) {
                // A cached action from an older install cannot prove which assistant the widget was bound to.
                return WidgetChatRequest(AppWidgetManager.INVALID_APPWIDGET_ID, null, null)
            }
            if (action != ACTION) return null
            val sessionId = intent.getStringExtra(ShareIntentHandler.EXTRA_WIDGET_SESSION_ID)?.takeIf(String::isNotBlank)
            val messageId = intent.getStringExtra(EXTRA_REPLY)?.takeIf(String::isNotBlank)
            return WidgetChatRequest(
                widgetId = intent.getIntExtra(EXTRA_ID, AppWidgetManager.INVALID_APPWIDGET_ID),
                assistantId = intent.getStringExtra(ShareIntentHandler.EXTRA_WIDGET_ASSISTANT_ID)?.takeIf(String::isNotBlank),
                reply = if (sessionId != null && messageId != null) WidgetChatReplyTarget(sessionId, messageId) else null,
            )
        }
    }
}

internal suspend fun resolveWidgetChatClick(context: Context, request: WidgetChatRequest): WidgetChatClickTarget? {
    val manager = AppWidgetManager.getInstance(context)
    val slot = WidgetAssistantSlot.CHAT
    if (request.widgetId == AppWidgetManager.INVALID_APPWIDGET_ID ||
        manager.getAppWidgetInfo(request.widgetId)?.provider != ComponentName(context, slot.provider)
    ) {
        return null
    }
    val config = slot.readChatConfig(context, request.widgetId)
    val db = MuseDb.get(context)
    if (db.assistantDao().getById(config.assistantId)?.enabled != true) return null
    val result = resolveWidgetChatTarget(config, request.assistantId, request.reply) { reply ->
        db.messageDao().getWidgetConversation(config.assistantId, reply.sessionId, reply.messageId) != null
    }
    return if (slot.readChatConfig(context, request.widgetId) == config) result else null
}
