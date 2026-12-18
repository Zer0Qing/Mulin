package io.zer0.muse.data.assistant

import io.zer0.common.AppJson
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.serializer

/**
 * 角色卡导出预览。
 *
 * 导出默认不带私人内容：本机凭据、模型绑定、使用统计与记忆正文都不进包；
 * 预览列明身份、技能、图片、记忆各多少，用户在写出文件前能看到取舍。
 *
 * 纯计算：只读 [AssistantEntity] 的字段，不触碰磁盘与数据库。
 */
data class RoleExportPreview(
    /** 随包导出的身份条目数（人设本身，0 或 1）。 */
    val identity: Int,
    /** 随包导出的技能数；技能绑定是本机引用，默认不随角色卡导出，固定为 0。 */
    val skills: Int,
    /** 随包导出的图片数（头像 0 或 1）。 */
    val images: Int,
    /** 随包导出的记忆条数；私人记忆默认不导出，固定为 0。 */
    val memories: Int,
    /** 本机绑定了但未随包导出的技能数。 */
    val excludedSkills: Int,
    /** 本机存在但未随包导出的记忆条数。 */
    val excludedMemories: Int,
    /** 该助手是否配置了本机凭据或模型绑定（只提示存在，不导出值）。 */
    val excludedCredentials: Boolean,
) {
    /** 包内条目合计（身份 + 技能 + 图片 + 记忆）。 */
    val includedTotal: Int get() = identity + skills + images + memories
}

object RoleExportPolicy {

    /**
     * @param avatarIncluded 头像文件是否存在并会随包写出
     * @param memoryEntries  该助手本机记忆条数（仅用于说明被排除的数量）
     */
    fun preview(
        assistant: AssistantEntity,
        avatarIncluded: Boolean,
        memoryEntries: Int = 0,
    ): RoleExportPreview {
        val identity = if (
            listOf(assistant.name, assistant.summary, assistant.systemPrompt, assistant.personaDefinition)
                .any(String::isNotBlank)
        ) {
            1
        } else {
            0
        }
        val credentials = assistant.customHeadersJson.let { it.isNotBlank() && it != "{}" } ||
            assistant.customBodiesJson.let { it.isNotBlank() && it != "{}" } ||
            !assistant.providerId.isNullOrBlank() || !assistant.modelId.isNullOrBlank() ||
            assistant.toolModelId.isNotBlank()
        return RoleExportPreview(
            identity = identity,
            skills = 0,
            images = if (avatarIncluded) 1 else 0,
            memories = 0,
            excludedSkills = stringListSize(assistant.skillIdsJson),
            excludedMemories = memoryEntries.coerceAtLeast(0),
            excludedCredentials = credentials,
        )
    }

    private fun stringListSize(json: String): Int = runCatching {
        AppJson.decodeFromString(ListSerializer(String.serializer()), json).size
    }.getOrDefault(0)
}
