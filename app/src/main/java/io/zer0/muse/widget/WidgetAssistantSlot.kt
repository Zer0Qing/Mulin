package io.zer0.muse.widget

import android.content.Context
import android.content.SharedPreferences
import androidx.annotation.StringRes
import androidx.glance.appwidget.GlanceAppWidgetReceiver
import io.zer0.muse.R
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.distinctUntilChanged

internal enum class WidgetAssistantSlot(
    private val keyPrefix: String,
    val provider: Class<out GlanceAppWidgetReceiver>,
    @StringRes val title: Int,
) {
    QUICK("quick_widget_assistant_", MuseQuickWidgetReceiver::class.java, R.string.widget_quick_pick_assistant),
    CHAT("chat_widget_assistant_", MuseChatWidgetReceiver::class.java, R.string.widget_chat_pick_assistant);

    private fun prefs(context: Context) = context.getSharedPreferences("muse_widget_prefs", Context.MODE_PRIVATE)

    fun read(context: Context, widgetId: Int): String = prefs(context).getString("$keyPrefix$widgetId", null) ?: "default"

    fun save(context: Context, widgetId: Int, assistantId: String) {
        prefs(context).edit().putString("$keyPrefix$widgetId", assistantId).apply()
    }

    fun clear(context: Context, widgetId: Int) {
        val edit = prefs(context).edit().remove("$keyPrefix$widgetId")
        if (this == CHAT) edit.remove(chatPreviewKey(widgetId))
        edit.apply()
    }

    fun readChatConfig(context: Context, widgetId: Int): WidgetChatConfig {
        val preferences = prefs(context).all
        return WidgetChatConfig(
            assistantId = preferences["$keyPrefix$widgetId"] as? String ?: "default",
            mode = WidgetChatPreviewMode.fromPreference(preferences[chatPreviewKey(widgetId)] as? String),
        )
    }

    fun saveChatConfig(context: Context, widgetId: Int, config: WidgetChatConfig) {
        prefs(context).edit()
            .putString("$keyPrefix$widgetId", config.assistantId)
            .putString(chatPreviewKey(widgetId), config.mode.preferenceValue)
            .apply()
    }

    fun observeChatConfig(context: Context, widgetId: Int) = callbackFlow {
        val preferences = prefs(context)
        val assistantKey = "$keyPrefix$widgetId"
        val previewKey = chatPreviewKey(widgetId)
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, changedKey ->
            if (changedKey == assistantKey || changedKey == previewKey || changedKey == null) {
                trySend(readChatConfig(context, widgetId))
            }
        }
        preferences.registerOnSharedPreferenceChangeListener(listener)
        trySend(readChatConfig(context, widgetId))
        awaitClose { preferences.unregisterOnSharedPreferenceChangeListener(listener) }
    }.distinctUntilChanged()

    private fun chatPreviewKey(widgetId: Int) = "chat_widget_preview_$widgetId"

    fun observe(context: Context, widgetId: Int) = callbackFlow {
        val preferences = prefs(context)
        val key = "$keyPrefix$widgetId"
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, changedKey ->
            if (changedKey == key || changedKey == null) trySend(read(context, widgetId))
        }
        preferences.registerOnSharedPreferenceChangeListener(listener)
        trySend(read(context, widgetId))
        awaitClose { preferences.unregisterOnSharedPreferenceChangeListener(listener) }
    }.distinctUntilChanged()
}
