package io.zer0.muse.ui.model

import android.content.Context
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import io.zer0.ai.core.ModelReference
import io.zer0.common.AppJson
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable

private val Context.modelPickerDataStore by preferencesDataStore(name = "model_picker_history")

@Serializable
internal data class ModelPickerHistoryEntry(val providerId: String, val modelId: String) {
    init {
        require(providerId.isNotBlank() && modelId.isNotBlank())
    }

    constructor(reference: ModelReference) : this(reference.providerId, reference.modelId)

    fun reference() = ModelReference(providerId, modelId)
}

@Serializable
internal data class ModelPickerHistory(
    val favorites: Set<ModelPickerHistoryEntry> = emptySet(),
    val recent: List<ModelPickerHistoryEntry> = emptyList(),
) {
    fun setFavorite(reference: ModelReference, favorite: Boolean): ModelPickerHistory {
        val entry = ModelPickerHistoryEntry(reference)
        return copy(favorites = if (favorite) favorites + entry else favorites - entry)
    }

    fun removeUnavailable(providers: Map<String, Set<String>>): ModelPickerHistory {
        fun isAvailable(entry: ModelPickerHistoryEntry): Boolean = providers.includesModel(entry.reference())
        return copy(favorites = favorites.filterTo(mutableSetOf(), ::isAvailable), recent = recent.filter(::isAvailable))
    }

    fun recordApplied(reference: ModelReference): ModelPickerHistory {
        val entry = ModelPickerHistoryEntry(reference)
        return copy(recent = (listOf(entry) + recent.filterNot { it == entry }).take(24))
    }
}

internal class ModelPickerHistoryStore(context: Context) {
    private val store = context.applicationContext.modelPickerDataStore
    private val key = stringPreferencesKey("history")

    val history = store.data.map { decode(it[key]) }

    suspend fun setFavorite(reference: ModelReference, favorite: Boolean) = writeLock.withLock {
        if (favorite) require(knownProviders?.includesModel(reference) != false)
        update { it.setFavorite(reference, favorite) }
    }

    suspend fun recordApplied(reference: ModelReference): Unit = writeLock.withLock {
        if (knownProviders?.includesModel(reference) != false) update { it.recordApplied(reference) }
    }

    suspend fun reconcileProviders(providers: Map<String, Set<String>>): Unit = writeLock.withLock {
        if (knownProviders != providers) {
            update { it.removeUnavailable(providers) }
            knownProviders = providers
        }
    }

    private suspend fun update(transform: (ModelPickerHistory) -> ModelPickerHistory) {
        store.edit { prefs ->
            val current = decode(prefs[key])
            val next = transform(current)
            if (next != current) prefs[key] = AppJson.encodeToString(ModelPickerHistory.serializer(), next)
        }
    }

    private fun decode(raw: String?): ModelPickerHistory = if (raw == null) {
        ModelPickerHistory()
    } else {
        AppJson.decodeFromString(ModelPickerHistory.serializer(), raw)
    }

    private companion object {
        val writeLock = Mutex()
        var knownProviders: Map<String, Set<String>>? = null
    }
}

private fun Map<String, Set<String>>.includesModel(reference: ModelReference): Boolean =
    get(reference.providerId)?.let { reference.modelId !in it } == true
