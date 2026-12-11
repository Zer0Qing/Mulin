package io.zer0.muse.data.config

import android.content.Context
import android.net.Uri
import io.zer0.common.Logger
import io.zer0.muse.BuildConfig
import io.zer0.muse.data.assistant.AssistantEntity
import io.zer0.muse.data.skill.SkillEntity
import io.zer0.muse.worldbook.WorldBookEntryEntity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.InputStream

/**
 * 最小配置包的构建与文件读写。
 *
 * 文件格式是单个 UTF-8 JSON，不上 zip：配置包只含声明，不含头像/附件等二进制；
 * 单一 JSON 便于用户在导入前直接查看内容，也便于严格 schema 校验。
 */
object ConfigBundleExporter {
    private const val TAG = "ConfigBundleExporter"
    const val MIME_TYPE = "application/x-muse-config"
    const val FILE_EXTENSION = "muse-config"

    /**
     * 从用户选中的对象构建配置包。未选中的世界书/技能不会进入包。
     *
     * @param worldBookEntries 只能包含全局条目或绑定到 [assistant] 的条目
     * @param skills 只导出引用；实现代码不会进入包
     */
    fun build(
        assistant: AssistantEntity,
        worldBookEntries: List<WorldBookEntryEntity>,
        skills: List<SkillEntity>,
        pluginRequirements: List<BundlePluginRequirement> = emptyList(),
        sourceAppVersion: String = BuildConfig.VERSION_NAME,
        exportedAt: Long = System.currentTimeMillis(),
    ): MuseConfigBundle {
        require(assistant.id.isNotBlank()) { "助手缺少稳定 ID" }
        require(worldBookEntries.all { it.assistantId == null || it.assistantId == assistant.id }) {
            "只能导出自有或全局的世界书条目"
        }
        val selectedWorldBooks = worldBookEntries.distinctBy { it.id }.sortedBy { it.id }
        val selectedSkills = skills.distinctBy { it.id }.sortedBy { it.id }
        val requirements = pluginRequirements.distinctBy { it.id }.sortedBy { it.id }
        val worldBookIds = selectedWorldBooks.map { it.id }
        val skillIds = selectedSkills.map { it.id }
        return MuseConfigBundle(
            exportedAt = exportedAt,
            sourceAppVersion = sourceAppVersion,
            assistant = ConfigBundleMapper.assistant(assistant, worldBookIds, skillIds),
            worldBookEntries = selectedWorldBooks.map { ConfigBundleMapper.worldBook(it, assistant.id) },
            skillRefs = selectedSkills.map(ConfigBundleMapper::skillRef),
            pluginRequirements = requirements,
        )
    }

    suspend fun export(context: Context, bundle: MuseConfigBundle, outputUri: Uri): Result<Unit> =
        withContext(Dispatchers.IO) {
            runCatching {
                val bytes = ConfigBundleCodec.encode(bundle).toByteArray(Charsets.UTF_8)
                context.contentResolver.openOutputStream(outputUri)?.use { output ->
                    output.write(bytes)
                    output.flush()
                } ?: error("无法写入配置包目标 URI")
            }.onFailure { error ->
                Logger.w(TAG, "export failed: " + error.message)
            }
        }

    /** 只读取和校验，不写数据库；供导入预览入口使用。 */
    suspend fun read(context: Context, inputUri: Uri): ConfigBundleParse = withContext(Dispatchers.IO) {
        val bytes = try {
            context.contentResolver.openInputStream(inputUri)?.use { input ->
                readLimited(input, ConfigBundleCodec.MAX_BUNDLE_BYTES)
            } ?: return@withContext ConfigBundleParse.Invalid("无法读取配置包")
        } catch (error: java.io.IOException) {
            Logger.w(TAG, "read failed: " + error.message)
            return@withContext ConfigBundleParse.Invalid("无法读取配置包")
        }
        if (bytes == null) {
            return@withContext ConfigBundleParse.Invalid("配置包超过大小上限")
        }
        ConfigBundleCodec.decode(bytes.toString(Charsets.UTF_8))
    }

    private fun readLimited(input: InputStream, limit: Int): ByteArray? {
        val output = ByteArrayOutputStream()
        val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
        var total = 0
        while (true) {
            val count = input.read(buffer)
            if (count < 0) break
            total += count
            if (total > limit) return null
            output.write(buffer, 0, count)
        }
        return output.toByteArray()
    }
}
