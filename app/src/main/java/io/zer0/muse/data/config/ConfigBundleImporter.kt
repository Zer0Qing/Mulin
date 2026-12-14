package io.zer0.muse.data.config

import android.content.Context
import android.net.Uri
import androidx.room.withTransaction
import io.zer0.common.AppJson
import io.zer0.muse.data.assistant.PersonaCardCodec
import io.zer0.muse.data.session.MuseDb
import io.zer0.muse.tools.ToolSchemaRules
import io.zer0.muse.worldbook.WorldBookEntryEntity
import io.zer0.muse.worldbook.WorldBookRepository
import kotlinx.serialization.encodeToString
import java.util.UUID

sealed interface ConfigBundleInspection {
    data class Ready(
        val bundle: MuseConfigBundle,
        val preview: ConfigBundlePreview,
    ) : ConfigBundleInspection

    data class Invalid(
        val reason: String,
        val field: String? = null,
    ) : ConfigBundleInspection
}

/**
 * 导入预览入口：只解析与比对，不写库、不安装依赖。
 *
 * 真正提交时由调用方按 [ConfigBundlePreview] 与用户选择（新建副本 / 明确覆盖）
 * 决定写入策略；本类不提供隐式覆盖能力。
 */
object ConfigBundleImporter {
    suspend fun inspect(context: Context, inputUri: Uri, existing: ConfigBundleExistingState): ConfigBundleInspection =
        when (val parsed = ConfigBundleExporter.read(context, inputUri)) {
            is ConfigBundleParse.Ok -> ConfigBundleInspection.Ready(
                bundle = parsed.bundle,
                preview = ConfigBundlePreflight.inspect(parsed.bundle, existing),
            )
            is ConfigBundleParse.Invalid -> ConfigBundleInspection.Invalid(parsed.reason, parsed.field)
        }

    suspend fun existingState(db: MuseDb, bundle: MuseConfigBundle, plugins: List<ConfigInstalledPlugin>): ConfigBundleExistingState =
        ConfigBundleExistingState(
            assistant = db.assistantDao().getById(bundle.assistant.stableId),
            worldBookEntries = bundle.worldBookEntries.mapNotNull { db.worldBookDao().getById(it.stableId) },
            skills = bundle.skillRefs.mapNotNull { ref ->
                db.skillDao().getById(ref.id)?.takeIf { skill ->
                    skill.enabled && ConfigBundleMapper.skillRef(skill).pluginId == ref.pluginId &&
                        pluginVersionMatches(ref, plugins)
                }
            },
            plugins = plugins,
        )

    private fun pluginVersionMatches(ref: BundleSkillRef, plugins: List<ConfigInstalledPlugin>): Boolean {
        if (ref.source != BundleSkillSource.PLUGIN) return true
        val minimum = ref.minVersion ?: return true
        val plugin = plugins.firstOrNull { it.id == ref.pluginId } ?: return false
        val required = io.zer0.muse.data.plugin.PluginVersion.parse(minimum) ?: return false
        val current = io.zer0.muse.data.plugin.PluginVersion.parse(plugin.version) ?: return false
        return current >= required
    }

    /** 预检之后重新解析本机依赖；重复导入或后续编辑不会覆盖现有助手。 */
    suspend fun importCopy(db: MuseDb, bundle: MuseConfigBundle, plugins: List<ConfigInstalledPlugin>): Boolean = db.withTransaction {
        val scopedSeed = bundle.copy(exportedAt = 1, sourceAppVersion = "muse")
        val copyId = UUID.nameUUIDFromBytes(ConfigBundleCodec.encode(scopedSeed).encodeToByteArray()).toString()
        val existing = existingState(db, bundle, plugins)
        val preview = ConfigBundlePreflight.inspect(bundle, existing)
        if (db.assistantDao().getById(copyId) != null) return@withTransaction false
        if (preview.newItems.isEmpty() && preview.sameIdDifferentContentItems.isEmpty()) return@withTransaction false
        val assistantId = copyId
        val now = System.currentTimeMillis()
        val blockedPlugins = preview.unresolvedDependencies.filter { it.kind == ConfigDependencyKind.PLUGIN }.map { it.id }.toSet()
        val availableSkills = existing.skills.map { it.id }.toSet()
        val skillIds = bundle.skillRefs.filter { it.id in availableSkills && it.pluginId !in blockedPlugins }.map { it.id }
            .ifEmpty {
                // 旧版空列表表示全部共享技能。保留未解析标记，禁止同名技能绕过依赖校验。
                bundle.skillRefs.map { ref -> ToolSchemaRules.UNRESOLVED_SKILL_PREFIX + ref.id }
            }
        // 让导入的词条只影响这个助手，避免便携包改变其他会话的上下文。
        val books = bundle.worldBookEntries.map { entry ->
            WorldBookEntryEntity(
                id = UUID.nameUUIDFromBytes("bundle:$assistantId:${entry.stableId}".encodeToByteArray()).toString(),
                name = entry.name,
                keywordsJson = WorldBookRepository.encodeKeywords(entry.keywords),
                content = entry.content,
                priority = entry.priority,
                enabled = entry.enabled,
                caseSensitive = entry.caseSensitive,
                wholeWord = entry.wholeWord,
                isRegex = entry.isRegex,
                alwaysActive = entry.alwaysActive,
                scanDepth = entry.scanDepth,
                injectTarget = entry.injectTarget,
                injectPosition = entry.injectPosition,
                insertionDepth = entry.insertionDepth,
                assistantId = assistantId,
                createdAt = now,
                updatedAt = now,
            )
        }
        db.assistantDao().upsert(
            PersonaCardCodec.toNewEntity(bundle.assistant.persona).copy(
                id = assistantId,
                skillIdsJson = AppJson.encodeToString(skillIds),
            ),
        )
        books.forEach { book -> db.worldBookDao().upsert(book) }
        true
    }
}
