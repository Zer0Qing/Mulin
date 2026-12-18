package io.zer0.muse.ui.theme

import android.graphics.Bitmap
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.net.Uri
import android.os.FileObserver
import android.os.Handler
import android.os.Looper
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.painter.ColorPainter
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.IntSize
import coil.compose.AsyncImage
import coil.request.CachePolicy
import coil.request.ImageRequest
import io.zer0.common.Logger
import io.zer0.muse.data.ChatGradient
import io.zer0.muse.perf.DataUriImageCache
import io.zer0.muse.ui.chat.SmartImage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.math.ceil
import kotlin.math.floor

internal val LocalChatWallpaperIsDark = compositionLocalOf<Boolean?> { null }
internal val LocalChatWallpaperLuminance = compositionLocalOf<ChatWallpaperLuminance?> { null }

internal class ChatWallpaper(val path: String, val localFile: File?) {
    var bitmap by mutableStateOf<Bitmap?>(null)
        private set
    var isDisplayed by mutableStateOf(false)
        private set
    var viewport by mutableStateOf(IntSize.Zero)

    fun onImageResult(drawable: Drawable?) {
        onImageDisplayed(drawable != null, (drawable as? BitmapDrawable)?.bitmap)
    }

    fun onImageDisplayed(displayed: Boolean, imageBitmap: Bitmap?) {
        bitmap = imageBitmap
        isDisplayed = displayed
    }
}

@Composable
internal fun rememberChatWallpaper(path: String?): ChatWallpaper? {
    if (path.isNullOrBlank()) return null
    val localFile = remember(path) {
        when {
            path.startsWith("/") -> File(path)
            path.startsWith("file://") -> Uri.parse(path).path?.let(::File)
            else -> null // Only local files can be watched. Other model types are loaded by the image pipeline.
        }
    }
    val revision = remember(localFile) { mutableLongStateOf(0) }
    DisposableEffect(localFile) {
        val file = localFile ?: return@DisposableEffect onDispose {}
        val parent = file.parent ?: return@DisposableEffect onDispose {}

        val main = Handler(Looper.getMainLooper())
        var active = true
        // Observe the directory so an atomic replacement of the file also invalidates the load.

        @Suppress("DEPRECATION")
        val observer = object : FileObserver(parent, WALLPAPER_FILE_EVENTS) {
            override fun onEvent(event: Int, path: String?) {
                if (changesWallpaperFile(event, path, file.name)) {
                    main.post { if (active) revision.longValue++ }
                }
            }
        }
        observer.startWatching()
        onDispose {
            active = false
            observer.stopWatching()
        }
    }
    return rememberChatWallpaperLoad(path, localFile, revision.longValue)
}

@Composable
internal fun rememberChatWallpaperLoad(path: String, localFile: File?, revision: Long): ChatWallpaper =
    remember(path, localFile, revision) { ChatWallpaper(path, localFile) }

private val WALLPAPER_FILE_EVENTS =
    FileObserver.CLOSE_WRITE or FileObserver.MOVED_TO or FileObserver.MOVED_FROM or FileObserver.DELETE

internal fun changesWallpaperFile(event: Int, name: String?, wallpaperName: String): Boolean =
    name == wallpaperName && (event and WALLPAPER_FILE_EVENTS) != 0

@Composable
internal fun ChatWallpaperImage(
    wallpaper: ChatWallpaper,
    contentDescription: String?,
    modifier: Modifier = Modifier,
    showPlaceholder: Boolean = true,
) {
    if (showPlaceholder && wallpaper.path.startsWith("data:image/")) {
        key(wallpaper) {
            val cacheKey = remember(wallpaper) { DataUriImageCache.keyOf(wallpaper.path) }
            SmartImage(
                model = wallpaper.path,
                contentDescription = contentDescription,
                contentScale = ContentScale.Crop,
                modifier = modifier.onSizeChanged { wallpaper.viewport = it },
                onImageReady = { wallpaper.onImageDisplayed(true, DataUriImageCache.get(cacheKey)) },
                onImageError = { wallpaper.onImageDisplayed(false, null) },
            )
        }
        return
    }

    val context = LocalContext.current
    val surfaceVariant = MaterialTheme.colorScheme.surfaceVariant
    key(wallpaper) {
        val request = remember(context) {
            ImageRequest.Builder(context)
                .data(wallpaper.localFile?.let(Uri::fromFile) ?: Uri.parse(wallpaper.path))
                .allowHardware(false)
                .apply {
                    // A file at a reused path may have been replaced without changing its identifier.
                    if (wallpaper.localFile != null) memoryCachePolicy(CachePolicy.DISABLED)
                }
                .build()
        }
        AsyncImage(
            model = request,
            contentDescription = contentDescription,
            contentScale = ContentScale.Crop,
            modifier = modifier.onSizeChanged { wallpaper.viewport = it },
            placeholder = if (showPlaceholder) ColorPainter(surfaceVariant.copy(alpha = 0.6f)) else null,
            error = if (showPlaceholder) ColorPainter(surfaceVariant.copy(alpha = 0.4f)) else null,
            onLoading = { wallpaper.onImageResult(null) },
            onSuccess = { wallpaper.onImageResult(it.result.drawable) },
            onError = { wallpaper.onImageResult(null) },
        )
    }
}

