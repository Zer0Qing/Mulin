package io.zer0.muse.data.media

import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.util.Base64
import android.util.Base64InputStream
import android.webkit.MimeTypeMap
import androidx.core.content.FileProvider
import io.zer0.common.Hashing
import io.zer0.common.Logger
import io.zer0.muse.R
import io.zer0.muse.ui.common.SsrfGuard
import io.zer0.muse.util.ShareIntentHelper
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import okhttp3.OkHttpClient
import okhttp3.Dns
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Request
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.net.Proxy
import java.net.UnknownHostException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.UUID
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume

/** Locally persisted media file metadata produced by [MediaAssetStorage]. */
data class StoredMediaFile(
    val localPath: String,
    val thumbnailPath: String? = null,
    val remoteUrl: String? = null,
    val mimeType: String,
    val width: Int = 0,
    val height: Int = 0,
    val durationMs: Long = 0L,
)

internal enum class ReviewedMediaFormat(val extension: String, val mimeType: String, val kind: String) {
    PNG("png", "image/png", MediaGenTaskEntity.KIND_IMAGE),
    JPEG("jpg", "image/jpeg", MediaGenTaskEntity.KIND_IMAGE),
    WEBP("webp", "image/webp", MediaGenTaskEntity.KIND_IMAGE),
    GIF("gif", "image/gif", MediaGenTaskEntity.KIND_IMAGE),
    MP4("mp4", "video/mp4", MediaGenTaskEntity.KIND_VIDEO);

    fun matches(bytes: ByteArray): Boolean = when (this) {
        PNG -> hasBytesAt(bytes, 0, 0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A)
        JPEG -> hasBytesAt(bytes, 0, 0xFF, 0xD8, 0xFF)
        WEBP -> hasBytesAt(bytes, 0, 0x52, 0x49, 0x46, 0x46) && hasBytesAt(bytes, 8, 0x57, 0x45, 0x42, 0x50)
        GIF -> hasBytesAt(bytes, 0, 0x47, 0x49, 0x46, 0x38) && bytes.getOrNull(5) == 0x61.toByte()
        MP4 -> bytes.size >= 12 && hasBytesAt(bytes, 4, 0x66, 0x74, 0x79, 0x70)
    }

    companion object {
        fun fromFileName(name: String): ReviewedMediaFormat? = entries.firstOrNull { it.extension == name.substringAfterLast('.').lowercase() }
    }
}

internal data class ReviewedMediaBytes(val format: ReviewedMediaFormat, val bytes: ByteArray)

internal sealed interface StudioImageWrite {
    data class Saved(val file: StoredMediaFile) : StudioImageWrite
    data object RetryDownload : StudioImageWrite
    data object Unavailable : StudioImageWrite
}

internal data class PreviewMediaFile(val file: File, val mimeType: String)

internal fun MediaGenAssetEntity.previewRemoteUrl(): HttpUrl? =
    remoteUrl?.trim()?.toHttpUrlOrNull()?.takeIf { it.username.isEmpty() && it.password.isEmpty() }

internal fun readableMediaFile(path: String): File? =
    File(path).takeIf { path.isNotBlank() && it.isFile && it.canRead() && it.length() > 0 }

private fun inferImageMime(bytes: ByteArray, hint: String): String {
    val detected = when {
        hasBytesAt(bytes, 0, 0xFF, 0xD8) -> "image/jpeg"
        hasBytesAt(bytes, 0, 0x89, 0x50, 0x4E, 0x47) -> "image/png"
        hasBytesAt(bytes, 0, 0x47, 0x49, 0x46) -> "image/gif"
        hasBytesAt(bytes, 0, 0x52, 0x49, 0x46, 0x46) &&
            hasBytesAt(bytes, 8, 0x57, 0x45, 0x42, 0x50) -> "image/webp"
        else -> null
    }
    if (detected != null) return detected
    val lower = hint.lowercase()
    return when {
        lower.contains("image/jpeg") || lower.endsWith(".jpg") || lower.endsWith(".jpeg") -> "image/jpeg"
        lower.contains("image/webp") || lower.endsWith(".webp") -> "image/webp"
        lower.contains("image/gif") || lower.endsWith(".gif") -> "image/gif"
        else -> "image/png"
    }
}

