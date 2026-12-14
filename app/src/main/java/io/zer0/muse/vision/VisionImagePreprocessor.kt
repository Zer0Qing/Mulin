package io.zer0.muse.vision

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.Base64
import io.zer0.common.Logger
import io.zer0.muse.data.media.base64MediaInput
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.security.MessageDigest

/**
 * v1.0.5 视觉辅助重写:图片预处理器。
 *
 * 职责:
 *  - 对 base64 图片做尺寸压缩(最长边 ≤ [POLICY.maxDimension])和 JPEG 质量压缩
 *  - 通过 magic bytes 嗅探真实 MIME 类型(不信任声明)
 *  - 按图片数量分摊单图预算,超出 [POLICY.totalBase64BudgetBytes] 总预算抛错
 *  - 对非 JPEG/PNG/WebP/GIF 的图片统一转 JPEG
 *
 * 实现要点:
 *  - 缩放压缩用 [Bitmap.compress],不依赖浏览器 Canvas
 *  - 单图 4.5MB + 总 24MB,Android 端 JPEG 压缩通常比浏览器更紧凑
 *  - Base64 输入预检后流式解码，先读边界再按采样尺寸读取像素
 */
object VisionImagePreprocessor {

    private const val TAG = "VisionImagePreprocessor"
    private val imageDecoders = Semaphore(1)

    /**
     * 图片输入策略。
     *
     * 数值含义:
     *  - [maxDimension] 2000:最长边 2000px。足够清晰,又控制 base64 体积。
     *  - [maxImageBase64Bytes] 4.5MB:单张 base64 上限。超过则继续压缩到该体积内。
     *  - [totalBase64BudgetBytes] 24MB:整个请求 base64 总预算(provider 端 32MB cap 的安全余量)。
     *  - [jpegQuality] 80:质量与体积的平衡点。
     */
    object POLICY {
        const val maxDimension = 2000
        const val maxImageBase64Bytes = 4_500_000 // 4.5MB
        const val totalBase64BudgetBytes = 24_000_000 // 24MB
        const val jpegQuality = 80
    }

    /**
     * 预处理结果。
     *
     * @param base64 预处理后的 base64(无 data: 前缀)
     * @param mimeType 嗅探到的真实 MIME 类型
     * @param originalWidth 原图宽度(px),解码失败为 0
     * @param originalHeight 原图高度(px)
     * @param resizedWidth 压缩后宽度(px)
     * @param resizedHeight 压缩后高度(px)
     */
    data class PreparedImage(
        val base64: String,
        val mimeType: String,
        val originalWidth: Int,
        val originalHeight: Int,
        val resizedWidth: Int,
        val resizedHeight: Int,
    )

    /** Preflight the input budget and sample before allocating pixels. */
    suspend fun prepareSingle(imageBase64: String, imageCount: Int = 1): PreparedImage? = withContext(Dispatchers.IO) {
        if (imageBase64.isEmpty() || imageBase64.length > POLICY.totalBase64BudgetBytes) {
            return@withContext null
        }
        imageDecoders.withPermit {
            runCatching { decodeImage(imageBase64, computePerImageBudget(imageCount)) }
                .onFailure { Logger.w(TAG, "图片预处理失败", it) }
                .getOrNull()
        }
    }

    private fun decodeImage(encoded: String, outputBudget: Int): PreparedImage? {
        val offset = if (encoded.startsWith("data:image/", ignoreCase = true)) {
            val separator = encoded.indexOf(',')
            if (separator !in 12..100 || !encoded.substring(0, separator).endsWith(";base64", ignoreCase = true)) return null
            separator + 1
        } else {
            0
        }
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        base64MediaInput(encoded, offset).buffered().use { BitmapFactory.decodeStream(it, null, bounds) }
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null

        val targetMaxDim = POLICY.maxDimension
        var sample = 1
        while (bounds.outWidth / sample > targetMaxDim || bounds.outHeight / sample > targetMaxDim) sample *= 2

        val options = BitmapFactory.Options().apply { inSampleSize = sample }
        val bitmap = base64MediaInput(encoded, offset).buffered().use { BitmapFactory.decodeStream(it, null, options) }
            ?: return null
        var resized = bitmap
        try {
            if (maxOf(bitmap.width, bitmap.height) > targetMaxDim) {
                val scale = targetMaxDim.toDouble() / maxOf(bitmap.width, bitmap.height)
                resized = Bitmap.createScaledBitmap(
                    bitmap,
                    (bitmap.width * scale).toInt().coerceAtLeast(1),
                    (bitmap.height * scale).toInt().coerceAtLeast(1),
                    true,
                )
            }
            val compressed = compressToBudget(resized, POLICY.jpegQuality, outputBudget / 4 * 3)
            if (compressed.isEmpty() || compressed.size > outputBudget / 4 * 3) return null
            return PreparedImage(
                base64 = Base64.encodeToString(compressed, Base64.NO_WRAP),
                mimeType = "image/jpeg",
                originalWidth = bounds.outWidth,
                originalHeight = bounds.outHeight,
                resizedWidth = resized.width,
                resizedHeight = resized.height,
            )
        } finally {
            if (resized !== bitmap) resized.recycle()
            bitmap.recycle()
        }
    }

