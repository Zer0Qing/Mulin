package io.zer0.muse.data.routing

import android.content.Context
import android.content.SharedPreferences
import io.zer0.common.AppJson
import io.zer0.common.Logger
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer

/** 一次真实模型调用所属的功能角色；同一模型在不同角色下的结果分开保存。 */
enum class ModelCallRole {
    CHAT,
    VISION,
    UTILITY,
    IMAGE,
    VIDEO,
    PROVIDER_TEST,
    MODEL_CATALOG_PROBE,
    MODEL_STREAM_PROBE,
}

/**
 * 最近一次真实调用结果。
 *
 * 与“能力推断”（注册表/目录/用户编辑）分开保存：推断说明模型**应该**能做什么，
 * 这里只记录它**实际**跑过没有、结果如何。字段全部可空，未调用过就是 NotChecked，
 * 不能把“尚未检查”当成失败。
 */
@Serializable
data class ModelCallHealth(
    val providerId: String = "",
    val modelId: String = "",
    val role: String = ModelCallRole.CHAT.name,
    val lastSuccessAt: Long? = null,
    val lastFailureAt: Long? = null,
    val lastErrorKind: String? = null,
    val lastErrorText: String? = null,
    val lastLatencyMs: Long? = null,
    val lastModelCount: Int? = null,
    /** 区分目录、文本和已校验可见正文的视觉回执。 */
    val lastCheckKind: String? = null,
) {
    /** 最近一次事件的时间；没有记录返回 null。 */
    fun latestAt(): Long? = maxOf(lastSuccessAt ?: Long.MIN_VALUE, lastFailureAt ?: Long.MIN_VALUE)
        .takeIf { it != Long.MIN_VALUE }
}

/** 给 UI 用的三态：未检查 / 成功 / 失败，失败保留可读原因。 */
sealed interface ModelCallState {
    data object NotChecked : ModelCallState
    data class Success(val at: Long) : ModelCallState
    data class Failed(val at: Long, val kind: String?, val message: String?) : ModelCallState
}

/**
 * 模型调用健康仓库（SharedPreferences + JSON 持久化）。
 *
 * 为什么不在内存里：用户切换模型/凭据后往往要重启应用才回到同一设置页，
 * 页面内 remember 的成功/失败会被丢掉，只剩“未知”和“猜测”。落盘后
 * “上次真实调用：成功/失败/尚未检查”才能在进程重建后继续解释。
 */
object ModelCallHealthStore {

    /** 超过 7 天的调用记录不再当作“最近一次”，避免旧失败永远挂着。 */
    const val MAX_AGE_MS = 7L * 24 * 60 * 60 * 1000

    private const val TAG = "ModelCallHealth"
    private const val PREFS_NAME = "model_call_health"
    private const val KEY_ENTRIES = "entries"

    @Volatile
    private var prefs: SharedPreferences? = null

    private val _entries = MutableStateFlow<Map<String, ModelCallHealth>>(emptyMap())

    /** 供界面订阅的健康记录。供应商和模型 ID 可含分隔符。 */
    val entries: StateFlow<Map<String, ModelCallHealth>> = _entries.asStateFlow()

    fun initialize(context: Context) {
        val store = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        prefs = store
        load(store)
    }

    internal fun initializeForTests(store: SharedPreferences) {
        prefs = store
        load(store)
    }

    fun recordSuccess(
        providerId: String?,
        modelId: String?,
        role: ModelCallRole,
        at: Long = System.currentTimeMillis(),
        latencyMs: Long? = null,
        modelCount: Int? = null,
        checkKind: String? = null,
    ) {
        val provider = providerId.orEmpty()
        val model = modelId.orEmpty()
        if (model.isBlank()) return
        update(provider, model, role) { previous ->
            previous.copy(
                lastSuccessAt = at,
                lastFailureAt = null,
                lastErrorKind = null,
                lastErrorText = null,
                lastLatencyMs = latencyMs ?: previous.lastLatencyMs,
                lastModelCount = modelCount ?: previous.lastModelCount,
                lastCheckKind = checkKind ?: previous.lastCheckKind,
            )
        }
    }

    // 可选参数就是"一次失败要说清的几件事"（错因、原文、耗时、检查方式）。
    // 收进对象只会让每个调用点多写一层构造，读起来反而离"记录一次失败"更远。
    @Suppress("LongParameterList")
    fun recordFailure(
        providerId: String?,
        modelId: String?,
        role: ModelCallRole,
        errorKind: String? = null,
        errorText: String? = null,
        at: Long = System.currentTimeMillis(),
        latencyMs: Long? = null,
        checkKind: String? = null,
    ) {
        val provider = providerId.orEmpty()
        val model = modelId.orEmpty()
        if (model.isBlank()) return
        update(provider, model, role) { previous ->
            previous.copy(
                lastFailureAt = at,
                lastErrorKind = errorKind?.take(80),
                lastErrorText = errorText?.take(200),
                lastLatencyMs = latencyMs ?: previous.lastLatencyMs,
                lastCheckKind = checkKind ?: previous.lastCheckKind,
            )
        }
    }

    /** Only dispatched calls with validated visible results belong to the image evidence axis. */
    @Synchronized
    internal fun recordVisionResult(providerId: String, modelId: String, dispatchedAt: Long, reason: String?) {
        val marked = _entries.value[key(providerId, modelId, ModelCallRole.VISION)]
        // A slow earlier request must not replace a newer observation.
        if (marked?.lastCheckKind == CHECK_VISIBLE_VISION && (marked.latestAt() ?: Long.MIN_VALUE) > dispatchedAt) return
        if (reason == null) {
            recordSuccess(providerId, modelId, ModelCallRole.VISION, at = dispatchedAt, checkKind = CHECK_VISIBLE_VISION)
        } else {
            recordFailure(
                providerId, modelId, ModelCallRole.VISION, errorKind = reason, at = dispatchedAt, checkKind = CHECK_VISIBLE_VISION,
            )
        }
    }

