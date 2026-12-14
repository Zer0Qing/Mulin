package io.zer0.muse.data

import android.content.Context
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import io.zer0.common.AppJson
import io.zer0.common.ProcessWriteGate
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import java.util.UUID

/**
 * 用户偏好学习 —— 把「别用空泛鼓励」「别列三点总结」这类习惯沉淀成硬约束。
 *
 * ## 为什么单独存，而不是塞进 ChatPreferences
 *
 * ChatPreferences 是一组**固定字段**的显示/行为开关，加一条新偏好就要改数据类、
 * 改迁移、改设置页三处。而偏好是**开放集合**：用户会不断说「以后别…」，
 * 数量不可预知，内容也不适合做 UI 开关。所以存成列表。
 *
 * ## 生效方式：注入提示词，且标为「用户明确要求」
 *
 * 只写进系统提示词还不够 —— 模型会把偏好当成「建议」而非常规。
 * 所以注入时用强约束措辞，并放在人格段之后、工具纪律之前，确保优先级高于一般风格指引。
 *
 * ## 与「记忆」的区别
 *
 * 记忆是模型对用户的观察（可能是错的），偏好是用户**亲口提出**的要求（必须遵守）。
 * 两者混在一起会让模型分不清哪些是事实、哪些是指令，所以分开存。
 */
@Serializable
data class UserPreference(
    /** 稳定 id，用于删除与去重。 */
    val id: String,
    /** 偏好正文，写成祈使句（「回答不要用空泛的鼓励」）。 */
    val rule: String,
    /** 用户原话（便于追溯为什么有这条）。 */
    val source: String = "",
    /** 创建时间。 */
    val createdAt: Long = 0L,
    /** 是否启用 —— 用户可能想临时关掉某条而不删。 */
    val enabled: Boolean = true,
    val history: List<UserPreferenceRevision> = emptyList(),
    val scope: PreferenceScope? = null,
    val priority: PreferencePriority = PreferencePriority.NORMAL,
    val revision: Long = 0L,
)

@Serializable
data class PreferenceScope(val assistantId: String, val spaceId: String) {
    internal fun isValid(): Boolean = assistantId.isNotBlank() && spaceId.isNotBlank()
}

@Serializable
enum class PreferencePriority { HIGH, NORMAL, LOW }

@Serializable
data class UserPreferenceRevision(val rule: String, val source: String, val replacedAt: Long)

enum class PreferenceEditResult { UPDATED, UNCHANGED, DUPLICATE, STALE, INVALID }

/** 派生配置流去重：DataStore.data 只对整份 Preferences 去重，map 后各自去重以抑制无关 key 触发的相同值重复发射。 */
private fun <T> Flow<Preferences>.mapDistinct(transform: suspend (Preferences) -> T): Flow<T> = map(transform).distinctUntilChanged()

class PreferenceStore(private val context: Context) {

    private val store get() = context.museSettingsDataStore

    // 持久化与快照读取共用设置仓库的写锁，让撤回先使已装配的提示词失效。
    @Volatile
    private var promptVersions = emptyMap<PreferenceScope?, Long>()

    /** 全部偏好（含已停用的）。 */
    val preferencesFlow: Flow<List<UserPreference>> = store.data.mapDistinct { prefs ->
        decode(prefs[KEY_PREFERENCES].orEmpty())
    }

    val enabledPreferencesFlow: Flow<List<UserPreference>> = preferencesFlow.map { list ->
        list.filter { it.scope == null && it.enabled && it.rule.isNotBlank() }
    }

    suspend fun add(rule: String, source: String = "", isAuthorized: () -> Boolean = { true }): Boolean =
        insert(rule, source, null, PreferencePriority.NORMAL, isAuthorized) == PreferenceEditResult.UPDATED

