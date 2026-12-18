package io.zer0.muse.data.assistant

import android.content.Context
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

internal const val ASSISTANT_OPENING_MAX_LENGTH = 1000

internal data class AssistantOpening(val text: String = "", val visible: Boolean = true) {
    val visibleText: String? get() = text.takeIf { visible && it.isNotBlank() }
}

internal data class AssistantOpeningOwner(val id: String, val createdAt: Long)

internal val AssistantEntity.openingOwner: AssistantOpeningOwner
    get() = AssistantOpeningOwner(id, createdAt)

private val Context.assistantOpenings by preferencesDataStore(name = "muse_assistant_openings")

internal class AssistantOpeningStore(context: Context) {
    private val store = context.applicationContext.assistantOpenings

    fun observe(owner: AssistantOpeningOwner): Flow<AssistantOpening> =
        store.data.map { read(it, owner) }.distinctUntilChanged()

    suspend fun save(owner: AssistantOpeningOwner, expected: AssistantOpening, replacement: AssistantOpening): Boolean {
        require(replacement.text.length <= ASSISTANT_OPENING_MAX_LENGTH)
        var saved = false
        store.edit { prefs ->
            if (read(prefs, owner) != expected) return@edit
            val text = textKey(owner)
            val visible = visibleKey(owner)
            if (replacement.text.isEmpty()) prefs.remove(text) else prefs[text] = replacement.text
            if (replacement.visible) prefs.remove(visible) else prefs[visible] = false
            saved = true
        }
        return saved
    }

    suspend fun delete(owner: AssistantOpeningOwner) {
        store.edit {
            it.remove(textKey(owner))
            it.remove(visibleKey(owner))
        }
    }

    private fun read(prefs: Preferences, owner: AssistantOpeningOwner): AssistantOpening =
        AssistantOpening(prefs[textKey(owner)].orEmpty(), prefs[visibleKey(owner)] ?: true)

    private fun textKey(owner: AssistantOpeningOwner) = stringPreferencesKey("text/${owner.createdAt}/${owner.id}")

    private fun visibleKey(owner: AssistantOpeningOwner) = booleanPreferencesKey("visible/${owner.createdAt}/${owner.id}")
}
