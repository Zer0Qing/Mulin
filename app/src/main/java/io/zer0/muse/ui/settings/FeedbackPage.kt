package io.zer0.muse.ui.settings

import android.content.Context
import android.net.Uri
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.zer0.common.Logger
import io.zer0.muse.BuildConfig
import io.zer0.muse.R
import io.zer0.muse.feedback.AndroidFeedbackAttachmentStore
import io.zer0.muse.feedback.DebugLogAttachResult
import io.zer0.muse.feedback.FeedbackAttachment
import io.zer0.muse.feedback.FeedbackAttachmentKind
import io.zer0.muse.feedback.FeedbackContent
import io.zer0.muse.feedback.FeedbackController
import io.zer0.muse.feedback.FeedbackControllers
import io.zer0.muse.feedback.FeedbackEmailFallback
import io.zer0.muse.feedback.FeedbackEmailLaunchResult
import io.zer0.muse.feedback.FeedbackLimits
import io.zer0.muse.feedback.FeedbackSendResult
import io.zer0.muse.feedback.FeedbackStatus
import io.zer0.muse.feedback.FeedbackType
import io.zer0.muse.feedback.FeedbackUiState
import io.zer0.muse.feedback.FeedbackValidationError
import io.zer0.muse.feedback.ImageImportResult
import io.zer0.muse.feedback.ImageRejectReason
import io.zer0.muse.ui.common.form.MuseCapsuleButton
import io.zer0.muse.ui.common.form.MuseTextField
import io.zer0.muse.ui.common.icons.MuseIcons
import io.zer0.muse.ui.common.surface.CardGroup
import io.zer0.muse.ui.theme.MusePaddings
import io.zer0.muse.ui.theme.MuseSpacing
import io.zer0.muse.ui.theme.MuseSettingsSizes
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlin.coroutines.coroutineContext
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.koin.compose.koinInject

@Composable
internal fun FeedbackPage(type: FeedbackType, onBack: () -> Unit) {
    val context = LocalContext.current
    val controllers: FeedbackControllers = koinInject()
    val attachmentStore: AndroidFeedbackAttachmentStore = koinInject()
    val appScope: CoroutineScope = koinInject()
    val scope = remember(appScope) { CoroutineScope(appScope.coroutineContext + Dispatchers.Main.immediate) }
    FeedbackPage(
        type = type,
        onBack = onBack,
        controller = controllers[type],
        attachmentStore = attachmentStore,
        scope = scope,
        openEmail = { title, content, isCurrent ->
            openFeedbackEmail(context, title, content, attachmentStore, isCurrent)
        },
    )
}