    internal suspend fun insert(
        rule: String,
        source: String,
        scope: PreferenceScope?,
        priority: PreferencePriority,
        isAuthorized: () -> Boolean,
    ): PreferenceEditResult {
        val trimmed = rule.trim()
        if (trimmed.isBlank() || scope?.isValid() == false) return PreferenceEditResult.INVALID
        return editPreferences(isAuthorized, PreferenceEditResult.STALE) { current ->
            if (current.any { it.scope == scope && normalize(it.rule) == normalize(trimmed) }) {
                current to PreferenceEditResult.DUPLICATE
            } else {
                current + UserPreference(
                    id = "pref_${UUID.randomUUID()}",
                    rule = trimmed,
                    source = source.trim(),
                    createdAt = System.currentTimeMillis(),
                    scope = scope,
                    priority = priority,
                ) to PreferenceEditResult.UPDATED
            }
        }
    }

    suspend fun replace(
        id: String,
        expectedRule: String,
        rule: String,
        source: String = "",
        isAuthorized: () -> Boolean = { true },
    ): PreferenceEditResult = updateRule(rule, isAuthorized) { current ->
        current.firstOrNull { it.id == id && it.scope == null && it.rule == expectedRule }?.let {
            it to it.copy(rule = rule.trim(), source = source.trim())
        }
    }

    internal suspend fun update(
        expected: UserPreference,
        rule: String,
        scope: PreferenceScope?,
        priority: PreferencePriority,
        isAuthorized: () -> Boolean,
    ): PreferenceEditResult = updateRule(rule, isAuthorized) { current ->
        current.firstOrNull { it == expected }?.let {
            it to it.copy(
                rule = rule.trim(),
                source = if (rule.trim() == it.rule) it.source else "",
                scope = scope,
                priority = priority,
            )
        }
    }

    internal suspend fun restore(
        expected: UserPreference,
        revision: UserPreferenceRevision,
        isAuthorized: () -> Boolean,
    ): PreferenceEditResult = updateRule(revision.rule, isAuthorized) { current ->
        current.firstOrNull { it == expected && revision in it.history }?.let {
            it to it.copy(rule = revision.rule, source = revision.source)
        }
    }

    private suspend fun updateRule(
        rule: String,
        isAuthorized: () -> Boolean,
        resolve: (List<UserPreference>) -> Pair<UserPreference, UserPreference>?,
    ): PreferenceEditResult {
        val trimmed = rule.trim()
        if (trimmed.isBlank() || trimmed.length > MAX_RULE_LENGTH) return PreferenceEditResult.INVALID
        return editPreferences(isAuthorized, PreferenceEditResult.STALE) { current ->
            val (previous, draft) = resolve(current) ?: return@editPreferences current to PreferenceEditResult.STALE
            if (draft.scope?.isValid() == false) return@editPreferences current to PreferenceEditResult.INVALID
            if (draft.copy(source = previous.source) == previous) {
                return@editPreferences current to PreferenceEditResult.UNCHANGED
            }
            if (current.any { it.id != previous.id && it.scope == draft.scope && normalize(it.rule) == normalize(trimmed) }) {
                return@editPreferences current to PreferenceEditResult.DUPLICATE
            }
            val previousVersion = UserPreferenceRevision(previous.rule, previous.source, System.currentTimeMillis())
            val updated = draft.copy(
                history = if (draft.rule != previous.rule) {
                    (previous.history + previousVersion).takeLast(MAX_REVISIONS)
                } else {
                    previous.history
                },
                revision = previous.revision + 1,
            )
            current.map { if (it.id == previous.id) updated else it } to PreferenceEditResult.UPDATED
        }
    }

    suspend fun remove(id: String) {
        editPreferences({ true }, Unit) { current -> current.filterNot { it.id == id } to Unit }
    }

    internal suspend fun remove(expected: UserPreference, isAuthorized: () -> Boolean): Boolean =
        editPreferences(isAuthorized, false) { current -> current.filterNot { it == expected } to (expected in current) }

    suspend fun setEnabled(id: String, enabled: Boolean) {
        editPreferences({ true }, Unit) { current ->
            current.map { it.withEnabled(id, enabled) } to Unit
        }
    }

