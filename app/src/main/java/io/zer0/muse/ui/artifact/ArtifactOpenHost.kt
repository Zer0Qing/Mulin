package io.zer0.muse.ui.artifact

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.annotation.StringRes
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import io.zer0.common.Logger
import io.zer0.common.resultOf
import io.zer0.muse.R
import io.zer0.muse.data.artifact.ArtifactEntity
import io.zer0.muse.data.artifact.CHECKLIST_ARTIFACT_TYPE
import io.zer0.muse.data.artifact.PRESENTATION_ARTIFACT_TYPE
import io.zer0.muse.data.artifact.WORKSPACE_FILE_ARTIFACT_TYPE
import io.zer0.muse.ui.common.feedback.MuseToast
import io.zer0.muse.ui.common.surface.MuseDialogWindowEffect
import io.zer0.muse.ui.screen.HtmlPreviewScreen

/**
 * 产物打开宿主 — 统一分流：
 *  - 富内容（HTML/SVG/Chart/Mermaid）走全屏交互浏览宿主；
 *  - 其余（Markdown/代码/JSON/文档/图片/文本）走全屏阅读器或图片浏览器。
 */
@Composable
fun ArtifactOpenHost(
    artifact: ArtifactEntity?,
    onDismiss: () -> Unit,
    onOpenSession: ((String) -> Unit)? = null,
    onDelete: (() -> Unit)? = null,
    onRename: ((String) -> Unit)? = null,
    onOpenArtifactSource: ((String, String) -> Unit)? = null,
    onUseChecklistDraft: (suspend (String) -> Boolean)? = null,
    @StringRes checklistDraftLabel: Int = R.string.artifact_checklist_use_draft,
) {
    if (artifact == null) return
    val context = LocalContext.current
    if (artifact.type == WORKSPACE_FILE_ARTIFACT_TYPE) {
        WorkspaceArtifactOpenHost(artifact, onDismiss)
        return
    }
    if (artifact.type == CHECKLIST_ARTIFACT_TYPE) {
        key(artifact.id, artifact.sessionId, artifact.messageId) {
            ArtifactChecklistDialog(
                artifact = artifact,
                onDismiss = onDismiss,
                onCopy = { copyArtifactText(context, it) },
                onOpenSource = onOpenArtifactSource?.let { open -> { open(artifact.sessionId, artifact.messageId) } },
                onUseDraft = onUseChecklistDraft,
                useDraftLabel = checklistDraftLabel,
            )
        }
        return
    }
    if (artifact.type == PRESENTATION_ARTIFACT_TYPE) {
        key(artifact.id) {
            ArtifactPresentationDialog(
                artifact = artifact,
                onDismiss = onDismiss,
                onOpenSource = onOpenArtifactSource?.let { open -> { open(artifact.sessionId, artifact.messageId) } },
            )
        }
        return
    }
    val richLang = richPreviewLanguage(artifact.type, artifact.language)
    if (richLang != null) {
        Dialog(
            onDismissRequest = onDismiss,
            properties = DialogProperties(
                usePlatformDefaultWidth = false,
                decorFitsSystemWindows = false,
            ),
        ) {
            MuseDialogWindowEffect(forceFullScreen = true)
            if (richLang == "mermaid") {
                key(artifact.id) {
                    ArtifactMermaidPreview(
                        artifact = artifact,
                        onDismiss = onDismiss,
                        onOpenSource = onOpenArtifactSource?.let { open -> { open(artifact.sessionId, artifact.messageId) } },
                    )
                }
            } else {
                HtmlPreviewScreen(
                    html = artifact.content,
                    language = richLang,
                    title = artifact.title.ifBlank { null },
                    onBack = onDismiss,
                )
            }
        }
    } else {
        ArtifactViewerDialog(
            artifact = artifact,
            onDismiss = onDismiss,
            onCopy = { text -> copyArtifactText(context, text) },
            onOpenSession = onOpenSession,
            onDelete = onDelete,
            onRename = onRename,
        )
    }
}

/** 复制产物文本到剪贴板 + Toast 反馈（聊天页与产物库共用）。 */
internal fun copyArtifactText(context: Context, text: String) {
    val copied = resultOf {
        val clipboard = checkNotNull(context.getSystemService(ClipboardManager::class.java))
        clipboard.setPrimaryClip(ClipData.newPlainText(context.getString(R.string.app_name), text))
    }.onError { _, cause -> Logger.w("ArtifactClipboard", "Could not copy artifact text: " + cause?.javaClass?.simpleName) }.isSuccess
    MuseToast.show(context.getString(if (copied) R.string.chat_copied_toast else R.string.chat_copy_failed))
}
