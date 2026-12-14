package io.zer0.muse.data

import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.longPreferencesKey
import io.zer0.common.Logger
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import java.io.IOException
import java.time.LocalDate

internal class AcquaintanceDatesStore(private val settings: CoordinatedSettingsStore) {
    fun observe(owner: AcquaintanceOwner): Flow<Long?> {
        val key = longPreferencesKey(owner.preferenceName)
        return settings.data.map { it[key] }.distinctUntilChanged().catch { error ->
            if (error !is IOException) throw error
            Logger.w("AcquaintanceDates", "Could not read the saved date", error)
            emit(null)
        }
    }

    suspend fun save(owner: AcquaintanceOwner, date: LocalDate?, today: LocalDate = LocalDate.now()): Boolean {
        if (date != null && date > today) return false
        val key = longPreferencesKey(owner.preferenceName)
        settings.edit { preferences ->
            if (date == null) preferences.remove(key) else preferences[key] = date.toEpochDay()
        }
        return true
    }
}