    internal suspend fun setEnabled(expected: UserPreference, enabled: Boolean, isAuthorized: () -> Boolean): Boolean =
        editPreferences(isAuthorized, false) { current ->
            current.map { if (it == expected) it.withEnabled(expected.id, enabled) else it } to (expected in current)
        }

    private fun UserPreference.withEnabled(id: String, value: Boolean): UserPreference =
        if (this.id == id && enabled != value) copy(enabled = value, revision = revision + 1) else this

    suspend fun clear() {
        store.edit { prefs ->
            invalidatePromptScopes(decode(prefs[KEY_PREFERENCES].orEmpty()), emptyList())
            prefs.remove(KEY_PREFERENCES)
        }
    }

    suspend fun enabledPreferences(): List<UserPreference> = enabledPreferencesFlow.first()

    internal data class PromptSnapshot(val rules: List<UserPreference>, val isCurrent: () -> Boolean)

    internal suspend fun capturePrompt(scope: PreferenceScope?, includeGlobal: Boolean): PromptSnapshot =
        store.withExclusiveWrites {
            val generation = ProcessWriteGate.generation
            val rules = preferencesFlow.first()
                .filter { it.enabled && it.rule.isNotBlank() && (if (it.scope == null) includeGlobal else it.scope == scope) }
                .sortedWith(compareBy<UserPreference> { it.priority }.thenBy { it.scope == null })
                .distinctBy { normalize(it.rule) }
            val versions = rules.map { it.scope }.distinct().associateWith { promptVersions[it] }
            PromptSnapshot(rules) {
                !ProcessWriteGate.restoring && ProcessWriteGate.generation == generation &&
                    versions.all { (capturedScope, version) -> promptVersions[capturedScope] == version }
            }
        }

    private suspend fun <T> editPreferences(
        isAuthorized: () -> Boolean,
        aborted: T,
        transform: (List<UserPreference>) -> Pair<List<UserPreference>, T>,
    ): T {
        val generation = ProcessWriteGate.generation
        var result = aborted
        store.edit { prefs ->
            if (ProcessWriteGate.restoring || ProcessWriteGate.generation != generation || !isAuthorized()) return@edit
            val current = decode(prefs[KEY_PREFERENCES].orEmpty())
            val (next, updatedResult) = transform(current)
            if (next != current) {
                val encoded = AppJson.encodeToString(PREFERENCES_SERIALIZER, next)
                invalidatePromptScopes(current, next)
                prefs[KEY_PREFERENCES] = encoded
            }
            result = updatedResult
        }
        return result
    }

    private fun invalidatePromptScopes(current: List<UserPreference>, next: List<UserPreference>) {
        val remaining = next.associateBy { it.id }
        val affectedScopes = current.asSequence().filter { it.enabled }.filter { old ->
            val updated = remaining[old.id]
            updated == null || !updated.enabled || old.rule != updated.rule ||
                old.scope != updated.scope || old.priority != updated.priority
        }.map { it.scope }.distinct()
        promptVersions = affectedScopes.fold(promptVersions) { versions, scope ->
            versions + (scope to ((versions[scope] ?: 0L) + 1))
        }
    }

    private fun decode(json: String): List<UserPreference> {
        if (json.isBlank()) return emptyList()
        return AppJson.decodeFromString(PREFERENCES_SERIALIZER, json)
    }

    companion object {
        const val MAX_RULE_LENGTH = 200
        private const val MAX_REVISIONS = 20
        private val PREFERENCES_SERIALIZER = ListSerializer(UserPreference.serializer())
        private val KEY_PREFERENCES = stringPreferencesKey("user_preferences")
    }
}

/**
 * 归一化用于去重：去空白、去结尾标点、小写。
 *
 * 不做语义合并 —— 「别用鼓励」和「不要空泛表扬」在代码看来不同，那属于模型判断，
 * 不该由字符串规则硬猜。
 */
private fun normalize(text: String): String =
    text.trim().lowercase().replace(Regex("""\s+"""), "").trimEnd('。', '.', '！', '!', '？', '?')
