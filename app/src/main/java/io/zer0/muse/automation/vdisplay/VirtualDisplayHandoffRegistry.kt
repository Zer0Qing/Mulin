package io.zer0.muse.automation.vdisplay

import android.content.Context
import android.content.SharedPreferences
import io.zer0.common.AppJson
import io.zer0.common.Logger
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer

/** Persists handoff ownership until the originating service confirms release. */
object VirtualDisplayHandoffRegistry {

    /** 默认存活时间：足够用户切到预览页，又不至于让孤儿屏长期占资源。 */
    const val DEFAULT_TTL_MS = 5 * 60 * 1000L

    private const val PREFS_NAME = "muse_virtual_display_handoff"
    private const val KEY_ENTRIES = "entries"
    private const val TAG = "VdHandoff"

    /** 一块已交出的屏。 */
    @Serializable
    data class Handoff(
        val displayId: Int,
        val packageName: String,
        val createdAt: Long,
        val expiresAt: Long,
        val generation: String? = null,
        val pendingRelease: Boolean = false,
    ) {
        fun isExpired(now: Long): Boolean = now >= expiresAt
    }

    private val entries = LinkedHashMap<Int, Handoff>()
    private val _handoffsFlow = MutableStateFlow<List<Handoff>>(emptyList())

    /** 响应式交接台账流，供设置页与工作台实时订阅。 */
    val handoffsFlow: StateFlow<List<Handoff>> = _handoffsFlow.asStateFlow()

    @Volatile
    private var prefs: SharedPreferences? = null

    /** 是否已从磁盘加载过；避免 attach 后每次读写都重新解析。 */
    private var loadedFromDisk = false

    /** 在进程启动时绑定持久层并加载上次进程留下的交接记录。 */
    @Synchronized
    fun attach(context: Context) {
        prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        loadLocked()
    }

    /** Legacy records lack the identity required to act on a remote display. */
    @Synchronized
    internal fun generationToRestore(now: Long): String? {
        entries.values.filter { it.generation == null }.forEach { entries.remove(it.displayId) }
        expireLocked(now)
        publishLocked()
        persistLocked()
        return entries.values.maxByOrNull { it.createdAt }?.generation
    }

    @Synchronized
    fun offer(
        displayId: Int,
        packageName: String,
        now: Long,
        ttlMs: Long = DEFAULT_TTL_MS,
        generation: String? = null,
    ): Handoff {
        require(displayId >= 0) { "displayId 无效" }
        expireLocked(now)
        val entry = Handoff(displayId, packageName, now, now + ttlMs.coerceAtLeast(1), generation)
        entries[displayId] = entry
        publishLocked()
        persistLocked()
        return entry
    }

    @Synchronized
    fun list(now: Long): List<Handoff> {
        pruneExpired(now)
        return _handoffsFlow.value
    }

    @Synchronized
    fun take(displayId: Int, now: Long): Handoff? {
        pruneExpired(now)
        return entries[displayId]?.takeUnless { it.pendingRelease }?.also { release(displayId) }
    }

    @Synchronized
    internal fun takeMatching(expected: Handoff, now: Long): Handoff? {
        if (entries[expected.displayId] != expected || expected.isExpired(now)) return null
        return take(expected.displayId, now)
    }

    @Synchronized
    fun release(displayId: Int): Handoff? {
        val current = entries[displayId] ?: return null
        val pending = current.copy(pendingRelease = true)
        entries[displayId] = pending
        publishLocked()
        persistLocked()
        return pending
    }

    @Synchronized
    internal fun entry(displayId: Int): Handoff? = entries[displayId]

    @Synchronized
    internal fun confirmReleased(expected: Handoff) {
        if (entries[expected.displayId] != expected || !expected.pendingRelease) return
        entries.remove(expected.displayId)
        publishLocked()
        persistLocked()
    }

    @Synchronized
    internal fun pendingReleases(now: Long): List<Handoff> {
        pruneExpired(now)
        return entries.values.filter { it.pendingRelease }
    }

    @Synchronized
    fun pruneExpired(now: Long): List<Int> {
        val expired = expireLocked(now)
        if (expired.isNotEmpty()) {
            publishLocked()
            persistLocked()
        }
        return expired
    }

    private fun expireLocked(now: Long): List<Int> {
        val expired = entries.values.filter { !it.pendingRelease && it.isExpired(now) }
        expired.forEach { entry -> entries[entry.displayId] = entry.copy(pendingRelease = true) }
        return expired.map { it.displayId }
    }

    private fun publishLocked() {
        _handoffsFlow.value = entries.values.filterNot { it.pendingRelease }
    }

    private fun loadLocked() {
        if (loadedFromDisk) return
        loadedFromDisk = true
        val store = prefs ?: return
        val raw = store.getString(KEY_ENTRIES, null) ?: return
        val restored = runCatching {
            AppJson.decodeFromString(ListSerializer(Handoff.serializer()), raw)
        }.onFailure {
            Logger.w(TAG, "交接台账解析失败，按空台账处理: ${it.message}", it)
        }.getOrNull().orEmpty()
        entries.clear()
        restored.filter { it.displayId >= 0 }.forEach { entries[it.displayId] = it }
        publishLocked()
    }

    private fun persistLocked() {
        val store = prefs ?: return
        runCatching {
            val json = AppJson.encodeToString(ListSerializer(Handoff.serializer()), entries.values.toList())
            check(store.edit().putString(KEY_ENTRIES, json).commit()) { "Could not persist display handoffs" }
        }.onFailure {
            Logger.w(TAG, "交接台账写入失败: ${it.message}", it)
        }
    }

    /** 仅测试用：清空台账，避免跨用例串状态。 */
    @Synchronized
    internal fun resetForTests() {
        entries.clear()
        prefs = null
        loadedFromDisk = false
        publishLocked()
    }
}
