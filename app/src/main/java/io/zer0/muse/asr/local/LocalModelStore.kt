package io.zer0.muse.asr.local

import android.content.Context
import io.zer0.common.Logger
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.attribute.BasicFileAttributes
import java.nio.file.attribute.FileTime

/**
 * 本地语音模型文件管理：位置、完整性检查、删除。
 *
 * 模型在不在是文件系统事实，不写进 DataStore（避免两份状态漂移）——
 * 所有"是否可用"的判定都落在 [isReady] 这一个函数上。
 *
 * 目录结构：`filesDir/local_asr/model.int8.onnx` + `tokens.txt`。
 * VAD 模型（silero_vad.onnx）首版不下不用，目录里出现也不影响判定。
 */
internal object LocalModelStore {

    private const val TAG = "LocalModelStore"
    private const val DIR_NAME = "local_asr"

    const val MODEL_FILE = "model.int8.onnx"
    const val TOKENS_FILE = "tokens.txt"

    /** 模型目录（不自动创建；创建交给下载/导入流程）。 */
    fun modelDir(context: Context): File = File(context.filesDir, DIR_NAME)

    fun modelFile(context: Context): File = File(modelDir(context), MODEL_FILE)

    fun tokensFile(context: Context): File = File(modelDir(context), TOKENS_FILE)

    private data class Stamp(val path: String, val size: Long, val modified: FileTime, val key: String)

    private fun stamp(file: File, size: Long): Stamp? {
        if (file.length() != size) return null
        val attrs = Files.readAttributes(file.toPath(), BasicFileAttributes::class.java, LinkOption.NOFOLLOW_LINKS)
        if (!attrs.isRegularFile || attrs.size() != size) return null
        return Stamp(file.absolutePath, size, attrs.lastModifiedTime(), attrs.fileKey().toString())
    }

    @Volatile private var verifiedModel: Stamp? = null

    @Volatile private var verifiedTokens: Stamp? = null

    // Opening a model page verifies the bytes. Microphone controls only check the verified file identities.
    private fun valid(file: File, model: Boolean, verify: Boolean): Boolean {
        val size = if (model) LocalModelDownloader.MODEL_BYTES else LocalModelDownloader.TOKENS_BYTES
        val hash = if (model) LocalModelDownloader.MODEL_SHA256 else LocalModelDownloader.TOKENS_SHA256
        return try {
            val before = stamp(file, size)
            if (!verify) return before != null && before == (if (model) verifiedModel else verifiedTokens)
            val ok = before != null && matchesSpeechArtifact(file, size, hash) && before == stamp(file, size)
            if (model) verifiedModel = before.takeIf { ok } else verifiedTokens = before.takeIf { ok }
            ok
        } catch (error: IOException) {
            Logger.w(TAG, "无法核对语音模型文件", error)
            false
        }
    }

    fun isReady(context: Context): Boolean = valid(modelFile(context), model = true, verify = false) &&
        valid(tokensFile(context), model = false, verify = false)

    fun verifyFiles(context: Context): Boolean {
        val model = valid(modelFile(context), model = true, verify = true)
        val tokens = valid(tokensFile(context), model = false, verify = true)
        return model && tokens && isReady(context)
    }

    /**
     * 下载/导入前的落位校验：模型文件存在但词表缺失时提示重新获取完整包。
     * 用于设置页区分「未下载」和「下载不完整」。
     */
    fun status(context: Context): ModelStatus = when {
        isReady(context) -> ModelStatus.READY
        modelDir(context).listFiles().isNullOrEmpty() -> ModelStatus.NOT_DOWNLOADED
        else -> ModelStatus.INCOMPLETE
    }

    enum class ModelStatus { NOT_DOWNLOADED, READY, INCOMPLETE }

    internal data class Snapshot(val status: ModelStatus, val bytes: Long, val remaining: Long)

    fun snapshot(context: Context): Snapshot {
        verifyFiles(context)
        return Snapshot(
            status(context),
            modelDir(context).listFiles().orEmpty().filter(File::isFile).sumOf(File::length),
            remainingBytes(context),
        )
    }

    fun remainingBytes(context: Context): Long = remainingBytes(modelFile(context), LocalModelDownloader.MODEL_BYTES) +
        remainingBytes(tokensFile(context), LocalModelDownloader.TOKENS_BYTES)

    private fun remainingBytes(file: File, size: Long): Long {
        val part = File(file.parentFile, "${file.name}.part")
        if (valid(file, model = file.name == MODEL_FILE, verify = false)) return 0L
        val bytes = part.takeIf(File::isFile)?.length() ?: 0L
        return size - (bytes.takeIf { it in 1L..size } ?: 0L)
    }

    /**
     * 删除模型文件（设置页「删除」入口）。返回是否全部清除成功。
     * 删完状态回到 [ModelStatus.NOT_DOWNLOADED]。
     */
    fun delete(context: Context): Boolean {
        val dir = modelDir(context)
        try {
            val files = dir.listFiles() ?: return !dir.exists()
            // If a leftover download cannot be removed, keep the completed model and vocabulary together.
            for (file in files.sortedBy { it.name == MODEL_FILE || it.name == TOKENS_FILE }) {
                if (!file.delete() && file.exists()) {
                    Logger.w(TAG, "删除模型文件失败: ${file.name}")
                    return false
                }
            }
            return true
        } finally {
            LocalModelStoreBridge.refresh()
        }
    }

    /** 读入词表（[SenseVoiceTokens.parse]）。文件缺失抛异常，调用方转用户可见错误。 */
    fun loadTokens(context: Context): Map<Int, String> {
        val file = tokensFile(context)
        if (!file.isFile) throw IllegalStateException("词表文件不存在: ${file.absolutePath}")
        return SenseVoiceTokens.parse(file.readText(Charsets.UTF_8))
    }

    /**
     * 手动导入（Batch 1 验证路径）：把外部模型文件复制进模型目录。
     * 正式下载通道（Batch 2 的 LocalModelDownloader）完成后仍保留：用户从
     * PC 拷模型是真实场景（241 MB 在手机流量下不现实）。
     *
     * @return 导入后的完整校验结果
     */
    fun importModel(context: Context, modelSource: File, tokensSource: File): Result<Unit> = runCatching {
        check(matchesSpeechArtifact(modelSource, LocalModelDownloader.MODEL_BYTES, LocalModelDownloader.MODEL_SHA256))
        check(matchesSpeechArtifact(tokensSource, LocalModelDownloader.TOKENS_BYTES, LocalModelDownloader.TOKENS_SHA256))
        val dir = modelDir(context)
        if (!dir.isDirectory) dir.mkdirs()
        modelSource.copyTo(modelFile(context), overwrite = true)
        tokensSource.copyTo(tokensFile(context), overwrite = true)
        check(verifyFiles(context)) { "导入后完整性检查未通过" }
    }.onFailure { Logger.w(TAG, "手动导入模型失败: ${it.message}") }
        .onSuccess {
            // 导入成功同样改变可用性
            LocalModelStoreBridge.refresh()
        }
}
