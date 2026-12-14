package io.zer0.muse.data.quickmsg

import android.content.Context
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringSetPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import io.zer0.common.ProcessWriteGate
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

private val Context.quickMessagePinData by preferencesDataStore(name = "mulin_quick_message_pins")

internal class QuickMessagePins(context: Context) {
    private val store = context.applicationContext.quickMessagePinData
    private val pinnedEntries = stringSetPreferencesKey("entries")

    val pins = store.data.map { it[pinnedEntries].orEmpty() }.distinctUntilChanged()

    suspend fun setPinned(entry: QuickMessageEntity, pinned: Boolean, generation: Long) {
        store.edit { prefs ->
            check(!ProcessWriteGate.restoring && ProcessWriteGate.generation == generation)
            val current = prefs[pinnedEntries].orEmpty()
            val key = entry.pinKey
            val updated = if (pinned) current + key else current - key
            if (updated.isEmpty()) {
                prefs.remove(pinnedEntries)
            } else {
                prefs[pinnedEntries] = updated
            }
        }
    }
}

internal val QuickMessageEntity.pinKey: String
    get() = "$createdAt:$id"

internal fun List<QuickMessageEntity>.withQuickMessagePins(pins: Set<String>): List<QuickMessageEntity> =
    sortedByDescending { it.pinKey in pins }
