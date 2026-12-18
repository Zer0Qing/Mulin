package io.zer0.muse.ui.chat

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContract
import androidx.activity.result.contract.ActivityResultContracts.PickMultipleVisualMedia
import androidx.activity.result.contract.ActivityResultContracts.PickVisualMedia
import io.zer0.common.preferGallery

internal class ChatReferenceImageContract : PickVisualMedia() {
    override fun createIntent(context: Context, input: PickVisualMediaRequest): Intent =
        super.createIntent(context, input).preferGallery(context, includeVideos = false, multiple = false)
}

internal fun referencePhotoRequest() = PickVisualMediaRequest(PickVisualMedia.ImageOnly)

internal class OrderedVisualAttachmentContract : ActivityResultContract<Boolean, List<Uri>>() {
    override fun createIntent(context: Context, input: Boolean): Intent {
        val request = PickVisualMediaRequest(if (input) PickVisualMedia.ImageAndVideo else PickVisualMedia.ImageOnly)
        return PickMultipleVisualMedia().createIntent(context, request)
            .preferGallery(context, includeVideos = input, multiple = true)
    }

    override fun parseResult(resultCode: Int, intent: Intent?): List<Uri> = orderedVisualPickerResult(resultCode, intent)
}

internal fun orderedVisualPickerResult(resultCode: Int, intent: Intent?): List<Uri> {
    if (resultCode != Activity.RESULT_OK || intent == null) return emptyList()
    val clip = intent.clipData
    val ordered = if (clip == null) emptyList() else List(clip.itemCount) { clip.getItemAt(it).uri }.filterNotNull()
    // A URI duplicated in data must keep its position in ClipData.
    val standalone = intent.data?.takeUnless { it in ordered }
    return listOfNotNull(standalone) + ordered
}
