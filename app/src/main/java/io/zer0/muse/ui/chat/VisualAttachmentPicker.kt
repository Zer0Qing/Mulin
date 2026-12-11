package io.zer0.muse.ui.chat

import android.Manifest
import android.content.ContentResolver
import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import io.zer0.common.Logger
import io.zer0.muse.R
import io.zer0.muse.ui.common.feedback.MuseToast
import io.zer0.muse.util.launchSafely
import java.io.File
import java.io.Serializable
import kotlinx.coroutines.Job

internal data class VisualAttachmentRequest(
    val recipient: String,
    val asOcr: Boolean = false,
) : Serializable {
    fun belongsTo(currentRecipient: String?): Boolean = recipient == currentRecipient
}

@Composable
internal fun rememberVisualAttachmentPicker(
    maxItems: Int,
    currentRecipient: () -> String?,
    onSelected: (VisualAttachmentRequest, List<Uri>) -> Unit,
): (Boolean, Boolean) -> Unit {
    val context = LocalContext.current
    val localizedResources = LocalResources.current
    var pending by rememberSaveable { mutableStateOf<VisualAttachmentRequest?>(null) }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.PickMultipleVisualMedia(maxItems)) { result ->
        val request = pending
        pending = null
        if (request != null && result.isNotEmpty()) {
            if (!request.belongsTo(currentRecipient())) {
                MuseToast.show(localizedResources.getString(R.string.chat_media_selection_expired))
            } else {
                val selected = visualAttachmentUris(result, maxItems)
                if (selected.isEmpty()) {
                    MuseToast.show(localizedResources.getString(R.string.err_image_gen_read_failed))
                } else {
                    onSelected(request, selected.take(maxItems))
                    if (selected.size > maxItems) {
                        MuseToast.show(localizedResources.getString(R.string.chat_media_selection_limit, maxItems))
                    }
                }
            }
        }
    }
    return launch@{ asOcr, includeVideos ->
        if (pending != null) return@launch
        val recipient = currentRecipient() ?: return@launch
        pending = VisualAttachmentRequest(recipient, asOcr)
        val mediaType = if (includeVideos && !asOcr) {
            ActivityResultContracts.PickVisualMedia.ImageAndVideo
        } else {
            ActivityResultContracts.PickVisualMedia.ImageOnly
        }
        val launched = launcher.launchSafely(
            PickVisualMediaRequest(mediaType),
            context,
            localizedResources.getString(R.string.chat_media_picker_unavailable),
        )
        if (!launched) pending = null
    }
}

// The document picker fallback may return more results than requested.
internal fun visualAttachmentUris(uris: List<Uri>, maxItems: Int): List<Uri> = uris.asSequence()
    .filter { it.scheme == ContentResolver.SCHEME_CONTENT }
    .distinct()
    .take(maxItems + 1)
    .toList()

@Composable
internal fun rememberDocumentAttachmentPicker(
    currentRecipient: () -> String?,
    onSelected: (VisualAttachmentRequest, Uri) -> Unit,
): () -> Unit {
    val context = LocalContext.current
    val localizedResources = LocalResources.current
    var pending by rememberSaveable { mutableStateOf<VisualAttachmentRequest?>(null) }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        val request = pending
        pending = null
        if (uri != null) {
            when {
                request?.belongsTo(currentRecipient()) != true ->
                    MuseToast.show(localizedResources.getString(R.string.chat_media_selection_expired))
                uri.scheme != ContentResolver.SCHEME_CONTENT ->
                    MuseToast.show(localizedResources.getString(R.string.chat_attachment_unreadable))
                else -> onSelected(request, uri)
            }
        }
    }
    return launch@{
        if (pending != null) return@launch
        val recipient = currentRecipient() ?: return@launch
        pending = VisualAttachmentRequest(recipient)
        if (!launcher.launchSafely(arrayOf("*/*"), context)) pending = null
    }
}

private data class CameraAttachmentCapture(
    val attachment: VisualAttachmentRequest,
    val fileName: String,
    val uri: String,
) : Serializable

@Composable
internal fun rememberCameraAttachmentCapture(
    currentRecipient: () -> String?,
    onSelected: (VisualAttachmentRequest, Uri) -> Job?,
): () -> Unit {
    val context = LocalContext.current
    val localizedResources = LocalResources.current
    val unavailable = localizedResources.getString(R.string.chat_camera_unavailable_hint)
    var pendingPermission by rememberSaveable { mutableStateOf<VisualAttachmentRequest?>(null) }
    var capture by rememberSaveable { mutableStateOf<CameraAttachmentCapture?>(null) }
    val cameraLauncher = rememberLauncherForActivityResult(ActivityResultContracts.TakePicture()) { saved ->
        val completed = capture
        capture = null
        if (completed != null) {
            if (saved && completed.attachment.belongsTo(currentRecipient())) {
                val pendingImport = onSelected(completed.attachment, Uri.parse(completed.uri))
                if (pendingImport == null) {
                    discardCapturedPhoto(context, completed.fileName)
                } else {
                    pendingImport.invokeOnCompletion { discardCapturedPhoto(context.applicationContext, completed.fileName) }
                }
            } else {
                discardCapturedPhoto(context, completed.fileName)
                if (saved) MuseToast.show(localizedResources.getString(R.string.chat_media_selection_expired))
            }
        }
    }

    fun startCapture(request: VisualAttachmentRequest) {
        if (!request.belongsTo(currentRecipient())) {
            MuseToast.show(localizedResources.getString(R.string.chat_media_selection_expired))
            return
        }
        var file: File? = null
        runCatching {
            val photo = File.createTempFile(CAPTURE_PREFIX, ".jpg", context.cacheDir)
            file = photo
            val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", photo)
            capture = CameraAttachmentCapture(request, photo.name, uri.toString())
            if (!cameraLauncher.launchSafely(uri, context, unavailable)) {
                capture = null
                discardCapturedPhoto(context, photo.name)
            }
        }.onFailure { error ->
            capture = null
            file?.let { discardCapturedPhoto(context, it.name) }
            Logger.w("CameraAttachment", "Could not prepare a photo", error)
            MuseToast.show(unavailable)
        }
    }

    val permissionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { allowed ->
        val request = pendingPermission
        pendingPermission = null
        if (request != null) {
            if (allowed) startCapture(request) else MuseToast.show(unavailable)
        }
    }
    return launch@{
        if (capture != null || pendingPermission != null) return@launch
        val recipient = currentRecipient() ?: return@launch
        val request = VisualAttachmentRequest(recipient)
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) {
            startCapture(request)
        } else {
            pendingPermission = request
            if (!permissionLauncher.launchSafely(Manifest.permission.CAMERA, context, unavailable)) pendingPermission = null
        }
    }
}

private const val CAPTURE_PREFIX = "muse_capture_"

private fun discardCapturedPhoto(context: Context, fileName: String) {
    if (!fileName.startsWith(CAPTURE_PREFIX) || File(fileName).name != fileName) return
    runCatching {
        val file = File(context.cacheDir, fileName)
        if (file.exists() && !file.delete()) Logger.w("CameraAttachment", "Could not clear a captured photo")
    }.onFailure { error -> Logger.w("CameraAttachment", "Could not clear a captured photo", error) }
}