@Composable
internal fun rememberChatWallpaperIsDark(
    wallpaper: ChatWallpaper?,
    gradient: ChatGradient?,
    conversationId: String?,
    assistantId: String? = null,
    switching: Boolean = false,
    samplingDispatcher: CoroutineDispatcher = Dispatchers.Default,
): Boolean? {
    if (switching) return null
    if (wallpaper == null) {
        val base = MaterialTheme.colorScheme.background
        return remember(gradient, base) { chatGradientIsDark(gradient, base) }
    }
    return rememberChatWallpaperLuminance(wallpaper, conversationId, assistantId, switching, samplingDispatcher)?.darkness()
}

@Composable
internal fun rememberChatWallpaperLuminance(
    wallpaper: ChatWallpaper?,
    conversationId: String?,
    assistantId: String?,
    switching: Boolean,
    samplingDispatcher: CoroutineDispatcher = Dispatchers.Default,
): ChatWallpaperLuminance? {
    if (wallpaper == null || !wallpaper.isDisplayed) return null
    val base = MaterialTheme.colorScheme.background
    val unknown = ChatWallpaperLuminance.Unknown
    if (switching) return unknown
    val bitmap = wallpaper.bitmap ?: return unknown
    val viewport = wallpaper.viewport
    // Each displayed request and viewport owns its result, so a late sample cannot update a new one.
    val luminance = remember(wallpaper, bitmap, viewport, base, conversationId, assistantId) {
        mutableStateOf(unknown)
    }
    LaunchedEffect(luminance, samplingDispatcher) {
        luminance.value = withContext(samplingDispatcher) {
            sampleChatWallpaperLuminance(bitmap, viewport, base) { ensureActive() } ?: unknown
        }
    }
    return luminance.value
}

internal fun chatGradientIsDark(gradient: ChatGradient?, base: Color): Boolean? {
    if (base.alpha != 1f) return null
    if (gradient == null) return base.luminance().let { ChatWallpaperLuminance(it, it).darkness() }
    val start = Color(gradient.startColorArgb.toInt())
    val end = Color(gradient.endColorArgb.toInt())
    val luminances = (0..4).map { step ->
        lerp(start, end, step / 4f).compositeOver(base).luminance()
    }
    return ChatWallpaperLuminance(luminances.min(), luminances.max()).darkness()
}

internal fun sampleChatWallpaper(bitmap: Bitmap, viewport: IntSize, base: Color): Boolean? =
    sampleChatWallpaperLuminance(bitmap, viewport, base)?.darkness()

internal fun sampleChatWallpaperLuminance(
    bitmap: Bitmap,
    viewport: IntSize,
    base: Color,
    checkActive: () -> Unit = {},
): ChatWallpaperLuminance? {
    if (viewport.width <= 0 || viewport.height <= 0 || bitmap.isRecycled ||
        bitmap.config == Bitmap.Config.HARDWARE || base.alpha != 1f
    ) {
        return null
    }
    val scale = maxOf(viewport.width.toFloat() / bitmap.width, viewport.height.toFloat() / bitmap.height)
    val cropWidth = viewport.width / scale
    val cropHeight = viewport.height / scale
    val left = floor((bitmap.width - cropWidth) / 2).toInt().coerceAtLeast(0)
    val top = floor((bitmap.height - cropHeight) / 2).toInt().coerceAtLeast(0)
    val right = ceil((bitmap.width + cropWidth) / 2).toInt().coerceAtMost(bitmap.width)
    val bottom = ceil((bitmap.height + cropHeight) / 2).toInt().coerceAtMost(bitmap.height)
    if (right <= left || bottom <= top) return null
    val width = right - left
    val scan = ChatWallpaperLuminanceScan(base)
    // Downsampling averages fine patterns. Scan the visible crop with a reusable one-row buffer.
    val pixels = IntArray(width)
    try {
        for (y in top until bottom) {
            checkActive()
            bitmap.getPixels(pixels, 0, width, left, y, width, 1)
            if (scan.add(pixels)) break
        }
        return scan.result()
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (error: RuntimeException) {
        Logger.w("ChatWallpaper", "Could not sample the loaded wallpaper: ${error.javaClass.simpleName}")
        return null
    }
}
