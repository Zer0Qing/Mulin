package io.zer0.common

import android.content.Context
import android.content.Intent
import android.provider.MediaStore

/** AndroidX 在没有照片选择器时会退回文档界面。先尝试设备上的图库，无图库时保留文档入口。 */
fun Intent.preferGallery(context: Context, includeVideos: Boolean, multiple: Boolean): Intent {
    val manager = context.packageManager
    if (action != Intent.ACTION_OPEN_DOCUMENT && resolveActivity(manager) != null) {
        // 支持点选顺序的系统按序回传，其余系统沿用返回的 ClipData 顺序。
        if (multiple) when (action) {
            "android.provider.action.PICK_IMAGES" -> putExtra("android.provider.extra.PICK_IMAGES_IN_ORDER", true)
            "androidx.activity.result.contract.action.PICK_IMAGES" ->
                putExtra("androidx.activity.result.contract.extra.PICK_IMAGES_IN_ORDER", true)
        }
        return this
    }

    val gallery = Intent(Intent.ACTION_PICK).apply {
        setDataAndType(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, if (includeVideos) "*/*" else "image/*")
        if (includeVideos) putExtra(Intent.EXTRA_MIME_TYPES, arrayOf("image/*", "video/*"))
        if (multiple) putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
    }
    if (gallery.resolveActivity(manager) != null) return gallery
    if (action == Intent.ACTION_OPEN_DOCUMENT) return addCategory(Intent.CATEGORY_OPENABLE)
    // 部分设备声明支持照片选择器，却没有可处理该请求的系统组件。
    return Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
        addCategory(Intent.CATEGORY_OPENABLE)
        type = gallery.type
        gallery.extras?.let { putExtras(it) }
    }
}
