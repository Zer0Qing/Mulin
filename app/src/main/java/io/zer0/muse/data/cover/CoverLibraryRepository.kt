package io.zer0.muse.data.cover

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import io.zer0.common.AppJson
import io.zer0.common.Logger
import io.zer0.common.ProcessWriteGate
import io.zer0.common.Result
import io.zer0.common.resultOf
import io.zer0.muse.data.AtomicFileStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import java.io.File
import java.io.InputStream
import java.util.UUID

private val imageExtensions = setOf("jpg", "jpeg", "png", "webp")

internal fun isCoverImageName(name: String): Boolean = name.isNotBlank() && name.none { it == '/' || it == '\\' || it.isISOControl() } &&
    name.substringAfterLast('.', "").lowercase() in imageExtensions

/**
 * 封面条目数据模型。
 *
 * @param id UUID(唯一标识符)
 * @param fileName 磁盘文件名,如 "cover_abc123.jpg"
 * @param source 来源: "local"(相册导入) / "generated"(AI 生成) / "imported"
 * @param width 像素宽(生图时记录;导入时为压缩后宽度)
 * @param height 像素高
 * @param addedAt 入库时间戳
 */
@Serializable
data class CoverItem(
    val id: String,
    val fileName: String,
    val source: String,
    val width: Int = 0,
    val height: Int = 0,
    val addedAt: Long,
    val favorite: Boolean = false,
)

/**
 * v1.0.53: 封面图库仓库(封面工作流的封面库)。
 *
 * 存储结构:
 *  - 图片文件: `filesDir/covers/<fileName>`(统一 JPEG,最长边 ≤ [MAX_DIMENSION])
 *  - 清单文件: `filesDir/covers/manifest.json`(JSON 序列化的 [CoverItem] 列表)
 *
 * 设计要点:
 *  - 清单读写用 [Mutex] 保护,IO 在 [Dispatchers.IO]
 *  - 导入/生成统一压缩:最长边缩到 [MAX_DIMENSION](1600),JPEG 质量 85
 *  - 超大图先 inSampleSize 降采样防 OOM
 *  - manifest 原子写(temp + rename),防写中途崩溃损坏清单
 *
 * @param appContext 应用 Context(用于 filesDir)
 */
class CoverLibraryRepository(private val appContext: Context) {

    /** covers 根目录(`filesDir/covers`)。 */
    private val rootDir: File get() = File(appContext.filesDir, "covers").apply { if (!exists()) mkdirs() }

    /** 清单文件(`filesDir/covers/manifest.json`)。 */
    private val manifestFile: File get() = File(rootDir, "manifest.json")

    /** 清单读写互斥锁(保证并发导入/删除/生成的原子性)。 */
    private val manifestMutex = Mutex()
    private val changes = MutableStateFlow(0L)
    internal val changeVersion = changes.asStateFlow()

    companion object {
        private const val TAG = "CoverLibraryRepository"

        /** 封面最长边上限(像素)。 */
        const val MAX_DIMENSION = 1600

        /** JPEG 压缩质量。 */
        const val JPEG_QUALITY = 85

        /** 解码时的目标采样边(超过此尺寸先 inSampleSize)。 */
        private const val SAMPLE_THRESHOLD = 4096
    }

    /** 列出全部封面,按时间倒序。 */
    suspend fun listCovers(): List<CoverItem> = withContext(Dispatchers.IO) {
        manifestMutex.withLock { readManifest().filter { getCoverFile(it) != null } }.sortedByDescending { it.addedAt }
    }

    /**
     * 从 SAF Uri 导入一张图片为封面(压缩到最长边 [MAX_DIMENSION],JPEG)。
     *
     * @param uri 内容 Uri(相册/文件选择器)
     * @return 导入的 [CoverItem];失败时返回 Error
     */
    suspend fun importFromUri(uri: Uri): Result<CoverItem> = withContext(Dispatchers.IO) {
        resultOf {
            val bitmap = decodeSampledBitmap { appContext.contentResolver.openInputStream(uri) }
                ?: error("Could not decode the selected image")
            saveCover(bitmap, "local")
        }.onError { _, error -> Logger.w(TAG, "Could not import a cover image", error) }
    }

    internal suspend fun registerGenerated(file: File): Result<CoverItem> = withContext(Dispatchers.IO) {
        resultOf {
            val bitmap = decodeSampledBitmap { file.inputStream() } ?: error("Could not decode the generated image")
            saveCover(bitmap, "generated")
        }.onError { _, error -> Logger.w(TAG, "Could not save a generated cover image", error) }
    }

