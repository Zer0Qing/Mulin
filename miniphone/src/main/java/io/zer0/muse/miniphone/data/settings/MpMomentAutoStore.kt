package io.zer0.muse.miniphone.data.settings

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.withLock
import java.io.IOException

/** 用户可配的静默时段:起点(含)到终点(不含),支持跨零点。 */
data class MpMomentQuietHours(
    val startHour: Int = 22,
    val endHour: Int = 8,
) {
    /** 把外部写进来的小时收敛到 0..23,避免一格脏数据让整轮调度失效。 */
    fun normalized(): MpMomentQuietHours = MpMomentQuietHours(
        startHour = startHour.coerceIn(0, 23),
        endHour = endHour.coerceIn(0, 23),
    )
}

/**
 * 模块级后台设置:自动发朋友圈的开关与上一次生成时间,以及角色主动私信的开关与上次时间。
 *
 * 这些都放在模块自己的 DataStore 里:`mp_profile` 是本机用户资料的业务表,
 * 加调度字段会把「用户是谁」和「后台跑了没」混在一张表里,还得改 Room schema。
 * 同一个 DataStore 里加键就行 —— 多声明一个 `preferencesDataStore` 会在同名文件上开第二个实例而崩溃。
 *
 * 新加的键都给了默认实现:老的测试替身与宿主不必一次性补全,生产实现统一在
 * [DataStoreMpMomentAutoStore] 里落盘。
 *
 * @see miniPhoneMomentAutoStore 生产实现
 */
data class MpMomentAutoSettings(
    val enabled: Boolean,
    val lastGeneratedAt: Long?,
    val nextEligibleAt: Long?,
    val quietHours: MpMomentQuietHours,
    val characterIds: Set<String>?,
    val revision: Long = 0L,
)

interface MpMomentAutoStore {
    suspend fun readAutoSettings(): MpMomentAutoSettings = MpMomentAutoSettings(
        isEnabled(),
        lastGeneratedAt(),
        nextEligibleAt(),
        quietHours(),
        interactiveCharacterIds(),
    )

    suspend fun publishIfAllowed(expected: MpMomentAutoSettings, publish: suspend () -> Unit): Boolean {
        if (readAutoSettings() != expected) return false
        publish()
        return true
    }

    /** 开关状态,默认开。 */
    val enabledFlow: Flow<Boolean>

    suspend fun isEnabled(): Boolean

    suspend fun setEnabled(enabled: Boolean)

    /** 上次成功生成的时间(毫秒);从没生成过返回 `null`。 */
    suspend fun lastGeneratedAt(): Long?

    /** 记下这次生成的时间,给下一轮的防抖用。 */
    suspend fun markGenerated(atMillis: Long)

    /** 「角色主动私信」开关,默认关:没人开就一直不打扰。 */
    val chatProactiveEnabledFlow: Flow<Boolean>

    suspend fun isChatProactiveEnabled(): Boolean

    suspend fun setChatProactiveEnabled(enabled: Boolean)

    /** 上次主动私信成功的时间(毫秒);从没发过返回 `null`。 */
    suspend fun lastProactiveChatAt(): Long?

    /** 记下这次主动私信的时间,给 4 小时的间隔判定用。只在真的落库之后写。 */
    suspend fun markProactiveChat(atMillis: Long)

    /** 主动互动角色白名单;null = 全部角色,空集合 = 没有角色。 */
    suspend fun interactiveCharacterIds(): Set<String>? = null

    val chatEntries: Flow<Map<String, Boolean>?> get() = flowOf(emptyMap())

    suspend fun setChatEntry(id: String, visible: Boolean) = Unit

    /** 白名单的订阅口,供我页设置实时刷新。 */
    val interactiveCharacterIdsFlow: Flow<Set<String>?> get() = flowOf(null)

    suspend fun setInteractiveCharacterIds(ids: Set<String>?) = Unit

    /** 用户可配的静默时段,默认 22:00–08:00。 */
    suspend fun quietHours(): MpMomentQuietHours = MpMomentQuietHours()

    val quietHoursFlow: Flow<MpMomentQuietHours> get() = flowOf(MpMomentQuietHours())