    internal const val CHECK_VISIBLE_VISION = "VISIBLE_VISION"

    fun lastFor(providerId: String?, modelId: String?, role: ModelCallRole, now: Long = System.currentTimeMillis()): ModelCallHealth? {
        if (modelId.isNullOrBlank()) return null
        val hit = _entries.value[key(providerId.orEmpty(), modelId, role)] ?: return null
        val latest = hit.latestAt() ?: return null
        return hit.takeIf { now - latest <= MAX_AGE_MS }
    }

    /** 最近一次真实调用的三态；记录过期与从未调用都返回 NotChecked。 */
    fun stateFor(providerId: String?, modelId: String?, role: ModelCallRole, now: Long = System.currentTimeMillis()): ModelCallState {
        val hit = lastFor(providerId, modelId, role, now) ?: return ModelCallState.NotChecked
        val successAt = hit.lastSuccessAt ?: Long.MIN_VALUE
        val failureAt = hit.lastFailureAt ?: Long.MIN_VALUE
        return when {
            failureAt >= successAt -> ModelCallState.Failed(
                at = failureAt,
                kind = hit.lastErrorKind,
                message = hit.lastErrorText,
            )
            successAt != Long.MIN_VALUE && (role != ModelCallRole.VISION || hit.lastCheckKind == CHECK_VISIBLE_VISION) ->
                ModelCallState.Success(successAt)
            else -> ModelCallState.NotChecked
        }
    }

    /** 供应商级检查（PROVIDER_TEST）最近一条记录；用于设置列表回显上次批量检测结果。 */
    fun providerTestSummary(providerId: String, now: Long = System.currentTimeMillis()): ModelCallHealth? = _entries.value.values
        .filter {
            it.providerId == providerId && it.role == ModelCallRole.PROVIDER_TEST.name &&
                it.lastCheckKind != io.zer0.muse.data.provider.CHECK_TOOLS
        }
        .mapNotNull { entry ->
            val latest = entry.latestAt() ?: return@mapNotNull null
            if (now - latest > MAX_AGE_MS) null else entry
        }
        .maxByOrNull { it.latestAt() ?: 0L }

    /** 供应商配置（模型/端点/凭据）变更后，旧结果不再代表新配置。 */
    // 清理与检测回写共用锁，避免编辑前发出的请求重新写入旧结果。
    private val revisions = mutableMapOf<String, Long>()

    @Synchronized
    internal fun revision(providerId: String): Long = revisions[providerId] ?: 0L

    @Synchronized
    internal fun recordIfCurrent(providerId: String, revision: Long, record: () -> Unit): Boolean {
        if (this.revision(providerId) != revision) return false
        record()
        return true
    }

    @Synchronized
    fun clearForProvider(providerId: String) {
        if (providerId.isBlank()) return
        revisions[providerId] = revision(providerId) + 1
        UtilityModelHealth.clearForProvider(providerId)
        val filtered = _entries.value.filterValues { it.providerId != providerId }
        if (filtered.size == _entries.value.size) return
        _entries.value = filtered
        persist()
    }

    @Synchronized
    fun clearForModel(providerId: String, modelId: String) {
        revisions[providerId] = revision(providerId) + 1
        val filtered = _entries.value.filterValues { !(it.providerId == providerId && it.modelId == modelId) }
        if (filtered.size == _entries.value.size) return
        _entries.value = filtered
        persist()
    }

    @Synchronized
    private fun update(providerId: String, modelId: String, role: ModelCallRole, transform: (ModelCallHealth) -> ModelCallHealth) {
        val id = key(providerId, modelId, role)
        val previous = _entries.value[id] ?: ModelCallHealth(providerId = providerId, modelId = modelId, role = role.name)
        _entries.value = _entries.value + (id to transform(previous))
        persist()
    }

    private fun key(providerId: String, modelId: String, role: ModelCallRole): String =
        "${providerId.length}:$providerId${modelId.length}:$modelId${role.name}"

    private fun load(store: SharedPreferences) {
        val raw = store.getString(KEY_ENTRIES, null) ?: return
        val restored = runCatching {
            AppJson.decodeFromString(ListSerializer(ModelCallHealth.serializer()), raw)
        }.onFailure {
            Logger.w(TAG, "模型调用健康记录解析失败，按空记录处理: ${it.message}", it)
        }.getOrNull().orEmpty()
        _entries.value = restored.mapNotNull { entry ->
            val role = runCatching { ModelCallRole.valueOf(entry.role) }.getOrNull()
                ?: return@mapNotNull null
            if (entry.modelId.isBlank()) return@mapNotNull null
            key(entry.providerId, entry.modelId, role) to entry
        }.toMap()
    }

    private fun persist() {
        val store = prefs ?: return
        runCatching {
            val json = AppJson.encodeToString(ListSerializer(ModelCallHealth.serializer()), _entries.value.values.toList())
            store.edit().putString(KEY_ENTRIES, json).apply()
        }.onFailure {
            Logger.w(TAG, "模型调用健康记录写入失败: ${it.message}", it)
        }
    }

    /** 仅测试用：清空内存与绑定，避免跨用例串状态。 */
    internal fun resetForTests() {
        _entries.value = emptyMap()
        prefs = null
    }
}
