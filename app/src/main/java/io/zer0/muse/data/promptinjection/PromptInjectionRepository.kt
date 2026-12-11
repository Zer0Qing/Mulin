package io.zer0.muse.data.promptinjection

import io.zer0.muse.R
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

internal const val DEFAULT_PROMPT_INJECTION_MODE = "default"
internal const val MAX_PROMPT_INJECTION_RULE_LENGTH = 4000

internal val presetPromptInjectionModes = mapOf(
    DEFAULT_PROMPT_INJECTION_MODE to R.string.prompt_injection_mode_default,
    "creative" to R.string.prompt_injection_mode_creative,
    "coding" to R.string.prompt_injection_mode_coding,
    "roleplay" to R.string.prompt_injection_mode_roleplay,
    "translation" to R.string.common_translate,
    "analysis" to R.string.prompt_injection_mode_analysis,
)

/**
 * PromptInjection 仓库 — Phase 8.5。
 *
 * 模式注入: 用户在会话中切换"模式"(creative/coding/roleplay/...)时,
 * 对应 mode 的注入条目立即生效,无需关键词触发。
 */
class PromptInjectionRepository(
    private val dao: PromptInjectionDao,
) {
    // L-PID5: 加 distinctUntilChanged,避免上游无意义重复发射触发 UI 重绘。
    fun observeAll(): Flow<List<PromptInjectionEntity>> = dao.observeAll().distinctUntilChanged()

    suspend fun getEnabledByMode(mode: String): List<PromptInjectionEntity> = dao.getEnabledByMode(mode)

    suspend fun getByIdsEnabled(ids: List<String>): List<PromptInjectionEntity> =
        if (ids.isEmpty()) emptyList() else dao.getByIdsEnabled(ids)

    suspend fun getById(id: String): PromptInjectionEntity? = dao.getById(id)

    internal fun observeEnabledForAssistant(ids: List<String>): Flow<List<PromptInjectionEntity>> =
        observeAll().map { entries -> entries.usableBy(ids) }.distinctUntilChanged()

    internal suspend fun getEnabledForAssistant(mode: String, ids: List<String>): List<PromptInjectionEntity> =
        getEnabledByMode(mode).usableBy(ids)

    private fun List<PromptInjectionEntity>.usableBy(ids: List<String>): List<PromptInjectionEntity> {
        val selectedIds = ids.toSet()
        return filter { it.enabled && it.content.isNotBlank() && (selectedIds.isEmpty() || it.id in selectedIds) }
    }

    /**
     * 新增或更新。L-PID7: 校正 insertionPosition 为合法值,非法值回落到默认 after_system
     * (PromptInjectionTransformer 仅支持 before_system/after_system,不支持 before_last)。
     */
    suspend fun upsert(entity: PromptInjectionEntity) {
        dao.upsert(entity.normalizedPosition())
    }

    internal suspend fun update(entity: PromptInjectionEntity): Boolean = dao.update(entity.normalizedPosition()) > 0

    internal suspend fun setEnabled(id: String, enabled: Boolean): Boolean =
        dao.setEnabled(id, enabled, System.currentTimeMillis()) > 0

    private fun PromptInjectionEntity.normalizedPosition(): PromptInjectionEntity =
        if (insertionPosition in PromptInjectionEntity.VALID_INSERTION_POSITIONS) {
            this
        } else {
            copy(insertionPosition = PromptInjectionEntity.INSERTION_AFTER_SYSTEM)
        }

    suspend fun delete(id: String) = dao.deleteById(id)
}
