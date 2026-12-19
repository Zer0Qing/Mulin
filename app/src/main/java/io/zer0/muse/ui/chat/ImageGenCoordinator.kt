package io.zer0.muse.ui.chat

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.net.Uri
import android.os.Build
import android.util.Base64
import androidx.annotation.RequiresApi
import io.zer0.ai.ChatService
import io.zer0.ai.core.MessageRole
import io.zer0.ai.core.Model
import io.zer0.ai.core.ProviderConfig
import io.zer0.ai.core.UIMessage
import io.zer0.ai.image.ImageGenParams
import io.zer0.ai.image.ImageService
import io.zer0.common.AppDispatchers
import io.zer0.common.Logger
import io.zer0.common.ProcessWriteGate
import io.zer0.muse.R
import io.zer0.muse.data.SettingsRepository
import io.zer0.muse.data.media.MediaGenerationRoute
import io.zer0.muse.data.media.MediaGenerationRouting
import io.zer0.muse.data.session.SessionRepository
import io.zer0.muse.doc.OcrManager
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.nio.ByteBuffer

/**
 * 选出真正能出图的模型。
 *
 * 优先用调用方指定的模型;它不支持图片输出时,退回该供应商第一个支持图片输出的模型。
 * 返回 null 表示这个供应商没有可出图模型 —— 调用方应报错,而不是把一个文本模型
 * 推给图片接口去拿一个看不懂的上游错误。
 *
 * @param provider 本次绘图使用的供应商(可能为 null,此时无从兜底)
 * @param requested 调用方首选模型(设置里的绘图模型或当前选中模型,可能为 null)
 */
internal fun resolveImageCapableModel(provider: ProviderConfig?, requested: Model?): Model? = requested?.takeIf { it.supportsImageOutput() }
    ?: provider?.models?.firstOrNull { it.supportsImageOutput() }

internal suspend fun readImageContentBase64(uri: Uri, context: Context): String = withContext(AppDispatchers.io) {
    try {
        val resolver = context.contentResolver
        val bitmap = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            try {
                decodeChatImage(ImageDecoder.createSource(resolver, uri))
            } catch (error: IOException) {
                // A provider may expose a readable stream without a usable image descriptor.
                Logger.w("ImageGenCoordinator", "Trying a sampled image stream: ${error.javaClass.simpleName}")
                decodeLegacyChatImage { resolver.openInputStream(uri) }
            }
        } else {
            decodeLegacyChatImage { resolver.openInputStream(uri) }
        } ?: return@withContext ""

        try {
            encodeChatImage(bitmap)
        } finally {
            bitmap.recycle()
        }
    } catch (error: kotlinx.coroutines.CancellationException) {
        throw error
    } catch (error: IOException) {
        Logger.w("ImageGenCoordinator", "Image could not be read: ${error.javaClass.simpleName}")
        ""
    } catch (error: SecurityException) {
        Logger.w("ImageGenCoordinator", "Image access was denied: ${error.javaClass.simpleName}")
        ""
    } catch (error: IllegalArgumentException) {
        Logger.w("ImageGenCoordinator", "Image was not accepted by the decoder: ${error.javaClass.simpleName}")
        ""
    } catch (error: RuntimeException) {
        Logger.w("ImageGenCoordinator", "The image provider or encoder could not complete the read: ${error.javaClass.simpleName}")
        ""
    }
}

private const val IMAGE_INPUT_SCALE_TARGET = 1024
private const val IMAGE_INPUT_JPEG_QUALITY = 85
private const val MAX_ENCODED_IMAGE_LENGTH = 2 * 1024 * 1024

private fun chatImageSample(width: Int, height: Int): Int {
    var sample = 1
    while (maxOf(width, height) / sample > IMAGE_INPUT_SCALE_TARGET) sample *= 2
    return sample
}

@RequiresApi(Build.VERSION_CODES.P)
private fun decodeChatImage(source: ImageDecoder.Source): Bitmap = ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
    decoder.setTargetSampleSize(chatImageSample(info.size.width, info.size.height))
    decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
}

private fun decodeLegacyChatImage(open: () -> InputStream?): Bitmap? {
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    open()?.use { BitmapFactory.decodeStream(it, null, bounds) }
    if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
    val options = BitmapFactory.Options().apply { inSampleSize = chatImageSample(bounds.outWidth, bounds.outHeight) }
    return open()?.use { BitmapFactory.decodeStream(it, null, options) }
}

internal fun decodeChatImageForEditing(encoded: String): Bitmap {
    require(encoded.length <= MAX_ENCODED_IMAGE_LENGTH + 128)
    val bytes = Base64.decode(encoded, Base64.DEFAULT)
    val bitmap = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
        decodeChatImage(ImageDecoder.createSource(ByteBuffer.wrap(bytes)))
    } else {
        decodeLegacyChatImage { ByteArrayInputStream(bytes) }
    }
    return checkNotNull(bitmap)
}

