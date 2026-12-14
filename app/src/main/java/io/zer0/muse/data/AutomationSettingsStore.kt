package io.zer0.muse.data

import android.content.Context
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import io.zer0.common.AppJson
import io.zer0.common.Logger
import io.zer0.muse.automation.core.AutonomousAccessibilityGrant
import io.zer0.muse.automation.core.AutonomousAccessibilityWindow
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.serialization.Serializable

@Serializable
data class AutonomousAccessibilityLedger(
    val dateKey: String = "",
    val runCount: Int = 0,
) {
    val unavailable: Boolean get() = runCount < 0

    fun countFor(day: String): Int = when {
        unavailable || dateKey > day -> Int.MAX_VALUE
        dateKey == day -> runCount
        else -> 0
    }
}

/** Persistent local-only authorization for autonomous accessibility actions. */
class AutomationSettingsStore(
    private val context: Context,
) {
    private val store get() = context.museSettingsDataStore

    val autonomousAccessibilityWindowFlow: Flow<AutonomousAccessibilityWindow> =
        store.data
            .map { prefs ->
                decode(
                    KEY_AUTONOMOUS_ACCESSIBILITY_WINDOW,
                    prefs[KEY_AUTONOMOUS_ACCESSIBILITY_WINDOW],
                    "本次用默认时段窗口（用户会看到设置没生效）",
                ) { raw -> AppJson.decodeFromString(AutonomousAccessibilityWindow.serializer(), raw) }
                    ?: AutonomousAccessibilityWindow()
            }
            .catch { error ->
                Logger.w(TAG, "${KEY_AUTONOMOUS_ACCESSIBILITY_WINDOW.name} 读取流失败，本次用默认时段窗口: ${error.message}")
                emit(AutonomousAccessibilityWindow())
            }
            .distinctUntilChanged()

    /**
     * 已授权的自主行动许可。
     *
     * 注意这里的降级方向：解不动就当作「没授权」，所以用户会看到
     * 之前允许的自主行动突然被拦下来重新询问 —— 这不是 bug（宁可不放行），
     * 但**必须留下痕迹**，否则排查时分不清是「用户从来没勾」还是「授权丢了」。
     */
    val autonomousAccessibilityGrantFlow: Flow<AutonomousAccessibilityGrant?> =
        store.data
            .map { prefs ->
                decode(
                    KEY_AUTONOMOUS_ACCESSIBILITY_GRANT,
                    prefs[KEY_AUTONOMOUS_ACCESSIBILITY_GRANT],
                    "本次按未授权处理（自主行动会被拦下并重新询问）",
                ) { raw -> AppJson.decodeFromString(AutonomousAccessibilityGrant.serializer(), raw) }
            }
            .catch { error ->
                Logger.w(TAG, "${KEY_AUTONOMOUS_ACCESSIBILITY_GRANT.name} 读取流失败，本次按未授权处理: ${error.message}")
                emit(null)
            }
            .distinctUntilChanged()

    val autonomousAccessibilityLedgerFlow: Flow<AutonomousAccessibilityLedger> =
        store.data
            .map { prefs -> readLedger(prefs) }
            .catch { error ->
                Logger.w(TAG, "无法读取自主次数，暂停自动批准", error)
                emit(UNAVAILABLE_LEDGER)
            }
            .distinctUntilChanged()

    private fun readLedger(prefs: Preferences): AutonomousAccessibilityLedger {
        val raw = prefs[KEY_AUTONOMOUS_ACCESSIBILITY_LEDGER] ?: return AutonomousAccessibilityLedger()
        return decode(KEY_AUTONOMOUS_ACCESSIBILITY_LEDGER, raw, "暂停自动批准，保留原计数") {
            AppJson.decodeFromString(AutonomousAccessibilityLedger.serializer(), it).also { ledger ->
                require(ledger.runCount > 0 && java.time.LocalDate.parse(ledger.dateKey).toString() == ledger.dateKey)
            }
        } ?: UNAVAILABLE_LEDGER
    }

    suspend fun saveAutonomousAccessibilityWindow(window: AutonomousAccessibilityWindow) {
        store.edit {
            it[KEY_AUTONOMOUS_ACCESSIBILITY_WINDOW] =
                AppJson.encodeToString(AutonomousAccessibilityWindow.serializer(), window)
        }
    }

    suspend fun saveAutonomousAccessibilityGrant(grant: AutonomousAccessibilityGrant) {
        store.edit {
            it[KEY_AUTONOMOUS_ACCESSIBILITY_GRANT] =
                AppJson.encodeToString(AutonomousAccessibilityGrant.serializer(), grant)
        }
    }

    /** 确认只写授权，不能顺带保存草稿，也不能覆盖另一窗口的新授权。 */
    suspend fun confirmTask(
        grant: AutonomousAccessibilityGrant,
        expectedWindow: AutonomousAccessibilityWindow,
        expectedGrant: AutonomousAccessibilityGrant?,
    ): Boolean {
        var saved = false
        store.edit { prefs ->
            val window = prefs[KEY_AUTONOMOUS_ACCESSIBILITY_WINDOW]?.let {
                AppJson.decodeFromString(AutonomousAccessibilityWindow.serializer(), it)
            }
            val current = prefs[KEY_AUTONOMOUS_ACCESSIBILITY_GRANT]?.let {
                AppJson.decodeFromString(AutonomousAccessibilityGrant.serializer(), it)
            }
            if (window != expectedWindow || grant.packageName !in expectedWindow.allowedPackages || current != expectedGrant) return@edit
            prefs[KEY_AUTONOMOUS_ACCESSIBILITY_GRANT] =
                AppJson.encodeToString(AutonomousAccessibilityGrant.serializer(), grant)
            saved = true
        }
        return saved
    }

    /** Compare-and-clear avoids deleting a newer task's confirmation. */
    suspend fun clearAutonomousAccessibilityGrant(expected: AutonomousAccessibilityGrant): Boolean {
        var removed = false
        store.edit { prefs ->
            val current = decode(
                KEY_AUTONOMOUS_ACCESSIBILITY_GRANT,
                prefs[KEY_AUTONOMOUS_ACCESSIBILITY_GRANT],
                "无法确认是否同一条授权，故本次不删除（下次保存会覆盖）",
            ) { raw -> AppJson.decodeFromString(AutonomousAccessibilityGrant.serializer(), raw) }
            if (current == expected) {
                prefs.remove(KEY_AUTONOMOUS_ACCESSIBILITY_GRANT)
                removed = true
            }
        }
        return removed
    }

    /**
     * Ledger `edit` serializes competing tool calls, so one invocation cannot
     * read the same old count and exceed the daily cap together.
     */
    suspend fun incrementAutonomousRunCount(dateKey: String): Int {
        var updated = 0
        store.edit { prefs ->
            val count = readLedger(prefs).countFor(dateKey)
            if (count == Int.MAX_VALUE) return@edit
            val next = AutonomousAccessibilityLedger(dateKey, count + 1)
            prefs[KEY_AUTONOMOUS_ACCESSIBILITY_LEDGER] =
                AppJson.encodeToString(AutonomousAccessibilityLedger.serializer(), next)
            updated = next.runCount
        }
        return updated
    }

    /**
     * 解一处 JSON。**两种「没有值」必须分开**：
     *
     *  - `raw == null` 是用户**从来没设过** —— 正常状态，不打日志（否则每次读设置都刷一条）；
     *  - 有值但解不动 是「设过但丢了」—— 一定要留痕，因为这正是用户会说「我明明开过」的那种情况，
     *    而每种降级对用户意味着什么并不相同，所以由调用方传 [consequence] 说清楚。
     *
     * 以前这五处各写各的：只有窗口那条有日志，其余直接 `.getOrNull()` 丢掉原因。
     */
    private fun <T : Any> decode(key: Preferences.Key<String>, raw: String?, consequence: String, parser: (String) -> T): T? {
        if (raw == null) return null
        return runCatching { parser(raw) }
            .onFailure { error ->
                Logger.w(TAG, "${key.name} 存的是解不动的 JSON，$consequence | 解析: ${error.message}")
            }
            .getOrNull()
    }

    private companion object {
        val UNAVAILABLE_LEDGER = AutonomousAccessibilityLedger(runCount = -1)
        const val TAG = "AutomationSettings"
        val KEY_AUTONOMOUS_ACCESSIBILITY_WINDOW =
            stringPreferencesKey("autonomous_accessibility_window")
        val KEY_AUTONOMOUS_ACCESSIBILITY_GRANT =
            stringPreferencesKey("autonomous_accessibility_grant")
        val KEY_AUTONOMOUS_ACCESSIBILITY_LEDGER =
            stringPreferencesKey("autonomous_accessibility_ledger")
    }
}
