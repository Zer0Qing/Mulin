package io.zer0.muse.feedback

import kotlinx.serialization.Serializable
import java.io.InputStream

enum class FeedbackType(val wireName: String) {
    EXPERIENCE("experience"),
    ISSUE("issue"),
}

@Serializable
enum class FeedbackAttachmentKind {
    SCREENSHOT,
    DEBUG_LOG,
}

@Serializable
data class FeedbackAttachment(
    val id: String,
    val kind: FeedbackAttachmentKind,
    val fileName: String,
    val mimeType: String,
    val sizeBytes: Long,
    val sha256: String,
    val storageName: String,
)

@Serializable
data class FeedbackContent(
    val message: String,
    val contact: String,
    val appVersion: String?,
    val attachments: List<FeedbackAttachment> = emptyList(),
)

@Serializable
data class FeedbackPending(val requestId: String, val content: FeedbackContent)

data class FeedbackSubmission(
    val type: FeedbackType,
    val requestId: String,
    val content: FeedbackContent,
)

sealed interface FeedbackSendResult {
    data class Sent(val receiptId: String) : FeedbackSendResult
    data object Offline : FeedbackSendResult
    data object RateLimited : FeedbackSendResult
    data object Conflict : FeedbackSendResult
    data object Rejected : FeedbackSendResult
    data object Uncertain : FeedbackSendResult
    data object Unavailable : FeedbackSendResult
    data object TooLarge : FeedbackSendResult
    data object MissingAttachment : FeedbackSendResult
}

sealed interface DebugLogAttachResult {
    data class Added(val attachment: FeedbackAttachment) : DebugLogAttachResult
    data object Empty : DebugLogAttachResult
    data object Disabled : DebugLogAttachResult
    data object TooLarge : DebugLogAttachResult
    data object Failed : DebugLogAttachResult
}

sealed interface ImageImportResult {
    data class Added(val attachment: FeedbackAttachment) : ImageImportResult
    data class Rejected(val reason: ImageRejectReason) : ImageImportResult
}

enum class ImageRejectReason {
    TOO_LARGE,
    UNSUPPORTED,
    UNREADABLE,
}

enum class FeedbackValidationError {
    MESSAGE_REQUIRED,
    MESSAGE_TOO_LONG,
    CONTACT_TOO_LONG,
    APP_VERSION_TOO_LONG,
    ATTACHMENTS_NOT_ALLOWED,
}

sealed interface FeedbackStatus {
    data object Idle : FeedbackStatus
    data object Sending : FeedbackStatus
    data class Sent(val receiptId: String, val keptNewerDraft: Boolean) : FeedbackStatus
    data class Failed(val result: FeedbackSendResult) : FeedbackStatus
}

data class FeedbackUiState(
    val draft: StoredFeedbackDraft = StoredFeedbackDraft(),
    val loaded: Boolean = false,
    val draftSaveFailed: Boolean = false,
    val preparingAttachments: Boolean = false,
    val invalidAttachmentIds: Set<String> = emptySet(),
    val status: FeedbackStatus = FeedbackStatus.Idle,
    val editRevision: Long = 0,
)

interface FeedbackDraftPersistence {
    suspend fun load(type: FeedbackType): StoredFeedbackDraft
    suspend fun save(type: FeedbackType, draft: StoredFeedbackDraft): Boolean
}

interface FeedbackSender {
    suspend fun send(submission: FeedbackSubmission): FeedbackSendResult
}

interface FeedbackAttachmentRepository {
    suspend fun verify(attachment: FeedbackAttachment): Boolean
    suspend fun openInput(attachment: FeedbackAttachment): InputStream?
    suspend fun delete(attachment: FeedbackAttachment)
    suspend fun cleanup(keepStorageNames: Set<String>)
}

object FeedbackLimits {
    const val MAX_MESSAGE_CODE_POINTS = 5000
    const val MAX_CONTACT_CODE_POINTS = 256
    const val MAX_APP_VERSION_CODE_POINTS = 64
    const val MAX_SCREENSHOTS = 3
    const val MAX_SCREENSHOT_BYTES = 5L * 1024L * 1024L
    const val MAX_DEBUG_LOG_BYTES = 1024L * 1024L
    const val MAX_TOTAL_REQUEST_BYTES = 17L * 1024L * 1024L
}

fun String.feedbackCodePointCount(): Int = Character.codePointCount(this, 0, length)

fun validateFeedbackContent(type: FeedbackType, content: FeedbackContent): FeedbackValidationError? {
    if (
        content.message.isBlank() && (type == FeedbackType.EXPERIENCE || content.attachments.isEmpty())
    ) return FeedbackValidationError.MESSAGE_REQUIRED
    if (content.message.feedbackCodePointCount() > FeedbackLimits.MAX_MESSAGE_CODE_POINTS) {
        return FeedbackValidationError.MESSAGE_TOO_LONG
    }
    if (content.contact.feedbackCodePointCount() > FeedbackLimits.MAX_CONTACT_CODE_POINTS) {
        return FeedbackValidationError.CONTACT_TOO_LONG
    }
    if (
        content.appVersion.orEmpty().feedbackCodePointCount() > FeedbackLimits.MAX_APP_VERSION_CODE_POINTS
    ) return FeedbackValidationError.APP_VERSION_TOO_LONG
    if (type == FeedbackType.EXPERIENCE && content.attachments.isNotEmpty()) {
        return FeedbackValidationError.ATTACHMENTS_NOT_ALLOWED
    }
    return null
}

@Serializable
data class StoredFeedbackDraft(
    val message: String = "",
    val contact: String = "",
    val attachments: List<FeedbackAttachment> = emptyList(),
    val pending: FeedbackPending? = null,
) {
    fun content(): FeedbackContent = FeedbackContent(
        message = message.takeUnless { it.isBlank() }.orEmpty(),
        contact = contact.trim(),
        appVersion = null,
        attachments = attachments,
    )

    fun validation(type: FeedbackType): FeedbackValidationError? =
        if (message.isBlank() && attachments.isEmpty()) FeedbackValidationError.MESSAGE_REQUIRED
        else validateFeedbackContent(type, content())
}
