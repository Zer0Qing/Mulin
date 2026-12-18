package io.zer0.muse.ui.chat

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.activity.result.contract.ActivityResultContract
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap

/** 私密附件条目：仅本轮可用、不进记忆索引、禁外发，也不交给辅助视觉模型。 */
internal fun privateDraftAttachmentEntry(
    id: String,
    displayName: String,
    kind: ComposerMediaKind,
    mimeType: String,
    sizeBytes: Long,
    orderIndex: Int,
    corrupted: Boolean = false,
): DraftAttachmentEntry = DraftAttachmentEntry(
    id = id,
    displayName = displayName,
    kind = kind,
    mimeType = mimeType,
    sizeBytes = sizeBytes,
    orderIndex = orderIndex,
    retentionScope = AttachmentRetentionScope.THIS_TURN_ONLY,
    corrupted = corrupted,
    privateOnly = true,
)

/** 私密图片指纹：按内容识别待发图片中的私密项，只保存摘要，不保存原图。 */
internal fun privateVisualFingerprint(base64: String): String =
    MessageDigest.getInstance("SHA-256")
        .digest(base64.toByteArray(Charsets.UTF_8))
        .joinToString("") { byte -> ((byte.toInt() and 0xff) + 0x100).toString(16).substring(1) }

/** 按会话登记用户明确选为私密的图片指纹；切会话或清空草稿后由调用方清理。 */
internal object DraftPrivateVisualMarks {
    private val bySession = ConcurrentHashMap<String, Set<String>>()

    fun mark(sessionId: String, images: List<String>) {
        if (sessionId.isBlank() || images.isEmpty()) return
        val fingerprints = images.mapTo(mutableSetOf(), ::privateVisualFingerprint)
        bySession.merge(sessionId, fingerprints) { old, new -> old + new }
    }

    fun fingerprints(sessionId: String): Set<String> = bySession[sessionId].orEmpty()

    private fun preferences(context: Context) = context.applicationContext
        .getSharedPreferences("vision_helper_exclusions", Context.MODE_PRIVATE)

    fun saved(context: Context, sessionId: String): Set<String> =
        preferences(context).getStringSet(sessionId, emptySet()).orEmpty().toSet()

    @Synchronized
    fun setBlocked(context: Context, sessionId: String, fingerprint: String, blocked: Boolean) {
        if (sessionId.isBlank()) return
        val before = saved(context, sessionId)
        val updated = if (blocked) before + fingerprint else before - fingerprint
        preferences(context).edit().putStringSet(sessionId, updated).apply()
    }

    fun clear(sessionId: String) {
        bySession.remove(sessionId)
    }

    fun clearAll() {
        bySession.clear()
    }
}

/** 一轮图片中可交给辅助视觉模型的部分与被扣下的私密部分。 */
internal data class DraftVisionPartition(
    val eligible: List<String>,
    val withheld: List<String>,
)

/**
 * 逐张图片划分视觉辅助去向：辅助外发被禁（私密会话/视觉辅助关闭）时整批扣下；
 * 否则只扣下已登记的私密图片，其余图片保持原有路由。
 */
internal fun partitionDraftVisionImages(
    images: List<String>,
    privateFingerprints: Set<String>,
    auxiliaryAllowed: Boolean,
): DraftVisionPartition {
    if (!auxiliaryAllowed) return DraftVisionPartition(emptyList(), images)
    if (privateFingerprints.isEmpty()) return DraftVisionPartition(images, emptyList())
    val (withheld, eligible) = images.partition { privateVisualFingerprint(it) in privateFingerprints }
    return DraftVisionPartition(eligible, withheld)
}

/** 私密附件选择入口：系统文档选择器，只返回本次选中的图片/视频，不申请持久授权。 */
internal class PrivateVisualAttachmentContract : ActivityResultContract<Unit, List<Uri>>() {
    override fun createIntent(context: Context, input: Unit): Intent =
        Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
            type = "image/*"
        }

    override fun parseResult(resultCode: Int, intent: Intent?): List<Uri> = privateVisualPickerResult(resultCode, intent)
}

internal fun privateVisualPickerResult(resultCode: Int, intent: Intent?): List<Uri> {
    if (resultCode != Activity.RESULT_OK || intent == null) return emptyList()
    val clip = intent.clipData
    val ordered = if (clip == null) emptyList() else List(clip.itemCount) { clip.getItemAt(it).uri }.filterNotNull()
    val standalone = intent.data?.takeUnless { it in ordered }
    return listOfNotNull(standalone) + ordered
}
