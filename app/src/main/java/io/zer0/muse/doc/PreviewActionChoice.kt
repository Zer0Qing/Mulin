package io.zer0.muse.doc

import java.util.Locale

/** 预览动作（H59 实验：只在隔离本地测试里驱动，默认不接入线上入口）。 */
enum class PreviewAction {
    /** 分段正文。 */
    SEGMENTED_TEXT,

    /** PDF。 */
    PDF,

    /** 图片。 */
    IMAGE,

    /** 视频。 */
    VIDEO,

    /** 交给系统外部打开。 */
    SYSTEM_OPEN,

    /** 复杂模型/超大文件按需交给电脑。 */
    COMPUTER_HANDOFF,
}

/** 按内容描述选择动作的输入。 */
data class PreviewContent(
    val name: String,
    val mimeType: String = "",
    val sizeBytes: Long = 0L,
    /** 首屏已经加载的字节数（半份文档不能装成完整）。 */
    val loadedBytes: Long = 0L,
    val isModelFile: Boolean = false,
)

/** 选择结果：可做的动作、首屏已加载范围、是否只是半份。 */
data class PreviewChoice(
    val actions: List<PreviewAction>,
    val loadedRange: String?,
    val partial: Boolean,
    val handOffToComputer: Boolean,
    val shareOriginal: Boolean,
)

object PreviewActionChoice {

    /** 手机端预览的体积上限；超过后只在电脑/外部打开。 */
    const val PHONE_PREVIEW_LIMIT_BYTES: Long = 20L * 1024L * 1024L

    fun choose(content: PreviewContent): PreviewChoice {
        val kind = kindOf(content)
        val tooBig = content.sizeBytes > PHONE_PREVIEW_LIMIT_BYTES
        val handOff = content.isModelFile || tooBig
        val actions = buildList {
            add(PreviewAction.SYSTEM_OPEN)
            if (!handOff) {
                when (kind) {
                    "pdf" -> add(PreviewAction.PDF)
                    "image" -> add(PreviewAction.IMAGE)
                    "video" -> add(PreviewAction.VIDEO)
                    "text" -> add(PreviewAction.SEGMENTED_TEXT)
                }
            } else {
                add(PreviewAction.COMPUTER_HANDOFF)
            }
        }
        val partial = content.sizeBytes > 0L && content.loadedBytes < content.sizeBytes
        val loadedRange = if (partial) "${content.loadedBytes.coerceAtLeast(0L)} / ${content.sizeBytes}" else null
        // 大文件也能安全分享原件：只传原文件，不在手机端渲染。
        return PreviewChoice(
            actions = actions,
            loadedRange = loadedRange,
            partial = partial,
            handOffToComputer = handOff,
            shareOriginal = true,
        )
    }

    private fun kindOf(content: PreviewContent): String {
        val extension = content.name.substringAfterLast('.', "").lowercase(Locale.ROOT)
        return when {
            extension == "pdf" || content.mimeType == "application/pdf" -> "pdf"
            extension in setOf("png", "jpg", "jpeg", "webp", "gif", "bmp") || content.mimeType.startsWith("image/") -> "image"
            extension in setOf("mp4", "webm", "mkv", "mov", "m4v") || content.mimeType.startsWith("video/") -> "video"
            extension in setOf("txt", "md", "markdown", "html", "htm", "doc", "docx", "csv", "json", "log") ||
                content.mimeType.startsWith("text/") -> "text"
            else -> "unknown"
        }
    }
}