private fun hasBytesAt(bytes: ByteArray, offset: Int, vararg expected: Int): Boolean =
    expected.indices.all { index ->
        offset + index < bytes.size &&
            (bytes[offset + index].toInt() and 0xFF) == expected[index]
    }

internal fun videoMimeType(file: File): String =
    MimeTypeMap.getSingleton().getMimeTypeFromExtension(file.extension.lowercase())
        ?.takeIf { it.startsWith("video/") } ?: "video/mp4"

internal fun MediaMetadataRetriever.readBoundedVideoFrame(timeUs: Long, option: Int, maxEdge: Int): Bitmap? {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
        return getScaledFrameAtTime(timeUs, option, maxEdge, maxEdge)
    }
    // API 26 only exposes source-size frames, so unsupported sizes fall back to the placeholder.
    val width = extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull() ?: return null
    val height = extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull() ?: return null
    if (width !in 1..maxEdge || height !in 1..maxEdge) return null
    return getFrameAtTime(timeUs, option)
}

/**
 * Local file persistence, thumbnail extraction, system gallery export, and sharing for
 * generated images and videos under `filesDir/media_studio/`.
 */
class MediaAssetStorage(
    private val context: Context,
    private val httpClient: OkHttpClient,
) {
    private val rootDir: File get() = File(context.filesDir, ROOT_FOLDER).apply { mkdirs() }
    private val imagesDir: File get() = File(rootDir, "images").apply { mkdirs() }
    private val videosDir: File get() = File(rootDir, "videos").apply { mkdirs() }
    private val thumbsDir: File get() = File(rootDir, "thumbs").apply { mkdirs() }
    private val refsDir: File get() = File(rootDir, "refs").apply { mkdirs() }
    private val previewClient by lazy {
        httpClient.newBuilder()
            .proxy(Proxy.NO_PROXY)
            .dns { host ->
                Dns.SYSTEM.lookup(host).takeIf { addresses -> addresses.none(SsrfGuard::isPrivateAddress) }
                    ?: throw UnknownHostException("Private preview destination rejected")
            }
            .followRedirects(false)
            .followSslRedirects(false)
            .callTimeout(45, TimeUnit.SECONDS)
            .build()
    }

    internal suspend fun prepareCreationPreview(asset: MediaGenAssetEntity): PreviewMediaFile? = runInterruptible(Dispatchers.IO) {
        readableMediaFile(asset.localPath)?.let { return@runInterruptible PreviewMediaFile(it, asset.mimeType) }
        val source = asset.previewRemoteUrl() ?: return@runInterruptible null
        try {
            restorePreviewFile(asset, source)
        } catch (error: IOException) {
            // Provider links can contain expiring access tokens.
            Logger.w(TAG, "Unable to download creation preview: ${error.javaClass.simpleName}")
            null
        }
    }

    private fun restorePreviewFile(asset: MediaGenAssetEntity, source: HttpUrl): PreviewMediaFile? {
        val directory = File(context.cacheDir, "creation-previews")
        if (!directory.isDirectory && !directory.mkdirs() && !directory.isDirectory) return null
        val isVideo = asset.kind == MediaGenTaskEntity.KIND_VIDEO
        val formats = if (isVideo) PREVIEW_VIDEO_FORMATS else PREVIEW_IMAGE_FORMATS
        val name = Hashing.sha256Hex("${asset.id}\n${asset.kind}\n$source")
        formats.forEach { (extension, mime) ->
            val cached = File(directory, "$name.$extension")
            readableMediaFile(cached.path)?.let { return PreviewMediaFile(it, mime) }
        }
        val staged = File.createTempFile("preview-", ".part", directory)
        try {
            val maxBytes = if (isVideo) MAX_VIDEO_BYTES else MAX_IMAGE_BYTES
            val declaredMime = downloadPreview(source, staged, maxBytes) ?: return null
            val mime = (if (isVideo) readPreviewVideoMime(staged, declaredMime) else readPreviewImageMime(staged)) ?: return null
            val extension = formats.entries.firstOrNull { it.value == mime }?.key ?: return null
            val target = File(directory, "$name.$extension")
            Files.move(staged.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
            return PreviewMediaFile(target, mime)
        } finally {
            if (staged.exists() && !staged.delete()) Logger.w(TAG, "Unable to remove partial creation preview")
        }
    }

    private fun downloadPreview(
        initial: HttpUrl,
        target: File,
        maxBytes: Long,
        onTransientFailure: () -> Unit = {},
    ): String? {
        var url = initial
        repeat(PREVIEW_REDIRECT_LIMIT + 1) { hop ->
            if (url.username.isNotEmpty() || url.password.isNotEmpty() || SsrfGuard.isBlocked(url.toString())) return null
            if (initial.isHttps && !url.isHttps) return null
            val next = previewClient.newCall(Request.Builder().url(url).build()).execute().use { response ->
                if (response.code in PREVIEW_REDIRECT_CODES) {
                    return@use response.header("Location")?.let(url::resolve)
                }
                if (response.code != 200) {
                    if (response.code in 500..599 || response.code == 408 || response.code == 429) onTransientFailure()
                    return null
                }
                val body = response.body
                val length = body.contentLength()
                if (length == 0L || length > maxBytes || length > (target.parentFile?.usableSpace ?: 0L)) return null
                if (!body.byteStream().use { copyBoundedFile(it, target, maxBytes) }) return null
                if (length > 0 && target.length() != length) {
                    onTransientFailure()
                    return null
                }
                if (target.length() !in 1..maxBytes) return null
                return body.contentType()?.let { "${it.type}/${it.subtype}" }.orEmpty()
            }
            url = next ?: return null
            if (hop == PREVIEW_REDIRECT_LIMIT) return null
        }
        return null
    }

    private fun readPreviewImageMime(file: File): String? {
        val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.absolutePath, options)
        return options.outMimeType.takeIf { options.outWidth > 0 && options.outHeight > 0 }
    }

    private fun readPreviewVideoMime(file: File, declaredMime: String): String? {
        val retriever = MediaMetadataRetriever()
        return try {
            retriever.setDataSource(file.absolutePath)
            if (retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_HAS_VIDEO) != "yes") return null
            val detected = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_MIMETYPE)
            detected?.takeIf { it in PREVIEW_VIDEO_FORMATS.values }
                ?: declaredMime.takeIf { it in PREVIEW_VIDEO_FORMATS.values }
                ?: "video/mp4"
        } catch (error: RuntimeException) {
            Logger.w(TAG, "Downloaded preview is not a playable video: ${error.javaClass.simpleName}")
            null
        } finally {
            runCatching { retriever.release() }.onFailure { Logger.w(TAG, "Unable to release preview metadata reader", it) }
        }
    }

    /** Persist a generated image from `data:`, `file://`/path, or `http(s)://` URL. */
    suspend fun persistImage(rawSource: String, assetId: String): StoredMediaFile? = withContext(Dispatchers.IO) {
        val remoteUrl = rawSource.takeIf { it.startsWith("http://", true) || it.startsWith("https://", true) }
        val staging = File(imagesDir, "$assetId.part")
        val stored = persistImageFile(rawSource, staging, assetId, MAX_IMAGE_BYTES) ?: return@withContext null
        stored.copy(remoteUrl = remoteUrl)
    }

    internal suspend fun persistStudioImage(source: String, assetId: String): StudioImageWrite = runInterruptible(Dispatchers.IO) {
        val url = source.trim().toHttpUrlOrNull()
        val staging = File(imagesDir, "$assetId.part")
        var transient = false
        val stored = persistImageFile(source, staging, assetId, MAX_IMAGE_BYTES, verifyHeader = true) {
            if (url == null) {
                source.trimStart().startsWith("data:image/", ignoreCase = true) &&
                    writeImageToTarget(source, staging, MAX_IMAGE_BYTES)
            } else {
                try {
                    downloadPreview(url, staging, MAX_IMAGE_BYTES) { transient = true } != null
                } catch (error: java.io.IOException) {
                    Logger.w(TAG, "Studio image download interrupted: " + error.javaClass.simpleName)
                    transient = true
                    false
                }
            }
        }
        when {
            stored != null -> StudioImageWrite.Saved(stored.copy(remoteUrl = url?.toString()))
            transient -> StudioImageWrite.RetryDownload
            else -> StudioImageWrite.Unavailable
        }
    }

    private fun persistImageFile(
        source: String,
        staging: File,
        stem: String,
        maxBytes: Long,
        verifyHeader: Boolean = false,
        write: () -> Boolean = { writeImageToTarget(source, staging, maxBytes) },
    ): StoredMediaFile? {
        return try {
            if (!write()) return null
            val header = staging.inputStream().use { it.readNBytesCompat(12) }
            val mime = if (verifyHeader) {
                ReviewedMediaFormat.entries.firstOrNull {
                    it.kind == MediaGenTaskEntity.KIND_IMAGE && it.matches(header)
                }?.mimeType ?: return null
            } else {
                inferImageMime(header, source.take(128).substringBefore(','))
            }
            val bounds = decodeImageBounds(staging)
            if (bounds.first <= 0 || bounds.second <= 0) return null
            val target = File(staging.parentFile, "$stem.${extensionForMime(mime, defaultExt = "png")}")
            Files.move(staging.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING)
            StoredMediaFile(localPath = target.absolutePath, mimeType = mime, width = bounds.first, height = bounds.second)
        } catch (e: Exception) {
            Logger.w(TAG, "保存图片失败", e)
            null
        } finally {
            if (staging.exists() && !staging.delete()) Logger.w(TAG, "无法清理图片暂存文件")
        }
    }

    private fun InputStream.readNBytesCompat(size: Int): ByteArray =
        java.io.DataInputStream(this).let { input ->
            val header = ByteArray(size)
            var offset = 0
            while (offset < size) {
                val count = input.read(header, offset, size - offset)
                if (count < 0) break
                offset += count
            }
            header.copyOf(offset)
        }

    private fun writeImageToTarget(source: String, target: File, maxBytes: Long): Boolean {
        val first = source.indexOfFirst { !it.isWhitespace() }
        if (first < 0) return false
        if (source.startsWith("data:", startIndex = first)) {
            val comma = source.indexOf(',', startIndex = first)
            if (comma < 0 || !source.regionMatches(comma - 7, ";base64", 0, 7, ignoreCase = true)) return false
            return base64MediaInput(source, comma + 1).use { copyBoundedFile(it, target, maxBytes) }
        }
        val trimmed = source.trim()
        return when {
            trimmed.startsWith("http://", true) || trimmed.startsWith("https://", true) ->
                downloadToFile(trimmed, target, maxBytes)
            trimmed.startsWith("content://") ->
                context.contentResolver.openInputStream(Uri.parse(trimmed))
                    ?.use { copyBoundedFile(it, target, maxBytes) } == true
            else -> {
                val file = localMediaSource(trimmed)
                if (!file.isFile || file.length() !in 1..maxBytes) return false
                file.inputStream().use { copyBoundedFile(it, target, maxBytes) }
            }
        }
    }

    /** Persist a generated video from `http(s)://`, `data:`, or `file://` and extract a first-frame thumbnail. */
    suspend fun persistVideo(rawSource: String, assetId: String): StoredMediaFile? = withContext(Dispatchers.IO) {
        val remoteUrl = rawSource.takeIf { it.startsWith("http://", true) || it.startsWith("https://", true) }
        val target = File(videosDir, "$assetId.mp4")
        val written = if (remoteUrl == null && File(rawSource.trim().removePrefix("file://")).absoluteFile == target.absoluteFile) {
            target.isFile && target.length() > 0L
        } else {
            writeStagedVideo(rawSource, target, stage = File(videosDir, "$assetId.part"))
        }
        if (!written) return@withContext null

        val meta = thumbnailDecoders.withPermit { extractVideoMetadata(target, assetId) }
        StoredMediaFile(
            localPath = target.absolutePath,
            thumbnailPath = meta.thumbnailPath,
            remoteUrl = remoteUrl,
            mimeType = "video/mp4",
            width = meta.width,
            height = meta.height,
            durationMs = meta.durationMs,
        )
    }

    private fun writeStagedVideo(
        source: String,
        target: File,
        maxBytes: Long = MAX_VIDEO_BYTES,
        stage: File? = null,
    ): Boolean {
        return runCatching {
            val staged = stage ?: File.createTempFile("video-", ".part", target.parentFile)
            try {
                if (!writeVideoToTarget(source, staged, maxBytes) || staged.length() !in 1..maxBytes) {
                    return@runCatching false
                }
                java.nio.file.Files.move(
                    staged.toPath(),
                    target.toPath(),
                    java.nio.file.StandardCopyOption.ATOMIC_MOVE,
                    java.nio.file.StandardCopyOption.REPLACE_EXISTING,
                )
                true
            } finally {
                if (staged.exists() && !staged.delete()) Logger.w(TAG, "无法清理视频下载临时文件")
            }
        }.onFailure { Logger.w(TAG, "保存视频文件失败", it) }.getOrDefault(false)
    }

    internal suspend fun prepareVideoFile(source: Uri): File? = runInterruptible(Dispatchers.IO) {
        val scheme = source.scheme?.lowercase()
        if (scheme == "file") {
            return@runInterruptible source.path?.let(::File)?.takeIf { it.isFile && it.canRead() && it.length() > 0 }
        }
        if (scheme !in setOf("http", "https", "content", "data")) return@runInterruptible null

        runCatching {
            val directory = File(context.cacheDir, "video-exports").apply { mkdirs() }
            val extension = videoExtension(source, scheme)
            val file = if (scheme == "content") {
                // A document provider can change the bytes behind the same URI.
                File(directory, "${UUID.randomUUID()}.$extension")
            } else {
                val key = Hashing.sha256Hex(source.toString())
                File(directory, "$key.$extension")
            }
            if (file.isFile && file.length() > 0L) return@runCatching file
            file.takeIf { writeStagedVideo(source.toString(), it, MAX_EXPORTED_VIDEO_BYTES) }
        }.onFailure { Logger.w(TAG, "无法准备视频文件", it) }.getOrNull()
    }

    private fun videoExtension(source: Uri, scheme: String?): String {
        val types = MimeTypeMap.getSingleton()
        val mime = when (scheme) {
            "content" -> context.contentResolver.getType(source)
            "data" -> source.schemeSpecificPart.substringBefore(';')
            else -> null
        }
        val fromMime = mime?.takeIf { it.startsWith("video/") }?.let(types::getExtensionFromMimeType)
        val fromPath = source.lastPathSegment?.substringAfterLast('.', "")?.lowercase().orEmpty()
        return fromMime ?: fromPath.takeIf { types.getMimeTypeFromExtension(it)?.startsWith("video/") == true } ?: "mp4"
    }

    /** Cache a reference image under `refs/` so retry/history stays independent of temporary URIs. */
    suspend fun persistReferenceImage(rawSource: String, taskId: String): String? = withContext(Dispatchers.IO) {
        val trimmed = rawSource.trim()
        if (trimmed.isEmpty()) return@withContext null
        val existingFile = localMediaSource(trimmed)
        if (trimmed.startsWith("/") || trimmed.startsWith("file://")) {
            if (existingFile.isFile && existingFile.length() in 1..MAX_REF_IMAGE_BYTES && isInsideRoot(existingFile)) {
                return@withContext existingFile.absolutePath
            }
        }
        val stem = "ref_$taskId"
        val staging = File(refsDir, "$stem-${UUID.randomUUID()}.part")
        persistImageFile(trimmed, staging, stem, MAX_REF_IMAGE_BYTES)?.localPath
    }

    internal fun hasReusableReference(path: String): Boolean =
        File(path).let { it.isFile && it.canRead() && it.length() in 1..MAX_REF_IMAGE_BYTES && isInsideRoot(it) }

    /** Read a cached reference file path back into a data URI for provider submission. */
    fun readFileAsDataUri(localPath: String): String? {
        val file = File(localPath.removePrefix("file://"))
        if (!file.isFile || file.length() !in 1..MAX_REF_IMAGE_BYTES) return null
        val bytes = runCatching { file.readBytes() }.getOrNull() ?: return null
        val mime = inferImageMime(bytes, file.name)
        return "data:$mime;base64," + Base64.encodeToString(bytes, Base64.NO_WRAP)
    }

    internal suspend fun readReviewedMedia(asset: MediaGenAssetEntity, maxBytes: Int): ReviewedMediaBytes? = withContext(Dispatchers.IO) {
        try {
            val format = ReviewedMediaFormat.entries.firstOrNull { it.mimeType == asset.mimeType && it.kind == asset.kind }
                ?: return@withContext null
            val file = File(asset.localPath).canonicalFile
            val expectedDir = if (asset.kind == MediaGenTaskEntity.KIND_IMAGE) imagesDir.canonicalFile else videosDir.canonicalFile
            if (!isInsideRoot(file) || file.parentFile != expectedDir || file.nameWithoutExtension != asset.id || !file.isFile) return@withContext null
            val size = file.length()
            if (size !in 1L..maxBytes.toLong()) return@withContext null
            val bytes = file.inputStream().use { stream ->
                val buffer = ByteArray(size.toInt())
                var consumed = 0
                while (consumed < buffer.size) {
                    val read = stream.read(buffer, consumed, buffer.size - consumed)
                    if (read <= 0) return@use null
                    consumed += read
                }
                if (stream.read() != -1) return@use null
                buffer
            } ?: return@withContext null
            if (!format.matches(bytes)) return@withContext null
            ReviewedMediaBytes(format, bytes)
        } catch (error: IOException) {
            Logger.w(TAG, "Unable to read owned generated media: ${error.javaClass.simpleName}")
            null
        }
    }

    /** Save an image or video asset into the device system gallery via MediaStore. */
    suspend fun saveToSystemGallery(localFile: File, isVideo: Boolean): Result<Uri> = withContext(Dispatchers.IO) {
        runCatching {
            require(localFile.isFile && localFile.canRead() && localFile.length() > 0)
            val ext = localFile.extension.ifBlank { if (isVideo) "mp4" else "png" }
            val mime = if (isVideo) videoMimeType(localFile) else inferImageMime(localFile.readBytes(), localFile.name)
            val displayName = "muse_${System.currentTimeMillis()}.$ext"
            val relativeRoot = if (isVideo) Environment.DIRECTORY_MOVIES else Environment.DIRECTORY_PICTURES
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val collection = if (isVideo) {
                    MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
                } else {
                    MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
                }
                val values = ContentValues().apply {
                    put(MediaStore.MediaColumns.DISPLAY_NAME, displayName)
                    put(MediaStore.MediaColumns.MIME_TYPE, mime)
                    put(MediaStore.MediaColumns.RELATIVE_PATH, "$relativeRoot/Muse")
                    put(MediaStore.MediaColumns.IS_PENDING, 1)
                }
                val resolver = context.contentResolver
                var inserted: Uri? = null
                try {
                    inserted = resolver.insert(collection, values)
                        ?: error("MediaStore insert returned null")
                    resolver.openOutputStream(inserted)?.use { out ->
                        localFile.inputStream().use { input -> input.copyTo(out) }
                    } ?: error("MediaStore openOutputStream returned null")
                    values.clear()
                    values.put(MediaStore.MediaColumns.IS_PENDING, 0)
                    check(resolver.update(inserted, values, null, null) == 1) { "Unable to publish the gallery entry" }
                    inserted
                } catch (t: Exception) {
                    inserted?.let { uri ->
                        runCatching { resolver.delete(uri, null, null) }
                            .onFailure { cleanupError -> t.addSuppressed(cleanupError) }
                    }
                    throw t
                }
            } else {
                val baseDir = Environment.getExternalStoragePublicDirectory(relativeRoot)
                val museDir = File(baseDir, "Muse").apply { mkdirs() }
                val dest = writeNewMediaFile(museDir, displayName) { output ->
                    localFile.inputStream().use { check(it.copyTo(output) == localFile.length()) }
                }
                suspendCancellableCoroutine { cont ->
                    MediaScannerConnection.scanFile(
                        context,
                        arrayOf(dest.absolutePath),
                        arrayOf(mime),
                    ) { _, scannedUri ->
                        cont.resume(scannedUri ?: Uri.fromFile(dest))
                    }
                }
            }
        }
    }

    /** Share a local file through Android FileProvider chooser. */
    fun shareLocalFile(uiContext: Context, localFile: File, mimeType: String): Boolean {
        if (!localFile.isFile || !localFile.canRead() || localFile.length() <= 0L) return false
        return runCatching {
            val uri = FileProvider.getUriForFile(
                uiContext,
                "${uiContext.packageName}.fileprovider",
                localFile,
            )
            val intent = Intent(Intent.ACTION_SEND).apply {
                type = mimeType
                putExtra(Intent.EXTRA_STREAM, uri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            uiContext.startActivity(
                ShareIntentHelper.buildChooserIntent(uiContext, intent, uiContext.getString(R.string.common_share)),
            )
            true
        }.onFailure { e ->
            Logger.w(TAG, "shareLocalFile failed: ${e.message}", e)
        }.getOrDefault(false)
    }

    /** Extract a local first-frame JPEG thumbnail for any file/content video URI into `thumbsDir`. */
    suspend fun getOrExtractVideoThumbnail(videoUri: String, cacheKey: String): String? = withContext(Dispatchers.IO) {
        thumbnailDecoders.withPermit {
            val outFile = File(thumbsDir, "vthumb_$cacheKey.jpg")
            if (outFile.exists() && outFile.length() > 0L) return@withPermit outFile.absolutePath
            val retriever = MediaMetadataRetriever()
            try {
                when {
                    videoUri.startsWith("content://") -> retriever.setDataSource(context, Uri.parse(videoUri))
                    videoUri.startsWith("http://", true) || videoUri.startsWith("https://", true) ->
                        retriever.setDataSource(videoUri, emptyMap())
                    else -> {
                        val path = videoUri.removePrefix("file://")
                        if (!File(path).exists()) return@withPermit null
                        retriever.setDataSource(path)
                    }
                }
                writeVideoThumbnail(retriever, outFile)
            } catch (e: Exception) {
                Logger.w(TAG, "getOrExtractVideoThumbnail failed: ${e.message}")
                null
            } finally {
                runCatching { retriever.release() }
            }
        }
    }

    private fun isInsideRoot(file: File): Boolean = runCatching {
        val rootPath = rootDir.canonicalPath
        file.canonicalPath.startsWith(rootPath + File.separator)
    }.getOrDefault(false)

    private fun writeVideoToTarget(rawSource: String, target: File, maxBytes: Long): Boolean {
        val trimmed = rawSource.trim()
        return when {
            trimmed.startsWith("data:") -> {
                val b64 = trimmed.substringAfter("base64,", "")
                if (b64.isBlank() || b64.length > ((MAX_VIDEO_BYTES + 2) / 3) * 4) return false
                Base64InputStream(b64.byteInputStream(Charsets.US_ASCII), Base64.DEFAULT).use { input ->
                    copyBoundedFile(input, target, minOf(maxBytes, MAX_VIDEO_BYTES))
                }
            }
            trimmed.startsWith("http://", true) || trimmed.startsWith("https://", true) -> {
                downloadToFile(trimmed, target, maxBytes)
            }
            trimmed.startsWith("content://") -> {
                context.contentResolver.openInputStream(Uri.parse(trimmed))
                    ?.use { copyBoundedFile(it, target, maxBytes) } == true
            }
            else -> {
                val src = File(trimmed.removePrefix("file://"))
                if (!src.exists()) return false
                if (src.canonicalPath == target.canonicalPath) return true
                src.inputStream().use { copyBoundedFile(it, target, maxBytes) }
            }
        }
    }

    private fun copyBoundedFile(input: InputStream, target: File, maxBytes: Long): Boolean =
        target.outputStream().use { copyMediaWithinLimit(input, it, maxBytes) }

    private fun localMediaSource(source: String): File =
        File(if (source.startsWith("file://")) Uri.parse(source).path.orEmpty() else source)

    private fun downloadToFile(url: String, target: File, maxBytes: Long): Boolean {
        if (SsrfGuard.isBlocked(url)) {
            Logger.w(TAG, "downloadToFile blocked SSRF url")
            return false
        }
        val req = Request.Builder().url(url).build()
        return runCatching {
            httpClient.newCall(req).execute().use response@{ resp ->
                if (!resp.isSuccessful) return@response false
                val body = resp.body ?: return@response false
                val expectedLength = body.contentLength()
                if (expectedLength > maxBytes || expectedLength > (target.parentFile?.usableSpace ?: 0L)) return@response false
                val copied = body.byteStream().use { copyBoundedFile(it, target, maxBytes) }
                copied && (expectedLength < 0L || target.length() == expectedLength)
            }
        }.onFailure { e ->
            Logger.w(TAG, "downloadToFile failed: ${e.message}")
        }.getOrDefault(false)
    }

    private data class VideoMeta(
        val thumbnailPath: String?,
        val width: Int,
        val height: Int,
        val durationMs: Long,
    )

    private fun extractVideoMetadata(videoFile: File, assetId: String): VideoMeta {
        val retriever = MediaMetadataRetriever()
        return try {
            retriever.setDataSource(videoFile.absolutePath)
            val width = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull() ?: 0
            val height = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull() ?: 0
            val durationMs = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
            val thumbPath = writeVideoThumbnail(retriever, File(thumbsDir, "$assetId.jpg"))
            VideoMeta(thumbPath, width, height, durationMs)
        } catch (e: Exception) {
            Logger.w(TAG, "extractVideoMetadata failed id=$assetId: ${e.message}")
            VideoMeta(null, 0, 0, 0L)
        } finally {
            runCatching { retriever.release() }
        }
    }

    private fun writeVideoThumbnail(retriever: MediaMetadataRetriever, target: File): String? {
        val frame = retriever.readBoundedVideoFrame(0L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, THUMB_MAX_EDGE)
            ?: return null
        val staging = File(target.parentFile, target.nameWithoutExtension + ".part")
        try {
            if (!staging.outputStream().use { frame.compress(Bitmap.CompressFormat.JPEG, THUMB_JPEG_QUALITY, it) }) {
                return null
            }
            Files.move(staging.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING)
            return target.absolutePath
        } finally {
            frame.recycle()
            if (staging.exists() && !staging.delete()) Logger.w(TAG, "无法清理视频缩略图暂存文件")
        }
    }

    private fun decodeImageBounds(file: File): Pair<Int, Int> {
        val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.absolutePath, opts)
        return opts.outWidth.coerceAtLeast(0) to opts.outHeight.coerceAtLeast(0)
    }

    private fun extensionForMime(mime: String, defaultExt: String): String = when (mime.lowercase()) {
        "image/jpeg", "image/jpg" -> "jpg"
        "image/webp" -> "webp"
        "image/gif" -> "gif"
        "image/png" -> "png"
        "video/mp4" -> "mp4"
        else -> defaultExt
    }

    companion object {
        private const val TAG = "MediaAssetStorage"
        internal const val ROOT_FOLDER = "media_studio"
        private const val MAX_IMAGE_BYTES = 32L * 1024 * 1024
        private const val MAX_REF_IMAGE_BYTES = 12L * 1024 * 1024
        private const val MAX_VIDEO_BYTES = 256L * 1024 * 1024
        private const val MAX_EXPORTED_VIDEO_BYTES = 2L * 1024 * 1024 * 1024
        private const val THUMB_MAX_EDGE = 640
        private const val THUMB_JPEG_QUALITY = 85
        private val thumbnailDecoders = Semaphore(1)
        private const val PREVIEW_REDIRECT_LIMIT = 3
        private val PREVIEW_REDIRECT_CODES = setOf(301, 302, 303, 307, 308)
        private val PREVIEW_IMAGE_FORMATS = mapOf("png" to "image/png", "jpg" to "image/jpeg", "webp" to "image/webp", "gif" to "image/gif")
        private val PREVIEW_VIDEO_FORMATS = mapOf("mp4" to "video/mp4", "webm" to "video/webm")
    }
}

internal fun writeNewMediaFile(directory: File, name: String, write: (java.io.OutputStream) -> Unit): File {
    require(name.isNotBlank() && File(name).name == name)
    val stem = name.substringBeforeLast('.')
    val suffix = name.removePrefix(stem)
    var index = 0
    while (true) {
        val target = File(directory, if (index == 0) name else "$stem ($index)$suffix")
        val output = try {
            java.nio.file.Files.newOutputStream(target.toPath(), java.nio.file.StandardOpenOption.CREATE_NEW)
        } catch (exists: java.nio.file.FileAlreadyExistsException) {
            index++
            continue
        }
        try {
            output.use(write)
            return target
        } catch (error: Exception) {
            if (!target.delete()) Logger.w("MediaExport", "Could not remove incomplete download")
            throw error
        }
    }
}