@Composable
internal fun FeedbackPage(
    type: FeedbackType,
    onBack: () -> Unit,
    controller: FeedbackController,
    attachmentStore: AndroidFeedbackAttachmentStore,
    scope: CoroutineScope,
    openEmail: suspend (String, FeedbackContent, () -> Boolean) -> String?,
    selectScreenshots: (((List<Uri>) -> Unit) -> Unit)? = null,
    createDebugLog: suspend () -> DebugLogAttachResult = attachmentStore::createDebugLogSnapshot,
) {
    val context = LocalContext.current
    val state by controller.state.collectAsStateWithLifecycle()
    val draft = state.draft
    var attachmentNotice by remember(type, controller) { mutableStateOf<String?>(null) }
    var mailRequest by remember(type, controller) { mutableStateOf<FeedbackMailRequest?>(null) }
    var mailNotice by remember(type, controller) { mutableStateOf<FeedbackMailNotice?>(null) }
    var preview by remember(type, controller) { mutableStateOf<FeedbackAttachment?>(null) }
    var attemptedSend by remember(type, controller) { mutableStateOf(false) }
    LaunchedEffect(controller) { scope.launch { controller.load() } }

    val remaining = FeedbackLimits.MAX_SCREENSHOTS - draft.attachments.count { it.kind == FeedbackAttachmentKind.SCREENSHOT }
    fun importScreenshots(uris: List<Uri>) {
        if (uris.isEmpty()) return
        scope.launch {
            controller.prepareAttachments {
                attachmentNotice = null
                var slots = remaining
                for (uri in uris) {
                    if (slots <= 0) {
                        attachmentNotice = context.getString(R.string.feedback_attachment_limit, FeedbackLimits.MAX_SCREENSHOTS)
                        break
                    }
                    when (val result = attachmentStore.importImage(uri)) {
                        is ImageImportResult.Added -> {
                            if (controller.addAttachment(result.attachment)) slots--
                        }
                        is ImageImportResult.Rejected ->
                            attachmentNotice = context.getString(result.reason.message())
                    }
                }
            }
        }
    }

    val picker = rememberLauncherForActivityResult(
        ActivityResultContracts.PickMultipleVisualMedia(FeedbackLimits.MAX_SCREENSHOTS),
        ::importScreenshots,
    )
    val title = stringResource(type.title())
    val activeMailRequest = mailRequest?.takeIf { it.matches(state) }
    val visibleMailNotice = mailNotice?.takeIf { it.request.matches(state) }?.text
    LaunchedEffect(type, controller, activeMailRequest) {
        val request = activeMailRequest ?: return@LaunchedEffect
        val isCurrent = { mailRequest === request && request.matches(controller.state.value) }
        try {
            val result = openEmail(title, request.content, isCurrent)
            coroutineContext.ensureActive()
            if (result != null && isCurrent()) {
                mailNotice = FeedbackMailNotice(request, result)
            }
        } finally {
            if (mailRequest === request) mailRequest = null
        }
    }

    val validation = draft.validation(type)
    val sending = state.status == FeedbackStatus.Sending
    val busy = sending || state.preparingAttachments || activeMailRequest != null
    val failure = state.status as? FeedbackStatus.Failed
    val missingAttachment = attemptedSend && failure?.result == FeedbackSendResult.MissingAttachment &&
        state.invalidAttachmentIds.isNotEmpty()
    val samePending = draft.pending?.content == draft.content()
    val conflict = failure?.result == FeedbackSendResult.Conflict && samePending
    val retry = failure != null && samePending && !conflict
    val sendEnabled = state.loaded && !busy && !conflict && validation == null && state.invalidAttachmentIds.isEmpty()
    val canOfferEmail = failure != null && (draft.message.isNotBlank() || draft.attachments.isNotEmpty())

    SettingsSubPageScaffold(
        title = title,
        onBack = onBack,
        headerActions = {
            MuseCapsuleButton(
                text = stringResource(if (retry) R.string.feedback_retry else R.string.feedback_send),
                onClick = {
                    attemptedSend = true
                    mailRequest = null
                    mailNotice = null
                    scope.launch { controller.submit() }
                },
                modifier = Modifier.testTag("feedback-send"),
                enabled = sendEnabled,
                loading = sending,
                fillWidth = false,
            )
        },
        body = {
            BoxWithConstraints(Modifier.fillMaxWidth().padding(horizontal = MuseSettingsSizes.horizontalPadding)) {
                // Keep a separate viewport for the editor when the IME leaves little vertical space.
                val outcomeHeight = maxHeight * 0.55f
                Column(Modifier.fillMaxWidth()) {
                    FeedbackOutcome(
                        state = state,
                        modifier = Modifier.heightIn(max = outcomeHeight),
                        showMissing = missingAttachment,
                        samePending = samePending,
                        mailNotice = visibleMailNotice,
                        offerEmail = canOfferEmail,
                        emailEnabled = !busy,
                        onEmail = {
                            val current = controller.state.value
                            val currentFailure = current.status as? FeedbackStatus.Failed
                            if (currentFailure != null && mailRequest?.matches(current) != true) {
                                mailNotice = null
                                mailRequest = FeedbackMailRequest(
                                    content = current.draft.content(),
                                    editRevision = current.editRevision,
                                    requestId = current.draft.pending?.requestId,
                                    failure = currentFailure,
                                )
                            }
                        },
                        onSave = {
                            scope.launch {
                                if (state.loaded) controller.saveDraft() else controller.load()
                            }
                        },
                    )
                    Column(
                        modifier = Modifier.weight(1f, fill = false)
                            .verticalScroll(rememberScrollState())
                            .testTag(SETTINGS_SCROLL_CONTAINER_TAG)
                            .padding(bottom = MusePaddings.screen),
                    ) {
                        CardGroup {
                            content(key = "form") {
                                Column(
                                    modifier = Modifier.fillMaxWidth().padding(MusePaddings.cardInner),
                                    verticalArrangement = Arrangement.spacedBy(MuseSpacing.md),
                                ) {
                                    val messageTooLong = validation == FeedbackValidationError.MESSAGE_TOO_LONG
                                    MuseTextField(
                                        value = draft.message,
                                        onValueChange = controller::updateMessage,
                                        onTextEdit = { _, edit -> edit },
                                        modifier = Modifier.fillMaxWidth().testTag("feedback-message"),
                                        enabled = state.loaded,
                                        fieldContentDescription = stringResource(R.string.feedback_message_label),
                                        placeholder = {
                                            Text(stringResource(
                                                if (type == FeedbackType.ISSUE) R.string.feedback_issue_message_hint
                                                else R.string.feedback_message_hint,
                                            ))
                                        },
                                        minLines = 7,
                                        maxLines = 12,
                                        isError = messageTooLong,
                                        supportingText = if (messageTooLong) {
                                            { Text(stringResource(R.string.feedback_message_too_long, FeedbackLimits.MAX_MESSAGE_CODE_POINTS)) }
                                        } else {
                                            null
                                        },
                                    )
                                    if (type == FeedbackType.ISSUE) {
                                        FeedbackAttachments(
                                            files = draft.attachments,
                                            invalidIds = state.invalidAttachmentIds,
                                            store = attachmentStore,
                                            canAdd = state.loaded && !busy,
                                            canAddImage = remaining > 0,
                                            notice = attachmentNotice,
                                            showMissingNotice = !missingAttachment,
                                            onPickImage = {
                                                if (selectScreenshots != null) {
                                                    selectScreenshots(::importScreenshots)
                                                } else {
                                                    try {
                                                        picker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
                                                    } catch (error: RuntimeException) {
                                                        Logger.w("FeedbackPage", "Could not open the photo picker: ${error.javaClass.simpleName}")
                                                        attachmentNotice = context.getString(R.string.feedback_attachment_unreadable)
                                                    }
                                                }
                                            },
                                            onAttachLog = {
                                                scope.launch {
                                                    controller.prepareAttachments {
                                                        attachmentNotice = when (val result = createDebugLog()) {
                                                            is DebugLogAttachResult.Added -> {
                                                                if (controller.addAttachment(result.attachment)) preview = result.attachment
                                                                null
                                                            }
                                                            DebugLogAttachResult.Empty -> context.getString(R.string.feedback_debug_empty)
                                                            DebugLogAttachResult.Disabled -> context.getString(R.string.feedback_debug_disabled)
                                                            DebugLogAttachResult.TooLarge -> context.getString(
                                                                R.string.feedback_attachment_too_large, "debug-log.txt",
                                                            )
                                                            DebugLogAttachResult.Failed -> context.getString(R.string.feedback_preview_unavailable)
                                                        }
                                                    }
                                                }
                                            },
                                            onPreview = { preview = it },
                                            onRemove = { file -> scope.launch { controller.removeAttachment(file.id) } },
                                        )
                                        FeedbackTextAction(
                                            label = stringResource(R.string.feedback_add_issue_details),
                                            onClick = { controller.appendIssueDetails(issueDetails(context)) },
                                            enabled = state.loaded,
                                        )
                                    }
                                    val contactTooLong = validation == FeedbackValidationError.CONTACT_TOO_LONG
                                    MuseTextField(
                                        value = draft.contact,
                                        onValueChange = controller::updateContact,
                                        onTextEdit = { _, edit -> edit },
                                        modifier = Modifier.fillMaxWidth().testTag("feedback-contact"),
                                        enabled = state.loaded,
                                        fieldContentDescription = stringResource(R.string.feedback_contact_hint),
                                        placeholder = { Text(stringResource(R.string.feedback_contact_hint)) },
                                        singleLine = true,
                                        isError = contactTooLong,
                                        supportingText = if (contactTooLong) {
                                            { Text(stringResource(R.string.feedback_contact_too_long, FeedbackLimits.MAX_CONTACT_CODE_POINTS)) }
                                        } else {
                                            null
                                        },
                                    )
                                    Text(
                                        text = stringResource(R.string.feedback_privacy_note),
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                            }
                        }
                    }
                }
            }
        },
    )

    preview?.let { file ->
        FeedbackPreview(
            file = file,
            store = attachmentStore,
            onClose = { preview = null },
            onRemove = {
                scope.launch { controller.removeAttachment(file.id) }
                preview = null
            },
        )
    }
}

@Composable
private fun FeedbackOutcome(
    state: FeedbackUiState,
    modifier: Modifier,
    showMissing: Boolean,
    samePending: Boolean,
    mailNotice: String?,
    offerEmail: Boolean,
    emailEnabled: Boolean,
    onEmail: () -> Unit,
    onSave: () -> Unit,
) {
    val status = state.status
    if (status == FeedbackStatus.Sending) return
    val sendText = when (status) {
        FeedbackStatus.Idle, FeedbackStatus.Sending -> null
        is FeedbackStatus.Sent -> if (status.keptNewerDraft) {
            stringResource(R.string.feedback_sent_kept_newer)
        } else {
            stringResource(R.string.feedback_sent, status.receiptId)
        }
        is FeedbackStatus.Failed -> when (status.result) {
            is FeedbackSendResult.Sent -> null
            FeedbackSendResult.MissingAttachment ->
                if (showMissing) stringResource(R.string.feedback_attachment_missing) else null
            FeedbackSendResult.Offline -> stringResource(R.string.feedback_offline)
            FeedbackSendResult.RateLimited -> stringResource(R.string.feedback_rate_limited)
            FeedbackSendResult.Conflict -> stringResource(R.string.feedback_conflict)
            FeedbackSendResult.Rejected -> stringResource(R.string.feedback_rejected)
            FeedbackSendResult.Uncertain -> stringResource(
                if (samePending) R.string.feedback_uncertain else R.string.feedback_previous_uncertain,
            )
            FeedbackSendResult.Unavailable -> stringResource(R.string.feedback_unavailable)
            FeedbackSendResult.TooLarge -> stringResource(R.string.feedback_too_large)
        }
    }
    val text = when {
        mailNotice == null -> sendText
        status == FeedbackStatus.Failed(FeedbackSendResult.Uncertain) -> listOfNotNull(sendText, mailNotice).joinToString("\n")
        else -> mailNotice
    }
    if (text == null && !offerEmail && !state.draftSaveFailed) return
    Column(
        modifier.fillMaxWidth().verticalScroll(rememberScrollState())
            .padding(horizontal = MuseSpacing.md).padding(bottom = MuseSpacing.sm),
    ) {
        if (text != null) {
            Text(
                text = text,
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.testTag("feedback-status").semantics { liveRegion = LiveRegionMode.Polite },
            )
        }
        if (offerEmail) {
            FeedbackTextAction(
                label = stringResource(R.string.feedback_email),
                onClick = onEmail,
                modifier = Modifier.testTag("feedback-email"),
                icon = MuseIcons.mail,
                enabled = emailEnabled,
            )
        }
        if (state.draftSaveFailed) {
            Text(
                stringResource(if (state.loaded) R.string.feedback_storage_failed else R.string.feedback_draft_read_failed),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
            )
            FeedbackTextAction(
                label = stringResource(if (state.loaded) R.string.feedback_save_draft else R.string.feedback_retry),
                onClick = onSave,
            )
        }
    }
}

private class FeedbackMailRequest(
    val content: FeedbackContent,
    val editRevision: Long,
    val requestId: String?,
    val failure: FeedbackStatus.Failed,
) {
    fun matches(state: FeedbackUiState): Boolean =
        state.editRevision == editRevision && state.draft.pending?.requestId == requestId && state.status == failure
}

private data class FeedbackMailNotice(val request: FeedbackMailRequest, val text: String)

internal suspend fun openFeedbackEmail(
    context: Context,
    title: String,
    content: FeedbackContent,
    store: AndroidFeedbackAttachmentStore,
    isCurrent: () -> Boolean,
    launchEmail: suspend (String, List<Uri>?) -> FeedbackEmailLaunchResult = { body, files ->
        FeedbackEmailFallback.launch(
            context = context,
            recipient = FEEDBACK_RECIPIENT,
            subject = context.getString(R.string.settings_feedback_subject),
            body = body,
            attachmentUris = files,
            chooserTitle = context.getString(R.string.settings_feedback_chooser_title),
        )
    },
): String? {
    val body = FeedbackEmailFallback.buildBody(
        typeLabel = title,
        content = content,
        contactLabel = context.getString(R.string.feedback_email_contact_label),
        versionLabel = context.getString(R.string.feedback_email_version_label),
    )
    val copies = if (content.attachments.isEmpty()) null else withContext(NonCancellable) {
        store.prepareMailCopies(content.attachments)
    }
    var opened = false
    try {
        coroutineContext.ensureActive()
        if (!isCurrent()) return null
        val files = if (content.attachments.isEmpty()) emptyList() else copies?.uris
        val result = launchEmail(body, files)
        opened = result == FeedbackEmailLaunchResult.OPENED
        return context.getString(
            when (result) {
                FeedbackEmailLaunchResult.OPENED -> if (files.isNullOrEmpty()) R.string.feedback_email_opened
                    else R.string.feedback_email_opened_with_attachments
                FeedbackEmailLaunchResult.COPIED -> when {
                    content.attachments.isEmpty() -> R.string.feedback_email_copied
                    copies == null -> R.string.feedback_email_copied_missing_files
                    else -> R.string.feedback_email_copied_with_attachments
                }
                FeedbackEmailLaunchResult.FAILED -> R.string.feedback_email_failed
            },
        )
    } finally {
        if (!opened && copies != null) withContext(NonCancellable) { store.discardMailCopies(copies) }
    }
}

private fun issueDetails(context: Context): String = listOf(
    context.getString(R.string.settings_feedback_android_version, Build.VERSION.RELEASE, Build.VERSION.SDK_INT),
    context.getString(R.string.settings_feedback_device_model, Build.MANUFACTURER, Build.MODEL),
    context.getString(R.string.settings_feedback_app_version, BuildConfig.VERSION_NAME),
).joinToString("\n")

private fun FeedbackType.title(): Int = when (this) {
    FeedbackType.EXPERIENCE -> R.string.feedback_type_experience
    FeedbackType.ISSUE -> R.string.feedback_type_issue
}

private fun ImageRejectReason.message(): Int = when (this) {
    ImageRejectReason.TOO_LARGE -> R.string.feedback_attachment_too_large_generic
    ImageRejectReason.UNSUPPORTED -> R.string.feedback_attachment_unsupported
    ImageRejectReason.UNREADABLE -> R.string.feedback_attachment_unreadable
}

private const val FEEDBACK_RECIPIENT = "2119280571@qq.com"