    private suspend fun saveCover(bitmap: Bitmap, source: String): CoverItem {
        val id = UUID.randomUUID().toString()
        val item = CoverItem(id, "cover_$id.jpg", source, bitmap.width, bitmap.height, System.currentTimeMillis())
        val target = File(rootDir, item.fileName)
        var published = false
        try {
            target.outputStream().use { output ->
                check(bitmap.compress(Bitmap.CompressFormat.JPEG, JPEG_QUALITY, output)) { "Could not encode the cover image" }
            }
            manifestMutex.withLock {
                writeManifest(readManifest() + item)
                published = true
                changes.update { it + 1 }
            }
            return item
        } finally {
            bitmap.recycle()
            if (!published && target.exists() && !target.delete()) {
                Logger.w(TAG, "Could not remove an unpublished cover image")
            }
        }
    }

    internal suspend fun setFavorite(id: String, favorite: Boolean, restoreGeneration: Long): Boolean = withContext(Dispatchers.IO) {
        manifestMutex.withLock {
            if (ProcessWriteGate.restoring || ProcessWriteGate.generation != restoreGeneration) return@withLock false
            val items = readManifest()
            val target = items.firstOrNull { it.id == id && getCoverFile(it) != null } ?: return@withLock false
            if (target.favorite != favorite) {
                writeManifest(items.map { if (it.id == id) it.copy(favorite = favorite) else it })
                changes.update { it + 1 }
            }
            true
        }
    }

    suspend fun deleteCover(id: String): Boolean = withContext(Dispatchers.IO) {
        manifestMutex.withLock {
            val current = readManifest()
            val target = current.firstOrNull { it.id == id } ?: return@withLock false
            val file = getCoverFile(target)
            writeManifest(current.filterNot { it.id == id })
            if (file != null && !file.delete() && file.exists()) {
                writeManifest(current)
                Logger.w(TAG, "Could not remove a cover image")
                false
            } else {
                changes.update { it + 1 }
                true
            }
        }
    }

    fun getCoverFile(item: CoverItem): File? = getCoverFile(item.fileName)

    internal fun getCoverFile(fileName: String): File? {
        if (!isCoverImageName(fileName)) return null
        return resultOf {
            val root = rootDir.canonicalFile
            val file = File(root, fileName).canonicalFile
            file.takeIf { it.parentFile == root && it.isFile }
        }.onError { _, error -> Logger.w(TAG, "Could not resolve a local cover image", error) }.getOrNull()
    }

    suspend fun getById(id: String): CoverItem? = withContext(Dispatchers.IO) {
        manifestMutex.withLock { readManifest() }.firstOrNull { it.id == id }
    }

    // ── 内部实现 ─────────────────────────────────────────────────────────

    /**
     * 解码并压缩图片:先 inSampleSize 粗降(>4096 时),再精确缩放到最长边 1600。
     */
    private fun decodeSampledBitmap(open: () -> InputStream?): Bitmap? {
        // 第一次解码:只读尺寸
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        val source = open() ?: return null
        source.use { input ->
            BitmapFactory.decodeStream(input, null, bounds)
        }
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null

        // 计算采样率:最长边 > SAMPLE_THRESHOLD 时按比例粗降
        var sampleSize = 1
        val longest = maxOf(bounds.outWidth, bounds.outHeight)
        while (longest / (sampleSize * 2) >= SAMPLE_THRESHOLD) sampleSize *= 2

        val opts = BitmapFactory.Options().apply {
            inSampleSize = sampleSize
        }
        val full = open()?.use { input ->
            BitmapFactory.decodeStream(input, null, opts)
        } ?: return null

        // 精确缩放:最长边 > MAX_DIMENSION 时缩
        val w = full.width
        val h = full.height
        if (maxOf(w, h) <= MAX_DIMENSION) return full

        val scale = MAX_DIMENSION.toFloat() / maxOf(w, h)
        val scaled = Bitmap.createScaledBitmap(
            full,
            (w * scale).toInt().coerceAtLeast(1),
            (h * scale).toInt().coerceAtLeast(1),
            true,
        )
        if (scaled !== full && !full.isRecycled) full.recycle()
        return scaled
    }

    /** 读取清单文件(调用方需持锁)。清单不存在或解析失败返回空列表。 */
    private fun readManifest(): List<CoverItem> {
        if (!manifestFile.exists()) return emptyList()
        return AppJson.decodeFromString(ListSerializer(CoverItem.serializer()), manifestFile.readText())
    }

    private fun writeManifest(items: List<CoverItem>) {
        val json = AppJson.encodeToString(ListSerializer(CoverItem.serializer()), items)
        AtomicFileStore.writeText(manifestFile, json)
    }
}