    suspend fun setQuietHours(quietHours: MpMomentQuietHours) = Unit

    /** 失败退避的下一可尝试时间(毫秒);null = 没有退避。 */
    suspend fun nextEligibleAt(): Long? = null

    /** 记一次失败,返回新的下一可尝试时间。 */
    suspend fun recordFailure(atMillis: Long): Long = atMillis

    /** 成功后清空失败计数与退避。 */
    suspend fun recordSuccess() = Unit

    /** 某个角色上次参与生成时的素材指纹;null = 还没有记录。 */
    suspend fun lastMaterialFingerprint(characterId: String): String? = null

    suspend fun markMaterialFingerprint(characterId: String, fingerprint: String) = Unit
}

/** 模块内 DataStore 文件名:只放手机相关的设置,不与宿主共用。 */
private const val STORE_NAME: String = "miniphone_settings"

// 38: 房间位置也存这里。DataStore 不允许在同一文件上开第二个实例，所以新增存储只能
// 复用这一个委托 —— 另写一个 preferencesDataStore(name = "miniphone_settings") 会直接崩。
internal val Context.miniPhoneSettingsDataStore: DataStore<Preferences> by preferencesDataStore(name = STORE_NAME)

/** 取模块内设置,进程内同一份 DataStore(DataStore 不允许同文件开两个实例)。 */
fun miniPhoneMomentAutoStore(context: Context): MpMomentAutoStore =
    DataStoreMpMomentAutoStore(context.applicationContext.miniPhoneSettingsDataStore)

/**
 * 连续失败后的退避:3 小时起步,每多失败一次翻倍,封顶 24 小时。
 *
 * 失败不是用户可见的错误,只是这一轮没成;退避让一次坏掉的模型/网络不要每 3 小时
 * 反复打满。成功一次立刻清零。
 */
internal fun mpMomentFailureBackoffMillis(consecutiveFailures: Int): Long {
    val failures = consecutiveFailures.coerceIn(1, 8)
    val base = 3L * 60L * 60L * 1000L
    val cap = 24L * 60L * 60L * 1000L
    var delay = base
    repeat(failures - 1) {
        delay = (delay * 2).coerceAtMost(cap)
    }
    return delay
}

/**
 * DataStore 实现。
 *
 * 读失败(磁盘坏、文件被占)当「用默认值」处理:自动发朋友圈的开关退回默认的开、
 * 角色主动私信退回默认的关,上次时间当成没有,后台任务不该因为一次读失败就永久停摆。
 */