    /**
     * 批量预处理多张图片,校验总预算。
     *
     * @param images 原始 base64 列表
     * @return 预处理后的图片列表(失败的图片被丢弃);若总预算超限抛 [VisionImagePreprocessException]
     */
    suspend fun prepareBatch(images: List<String>): List<PreparedImage> = withContext(Dispatchers.IO) {
        if (images.isEmpty()) return@withContext emptyList()
        val count = images.size
        val results = mutableListOf<PreparedImage>()
        var totalBytes = 0L

        for ((index, img) in images.withIndex()) {
            val prepared = prepareSingle(img, count) ?: run {
                Logger.w(TAG, "第 ${index + 1} 张图片预处理失败")
                continue
            }
            totalBytes += prepared.base64.length
            if (totalBytes > POLICY.totalBase64BudgetBytes) {
                throw VisionImagePreprocessException(
                    "压缩后图片总大小(${totalBytes / 1024}KB)超过预算(${POLICY.totalBase64BudgetBytes / 1024}KB)",
                )
            }
            results.add(prepared)
        }
        results
    }

    /** 计算单图预算:总预算按图片数量均分,但不超过单图上限。 */
    private fun computePerImageBudget(imageCount: Int): Int {
        val safeCount = imageCount.coerceAtLeast(1)
        return minOf(
            POLICY.maxImageBase64Bytes,
            POLICY.totalBase64BudgetBytes / safeCount,
        )
    }

    /**
     * JPEG 压缩到预算内:从 [startQuality] 递减质量,直到体积 ≤ [maxBytes] 或质量降到 30。
     */
    private fun compressToBudget(bitmap: Bitmap, startQuality: Int, maxBytes: Int): ByteArray {
        var quality = startQuality.coerceIn(30, 100)
        var bytes: ByteArray
        do {
            val baos = ByteArrayOutputStream()
            if (!bitmap.compress(Bitmap.CompressFormat.JPEG, quality, baos)) return ByteArray(0)
            bytes = baos.toByteArray()
            if (bytes.size <= maxBytes || quality <= 30) return bytes
            quality -= 10
        } while (true)
    }

    /**
     * 通过 base64 头部字符(magic bytes)嗅探 MIME 类型。
     *
     * 支持的格式:JPEG / PNG / GIF / WebP,其他回退 image/jpeg。
     */
    fun sniffMimeType(base64: String): String {
        val trimmed = base64.trim()
        return when {
            trimmed.startsWith("/9j/") -> "image/jpeg"
            trimmed.startsWith("iVBOR") -> "image/png"
            trimmed.startsWith("R0lGOD") -> "image/gif"
            trimmed.startsWith("UklGR") -> "image/webp"
            else -> "image/jpeg"
        }
    }

    /**
     * 计算图片 base64 的短 hash(用于缓存 key)。
     * 取 SHA-256 前 16 字符,足够区分不同图片。
     */
    fun hashShort(base64: String): String {
        if (base64.isBlank()) return "empty"
        val digest = MessageDigest.getInstance("SHA-256")
        val bytes = digest.digest(base64.toByteArray())
        return bytes.take(8).joinToString("") { "%02x".format(it) }
    }
}

/**
 * 图片预处理异常(总预算超限等)。
 */
class VisionImagePreprocessException(message: String) : Exception(message)