internal fun encodeSharedChatImage(bytes: ByteArray): String {
    val bitmap = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
        decodeChatImage(ImageDecoder.createSource(ByteBuffer.wrap(bytes)))
    } else {
        decodeLegacyChatImage { ByteArrayInputStream(bytes) }
    } ?: return ""
    return try {
        encodeChatImage(bitmap)
    } finally {
        bitmap.recycle()
    }
}

internal fun encodeChatImage(bitmap: Bitmap): String {
    val edge = maxOf(bitmap.width, bitmap.height)
    val scaled = if (edge > IMAGE_INPUT_SCALE_TARGET) {
        val scale = IMAGE_INPUT_SCALE_TARGET.toDouble() / edge
        Bitmap.createScaledBitmap(
            bitmap,
            (bitmap.width * scale).toInt().coerceAtLeast(1),
            (bitmap.height * scale).toInt().coerceAtLeast(1),
            true,
        )
    } else {
        bitmap
    }
    return try {
        val readable = if (scaled.config == Bitmap.Config.HARDWARE) {
            scaled.copy(Bitmap.Config.ARGB_8888, false) ?: return ""
        } else {
            scaled
        }
        try {
            ByteArrayOutputStream().use { output ->
                if (!readable.compress(Bitmap.CompressFormat.JPEG, IMAGE_INPUT_JPEG_QUALITY, output)) return ""
                Base64.encodeToString(output.toByteArray(), Base64.NO_WRAP)
                    .takeIf { it.length <= MAX_ENCODED_IMAGE_LENGTH }.orEmpty()
            }
        } finally {
            if (readable !== scaled) readable.recycle()
        }
    } finally {
        if (scaled !== bitmap) scaled.recycle()
    }
}

internal data class DrawingOwner(val sessionId: String, val branch: String, val generation: Long = ProcessWriteGate.generation)