internal class DataStoreMpMomentAutoStore(
    private val dataStore: DataStore<Preferences>,
) : MpMomentAutoStore {

    private val preferences: Flow<Preferences> = dataStore.data.catch { throwable ->
        if (throwable is IOException) emit(emptyPreferences()) else throw throwable
    }

    private val publicationMutex = kotlinx.coroutines.sync.Mutex()

    override suspend fun readAutoSettings(): MpMomentAutoSettings {
        val prefs = dataStore.data.first()
        return MpMomentAutoSettings(
            enabled = prefs[KEY_AUTO_ENABLED] ?: DEFAULT_AUTO_ENABLED,
            lastGeneratedAt = prefs[KEY_LAST_GENERATED_AT]?.takeIf { it > 0L },
            nextEligibleAt = prefs[KEY_NEXT_ELIGIBLE_AT]?.takeIf { it > 0L },
            quietHours = MpMomentQuietHours(
                prefs[KEY_QUIET_START_HOUR] ?: DEFAULT_QUIET_START_HOUR,
                prefs[KEY_QUIET_END_HOUR] ?: DEFAULT_QUIET_END_HOUR,
            ).normalized(),
            revision = prefs[KEY_AUTO_REVISION] ?: 0L,
            characterIds = prefs[KEY_INTERACTIVE_CHARACTER_IDS],
        )
    }

    override suspend fun publishIfAllowed(expected: MpMomentAutoSettings, publish: suspend () -> Unit): Boolean =
        publicationMutex.withLock {
            if (readAutoSettings() != expected) return@withLock false
            publish()
            true
        }

    override val enabledFlow: Flow<Boolean> = preferences.map { prefs ->
        prefs[KEY_AUTO_ENABLED] ?: DEFAULT_AUTO_ENABLED
    }

    override suspend fun isEnabled(): Boolean = enabledFlow.first()

    override suspend fun setEnabled(enabled: Boolean) {
        publicationMutex.withLock {
            dataStore.edit { prefs ->
                if ((prefs[KEY_AUTO_ENABLED] ?: DEFAULT_AUTO_ENABLED) != enabled) {
                    prefs[KEY_AUTO_ENABLED] = enabled
                    prefs[KEY_AUTO_REVISION] = (prefs[KEY_AUTO_REVISION] ?: 0L) + 1L
                }
            }
        }
    }

    override suspend fun lastGeneratedAt(): Long? = preferences.first()[KEY_LAST_GENERATED_AT]?.takeIf { it > 0L }

    override suspend fun markGenerated(atMillis: Long) {
        dataStore.edit { prefs -> prefs[KEY_LAST_GENERATED_AT] = atMillis }
    }

    override val chatProactiveEnabledFlow: Flow<Boolean> = preferences.map { prefs ->
        prefs[KEY_CHAT_PROACTIVE_ENABLED] ?: DEFAULT_CHAT_PROACTIVE_ENABLED
    }

    override suspend fun isChatProactiveEnabled(): Boolean = chatProactiveEnabledFlow.first()

    override suspend fun setChatProactiveEnabled(enabled: Boolean) {
        dataStore.edit { prefs -> prefs[KEY_CHAT_PROACTIVE_ENABLED] = enabled }
    }

    override suspend fun lastProactiveChatAt(): Long? = preferences.first()[KEY_LAST_PROACTIVE_CHAT_AT]?.takeIf { it > 0L }

    override suspend fun markProactiveChat(atMillis: Long) {
        dataStore.edit { prefs -> prefs[KEY_LAST_PROACTIVE_CHAT_AT] = atMillis }
    }

    override suspend fun interactiveCharacterIds(): Set<String>? = preferences.first()[KEY_INTERACTIVE_CHARACTER_IDS]

    override val chatEntries: Flow<Map<String, Boolean>?> = dataStore.data.map<Preferences, Map<String, Boolean>?> { prefs ->
        buildMap {
            prefs[shown].orEmpty().forEach { put(it, true) }
            prefs[hidden].orEmpty().forEach { put(it, false) }
        }
    }.catch { failure ->
        if (failure !is IOException) throw failure
        // 读取失败不能与从未隐藏过任何人混淆。
        emit(null)
    }

    override suspend fun setChatEntry(id: String, visible: Boolean) {
        require(id.isNotBlank())
        dataStore.edit { prefs ->
            val add = if (visible) shown else hidden
            val remove = if (visible) hidden else shown
            prefs[remove] = prefs[remove].orEmpty() - id
            prefs[add] = prefs[add].orEmpty() + id
        }
    }

    private val shown = stringSetPreferencesKey("chat_entry_shown")
    private val hidden = stringSetPreferencesKey("chat_entry_hidden")

    override val interactiveCharacterIdsFlow: Flow<Set<String>?> = preferences.map { prefs ->
        prefs[KEY_INTERACTIVE_CHARACTER_IDS]
    }

    override suspend fun setInteractiveCharacterIds(ids: Set<String>?) {
        val updated = ids?.map(String::trim)?.filter(String::isNotEmpty)?.toSet()
        publicationMutex.withLock {
            dataStore.edit { prefs ->
                if (prefs[KEY_INTERACTIVE_CHARACTER_IDS] != updated) {
                    if (updated == null) {
                        prefs.remove(KEY_INTERACTIVE_CHARACTER_IDS)
                    } else {
                        prefs[KEY_INTERACTIVE_CHARACTER_IDS] = updated
                    }
                    prefs[KEY_AUTO_REVISION] = (prefs[KEY_AUTO_REVISION] ?: 0L) + 1L
                }
            }
        }
    }

    override suspend fun quietHours(): MpMomentQuietHours = quietHoursFlow.first()

    override val quietHoursFlow: Flow<MpMomentQuietHours> = preferences.map { prefs ->
        MpMomentQuietHours(
            startHour = prefs[KEY_QUIET_START_HOUR] ?: DEFAULT_QUIET_START_HOUR,
            endHour = prefs[KEY_QUIET_END_HOUR] ?: DEFAULT_QUIET_END_HOUR,
        ).normalized()
    }

    override suspend fun setQuietHours(quietHours: MpMomentQuietHours) {
        val safe = quietHours.normalized()
        publicationMutex.withLock {
            dataStore.edit { prefs ->
                if ((prefs[KEY_QUIET_START_HOUR] ?: DEFAULT_QUIET_START_HOUR) != safe.startHour ||
                    (prefs[KEY_QUIET_END_HOUR] ?: DEFAULT_QUIET_END_HOUR) != safe.endHour
                ) {
                    prefs[KEY_QUIET_START_HOUR] = safe.startHour
                    prefs[KEY_QUIET_END_HOUR] = safe.endHour
                    prefs[KEY_AUTO_REVISION] = (prefs[KEY_AUTO_REVISION] ?: 0L) + 1L
                }
            }
        }
    }

    override suspend fun nextEligibleAt(): Long? = preferences.first()[KEY_NEXT_ELIGIBLE_AT]?.takeIf { it > 0L }

    override suspend fun recordFailure(atMillis: Long): Long {
        var next = atMillis
        dataStore.edit { prefs ->
            val failures = (prefs[KEY_CONSECUTIVE_FAILURES] ?: 0) + 1
            prefs[KEY_CONSECUTIVE_FAILURES] = failures
            next = atMillis + mpMomentFailureBackoffMillis(failures)
            prefs[KEY_NEXT_ELIGIBLE_AT] = next
        }
        return next
    }

    override suspend fun recordSuccess() {
        dataStore.edit { prefs ->
            prefs[KEY_CONSECUTIVE_FAILURES] = 0
            prefs.remove(KEY_NEXT_ELIGIBLE_AT)
        }
    }

    override suspend fun lastMaterialFingerprint(characterId: String): String? = dataStore.data.first()[materialFingerprintKey(characterId)]

    override suspend fun markMaterialFingerprint(characterId: String, fingerprint: String) {
        dataStore.edit { prefs -> prefs[materialFingerprintKey(characterId)] = fingerprint }
    }

    private fun materialFingerprintKey(characterId: String): Preferences.Key<String> =
        stringPreferencesKey("moment_material_fingerprint_$characterId")

    companion object {
        private const val DEFAULT_AUTO_ENABLED: Boolean = true

        /** 主动私信默认关:它比朋友圈更打扰,必须由用户自己打开。 */
        private const val DEFAULT_CHAT_PROACTIVE_ENABLED: Boolean = false

        private const val DEFAULT_QUIET_START_HOUR: Int = 22

        private const val DEFAULT_QUIET_END_HOUR: Int = 8

        private val KEY_AUTO_REVISION = longPreferencesKey("auto_moment_revision")

        private val KEY_AUTO_ENABLED = booleanPreferencesKey("auto_moment_enabled")

        private val KEY_LAST_GENERATED_AT = longPreferencesKey("last_auto_moment_at")

        private val KEY_CHAT_PROACTIVE_ENABLED = booleanPreferencesKey("chat_proactive_enabled")

        private val KEY_LAST_PROACTIVE_CHAT_AT = longPreferencesKey("last_proactive_chat_at")

        private val KEY_INTERACTIVE_CHARACTER_IDS = stringSetPreferencesKey("interactive_character_ids")

        private val KEY_QUIET_START_HOUR = intPreferencesKey("quiet_start_hour")

        private val KEY_QUIET_END_HOUR = intPreferencesKey("quiet_end_hour")

        private val KEY_CONSECUTIVE_FAILURES = intPreferencesKey("moment_consecutive_failures")

        private val KEY_NEXT_ELIGIBLE_AT = longPreferencesKey("moment_next_eligible_at")
    }
}
