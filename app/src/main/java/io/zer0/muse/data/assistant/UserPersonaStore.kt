package io.zer0.muse.data.assistant

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import io.zer0.common.AppJson
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import java.io.IOException

/**
 * 35: 每助手「用户面具」库。
 *
 * 全局用户画像（[io.zer0.muse.data.SettingsRepository.getUserProfile]）描述"默认的你"；
 * 这里给每个助手单独挑一副面具（RP 场景里对不同助手扮演不同身份）。
 * 库是共享的（一次写好多副），选择是每助手独立的。
 *
 * 存模块自己的 DataStore，不碰 Room schema（交接文档把 DB 迁移列为长期风险）。
 * 读失败/格式不认识时回落"无面具"，绝不抛异常阻塞对话。
 */
@Serializable
data class UserPersona(
    val id: String,
    val name: String,
    val text: String,
)

data class UserPersonaSelection(
    val personas: List<UserPersona> = emptyList(),
    val selected: UserPersona? = null,
)

@Serializable
data class UserPersonaBackup(
    val version: Int,
    val personas: List<UserPersona>,
    val assistantSelections: Map<String, String>,
) {
    internal fun validate() {
        require(version == VERSION) { "不支持的用户面具备份版本" }
        val ids = personas.map { it.id }.toSet()
        require(ids.size == personas.size && ids.none(String::isBlank)) { "用户面具备份包含重复或无效的标识" }
        require(assistantSelections.keys.none(String::isBlank) && assistantSelections.values.all { it in ids }) {
            "用户面具备份包含无效的助手绑定"
        }
    }

    internal companion object {
        const val VERSION = 1
    }
}

interface UserPersonaStore {
    val personasFlow: Flow<List<UserPersona>>

    suspend fun personas(): List<UserPersona>

    suspend fun upsert(persona: UserPersona)

    suspend fun delete(personaId: String)

    /** 某助手当前选中的面具；未选返回 null（用全局画像）。 */
    suspend fun selectedFor(assistantId: String): UserPersona?

    fun observeSelection(assistantId: String): Flow<UserPersonaSelection>

    suspend fun select(assistantId: String, personaId: String?)

    suspend fun backupSnapshot(): UserPersonaBackup

    suspend fun restoreSnapshot(snapshot: UserPersonaBackup, assistantIds: Set<String>)
}

private val Context.userPersonaDataStore: DataStore<Preferences> by preferencesDataStore(name = "user_persona_library")

class DataStoreUserPersonaStore(context: Context) : UserPersonaStore {
    private val dataStore = context.applicationContext.userPersonaDataStore
    private val json = AppJson

    private val preferences: Flow<Preferences> = dataStore.data.catch { t ->
        if (t is IOException) emit(emptyPreferences()) else throw t
    }

    override val personasFlow: Flow<List<UserPersona>> = preferences.map { prefs ->
        decodePersonas(prefs[KEY_PERSONAS])
    }

    override suspend fun personas(): List<UserPersona> = personasFlow.first()

    override suspend fun upsert(persona: UserPersona) {
        dataStore.edit { prefs ->
            val current = decodePersonas(prefs[KEY_PERSONAS]).toMutableList()
            val idx = current.indexOfFirst { it.id == persona.id }
            if (idx >= 0) current[idx] = persona else current.add(persona)
            prefs[KEY_PERSONAS] = json.encodeToString(ListSerializer(UserPersona.serializer()), current)
        }
    }

    override suspend fun delete(personaId: String) {
        dataStore.edit { prefs ->
            val current = decodePersonas(prefs[KEY_PERSONAS]).filterNot { it.id == personaId }
            prefs[KEY_PERSONAS] = json.encodeToString(ListSerializer(UserPersona.serializer()), current)
            // 删掉的面具若正被某助手选中，一并解除选择，避免悬空引用。
            val sel = decodeSelection(prefs[KEY_SELECTION]).filterValues { it != personaId }
            prefs[KEY_SELECTION] = json.encodeToString(MapSerializer(String.serializer(), String.serializer()), sel)
        }
    }

    override suspend fun selectedFor(assistantId: String): UserPersona? = observeSelection(assistantId).first().selected

    override fun observeSelection(assistantId: String): Flow<UserPersonaSelection> = preferences.map { prefs ->
        val personas = decodePersonas(prefs[KEY_PERSONAS])
        val id = decodeSelection(prefs[KEY_SELECTION])[assistantId]
        UserPersonaSelection(personas, personas.firstOrNull { it.id == id })
    }.distinctUntilChanged()

    override suspend fun select(assistantId: String, personaId: String?) {
        dataStore.edit { prefs ->
            if (personaId != null && decodePersonas(prefs[KEY_PERSONAS]).none { it.id == personaId }) return@edit
            val sel = decodeSelection(prefs[KEY_SELECTION]).toMutableMap()
            if (personaId == null) sel.remove(assistantId) else sel[assistantId] = personaId
            prefs[KEY_SELECTION] = json.encodeToString(MapSerializer(String.serializer(), String.serializer()), sel)
        }
    }

    override suspend fun backupSnapshot(): UserPersonaBackup {
        val prefs = dataStore.data.first()
        val personas = prefs[KEY_PERSONAS]?.let { json.decodeFromString(ListSerializer(UserPersona.serializer()), it) }.orEmpty()
        val selections = prefs[KEY_SELECTION]?.let { json.decodeFromString(selectionSerializer, it) }.orEmpty()
        return UserPersonaBackup(UserPersonaBackup.VERSION, personas, selections).also { it.validate() }
    }

    override suspend fun restoreSnapshot(snapshot: UserPersonaBackup, assistantIds: Set<String>) {
        snapshot.validate()
        val selections = snapshot.assistantSelections.filterKeys { it in assistantIds }
        dataStore.edit { prefs ->
            prefs[KEY_PERSONAS] = json.encodeToString(ListSerializer(UserPersona.serializer()), snapshot.personas)
            prefs[KEY_SELECTION] = json.encodeToString(selectionSerializer, selections)
        }
    }

    private fun decodePersonas(raw: String?): List<UserPersona> = if (raw.isNullOrBlank()) {
        emptyList()
    } else {
        runCatching { json.decodeFromString(ListSerializer(UserPersona.serializer()), raw) }.getOrDefault(emptyList())
    }

    private fun decodeSelection(raw: String?): Map<String, String> = if (raw.isNullOrBlank()) {
        emptyMap()
    } else {
        runCatching {
            json.decodeFromString(MapSerializer(String.serializer(), String.serializer()), raw)
        }.getOrDefault(emptyMap())
    }

    private companion object {
        val selectionSerializer = MapSerializer(String.serializer(), String.serializer())
        val KEY_PERSONAS = stringPreferencesKey("personas_json")
        val KEY_SELECTION = stringPreferencesKey("selection_json")
    }
}
