package io.zer0.muse.ui.chat

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.activity.result.contract.ActivityResultContract

// The document chooser can return batches without a photo picker selection cap.
internal class OrderedVisualAttachmentContract : ActivityResultContract<Boolean, List<Uri>>() {
    override fun createIntent(context: Context, input: Boolean): Intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
        addCategory(Intent.CATEGORY_OPENABLE)
        putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
        if (input) {
            type = "*/*"
            putExtra(Intent.EXTRA_MIME_TYPES, arrayOf("image/*", "video/*"))
        } else {
            type = "image/*"
        }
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