class ImageGenCoordinator(
    private val accessor: ChatStateAccessor,
    private val imageService: ImageService,
    private val settings: SettingsRepository,
    private val sessionRepository: SessionRepository,
    private val ocrManager: OcrManager,
    @Suppress("UNUSED_PARAMETER") private val chatService: ChatService,
    private val appContext: Context,
    private val mediaGenerationManager: io.zer0.muse.data.media.MediaGenerationManager? = null,
) {

    private val tag = "ChatVM"

    private val pendingImageImports = OrderedVisualAttachmentImports()

    internal fun isImportingVisualAttachments(recipient: String?): Boolean = pendingImageImports.isImporting(recipient)
    private val jobs = mutableMapOf<DrawingOwner, Job>()
    private val active = MutableStateFlow<Set<DrawingOwner>>(emptySet())
    internal val drawings = active.asStateFlow()

    internal fun pickVisualAttachments(
        recipient: String,
        uris: List<Uri>,
        context: Context,
        asOcr: Boolean,
        recipientStillCurrent: () -> Boolean,
        reportError: (String) -> Unit,
        importVideo: suspend (Uri) -> Unit,
        onComposerChanged: () -> Unit = {},
    ): Job = pendingImageImports.launch(accessor.coroutineScope, recipient) importBatch@{
        if (!recipientStillCurrent()) return@importBatch
        if (asOcr) accessor.update { it.copy(isOcrProcessing = true) }
        try {
            var unreadableImages = false
            for (uri in uris) {
                if (!recipientStillCurrent()) break
                try {
                    if (asOcr) {
                        val text = ocrManager.recognize(uri, context)
                        if (!recipientStillCurrent()) break
                        if (text.isBlank()) {
                            reportError(context.getString(R.string.err_image_gen_ocr_failed))
                        } else {
                            accessor.appendInputAtomically(text)
                        }
                        continue
                    }
                    val isVideo = withContext(AppDispatchers.io) {
                        context.contentResolver.getType(uri)?.startsWith("video/") == true
                    }
                    if (!recipientStillCurrent()) break
                    if (isVideo) {
                        importVideo(uri)
                        continue
                    }
                    val attachment = readImageContentBase64(uri, context)
                    if (!recipientStillCurrent()) break
                    if (attachment.isEmpty()) {
                        unreadableImages = true
                    } else {
                        accessor.update { state ->
                            if (recipientStillCurrent()) state.copy(pendingImages = state.pendingImages + attachment) else state
                        }
                    }
                } catch (error: kotlinx.coroutines.CancellationException) {
                    throw error
                } catch (error: Exception) {
                    Logger.w(tag, "Could not import a visual attachment: ${error.javaClass.simpleName}")
                    unreadableImages = true
                }
            }
            if (unreadableImages && recipientStillCurrent()) reportError(context.getString(R.string.err_image_gen_read_failed))
        } finally {
            if (asOcr) accessor.update { it.copy(isOcrProcessing = false) }
            if (recipientStillCurrent()) onComposerChanged()
        }
    }

    fun removePendingImage(index: Int) {
        accessor.update { state ->
            if (index !in state.pendingImages.indices) {
                state
            } else {
                state.withoutPendingImages(setOf(index))
            }
        }
    }

    internal fun cancelImageGeneration(owner: DrawingOwner): Boolean {
        val job = jobs.remove(owner) ?: return false
        active.value = jobs.keys.toSet()
        job.cancel()
        return true
    }

    internal fun generateImage(
        prompt: String,
        owner: DrawingOwner,
        parentId: String?,
        params: ImageGenParams,
        config: io.zer0.muse.data.ImageGenConfig,
        isCurrent: () -> Boolean,
        submit: (UIMessage) -> Deferred<Boolean>,
        rebuild: () -> Unit,
        addError: (ChatErrorType, String) -> Unit,
        onPersisted: suspend () -> Unit = {},
    ) {
        if (owner in jobs || !isCurrent()) return
        val user = UIMessage(role = MessageRole.USER, content = appContext.getString(R.string.chat_image_gen_prompt_prefix, prompt), parentMessageId = parentId)
        val assistant = UIMessage(
            role = MessageRole.ASSISTANT,
            content = "",
            createdAt = user.createdAt + 1,
            parentGroupId = user.id.toString(),
        )
        val accepted = submit(user)
        // 作业登记与界面更新都留在主线程，网络和文件操作单独切换线程。
        val job = accessor.coroutineScope.launch(start = CoroutineStart.LAZY) {
            try {
                if (!accepted.await()) return@launch
                val route = withContext(AppDispatchers.io) {
                    val current = settings.get()
                    val preferred = if (config.providerId.isBlank() && config.modelId.isBlank()) {
                        resolveImageCapableModel(current, settings.getSelectedModel())?.id.orEmpty()
                    } else {
                        config.modelId
                    }
                    MediaGenerationRouting.resolveImage(
                        providers = settings.providersFlow.first(),
                        activeProviderId = current?.id,
                        providerId = config.providerId,
                        modelId = preferred,
                    )
                }
                when (route) {
                    is MediaGenerationRoute.Unavailable -> {
                        if (isCurrent()) addError(ChatErrorType.UNKNOWN, appContext.getString(route.issue.messageRes))
                    }
                    is MediaGenerationRoute.Ready -> {
                        val request = params.copy(model = route.modelId.ifBlank { imageService.defaultModelFor(route.provider).orEmpty() })
                        val urls = withContext(AppDispatchers.io) {
                            check(owner.generation == ProcessWriteGate.generation && !ProcessWriteGate.restoring)
                            val raw = imageService.generate(prompt, request, route.provider)
                            currentCoroutineContext().ensureActive()
                            check(owner.generation == ProcessWriteGate.generation && !ProcessWriteGate.restoring)
                            if (raw.isEmpty()) error(appContext.getString(R.string.err_image_gen_no_result))
                            mediaGenerationManager?.recordExternalImageResult(
                                prompt, route.provider.id, request.model, raw, params = request,
                            )?.takeIf { it.isNotEmpty() } ?: raw
                        }
                        currentCoroutineContext().ensureActive()
                        val reply = assistant.copy(
                            content = urls.joinToString("\n\n") { "![]($it)" },
                            imageUrls = urls,
                            modelId = request.model,
                        )
                        sessionRepository.saveDrawingReply(owner.sessionId, user.id.toString(), reply, owner.generation)
                        onPersisted()
                        if (isCurrent()) {
                            accessor.updateMessages { messages ->
                                if (messages.none { it.id == user.id } || messages.any { it.id == reply.id }) {
                                    messages
                                } else {
                                    messages + reply
                                }
                            }
                            rebuild()
                        }
                    }
                }
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                Logger.w(tag, "Could not complete drawing: ${error.javaClass.simpleName}")
                if (isCurrent()) {
                    addError(
                        ChatErrorType.UNKNOWN,
                        appContext.getString(
                            R.string.err_image_gen_failed,
                            error.message ?: appContext.getString(R.string.err_chat_unknown),
                        ),
                    )
                }
            } finally {
                if (jobs.remove(owner, checkNotNull(currentCoroutineContext()[Job]))) active.value = jobs.keys.toSet()
            }
        }
        jobs[owner] = job
        active.value = jobs.keys.toSet()
        job.start()
    }
}
