package io.zer0.muse.ui.chat

import io.zer0.muse.data.artifact.WorkspaceFileArtifact
import io.zer0.muse.workspace.WorkspaceFileAccess
import io.zer0.muse.workspace.WorkspaceFileGrantState
import io.zer0.muse.workspace.WorkspaceManager
import io.zer0.muse.workspace.WorkspaceMount
import io.zer0.muse.workspace.WorkspacePathParser
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

internal suspend fun draftAttachmentsAreReadable(
    documents: List<PendingDocument>,
    isReadable: suspend (WorkspaceFileArtifact) -> Boolean,
): Boolean {
    for (document in documents.distinctBy(PendingDocument::workspacePath)) {
        val path = document.workspacePath?.takeIf(String::isNotBlank) ?: continue
        currentCoroutineContext().ensureActive()
        val file = WorkspaceFileArtifact(path, document.name, document.mimeType, document.sizeBytes)
        if (!isReadable(file)) return false
    }
    currentCoroutineContext().ensureActive()
    return true
}

/** 附件原件的实际位置；缩略图只代表预览，不能当作原件发出。 */
internal enum class DraftAttachmentOrigin {
    /** 本机原件可读。 */
    LOCAL_ORIGINAL,
    /** 本机没有原件，电脑上的原件可达，需要时可取回。 */
    REMOTE_ORIGINAL,
    /** 本机只有预览缩略图，原件当前取不到。 */
    PREVIEW_ONLY,
    /** 原件和预览都不可用。 */
    INVALID,
}

/** 原件不可直接使用时，清缓存、断电脑、撤权与失效分别给出不同操作。 */
internal enum class DraftAttachmentRecoveryAction {
    NONE,
    /** 预览被清掉但原件仍在线：重建预览。 */
    REBUILD_PREVIEW,
    /** 电脑离线：先连接电脑。 */
    RECONNECT_COMPUTER,
    /** 读取授权被撤回：重新授权后再打开或转交。 */
    REGRANT_ACCESS,
    /** 原件已不存在：移除失效附件或重新选择。 */
    RESELECT_OR_REMOVE,
    /** 会话已不再包含附件所在目录（切目录、移除挂载或撤权）：先恢复该目录授权。 */
    RESTORE_WORKSPACE_SCOPE,
}

internal data class DraftAttachmentProbe(
    val localOriginalReadable: Boolean,
    val remoteOriginalConfigured: Boolean,
    val computerOnline: Boolean,
    val readAuthorized: Boolean,
    val previewCached: Boolean,
    /** 附件所在挂载仍登记、未在移除，且当前会话目录范围仍包含它。 */
    val workspaceScopeCurrent: Boolean = true,
)

internal data class DraftAttachmentAvailability(
    val origin: DraftAttachmentOrigin,
    val action: DraftAttachmentRecoveryAction,
) {
    /** 只有真正可读的原件能随消息或转交发出；预览与失效项永远不冒充原件。 */
    val originalUsable: Boolean
        get() = origin == DraftAttachmentOrigin.LOCAL_ORIGINAL || origin == DraftAttachmentOrigin.REMOTE_ORIGINAL
}

internal fun draftAttachmentAvailability(probe: DraftAttachmentProbe): DraftAttachmentAvailability = when {
    // 目录授权变化优先于本机可读性：切目录/撤权后本机旧缓存即使还在也不能当原件发出。
    !probe.workspaceScopeCurrent -> DraftAttachmentAvailability(
        if (probe.previewCached) DraftAttachmentOrigin.PREVIEW_ONLY else DraftAttachmentOrigin.INVALID,
        DraftAttachmentRecoveryAction.RESTORE_WORKSPACE_SCOPE,
    )
    probe.localOriginalReadable -> DraftAttachmentAvailability(
        DraftAttachmentOrigin.LOCAL_ORIGINAL,
        DraftAttachmentRecoveryAction.NONE,
    )
    !probe.readAuthorized -> DraftAttachmentAvailability(
        if (probe.previewCached) DraftAttachmentOrigin.PREVIEW_ONLY else DraftAttachmentOrigin.INVALID,
        DraftAttachmentRecoveryAction.REGRANT_ACCESS,
    )
    probe.remoteOriginalConfigured && !probe.computerOnline -> DraftAttachmentAvailability(
        if (probe.previewCached) DraftAttachmentOrigin.PREVIEW_ONLY else DraftAttachmentOrigin.INVALID,
        DraftAttachmentRecoveryAction.RECONNECT_COMPUTER,
    )
    probe.remoteOriginalConfigured -> DraftAttachmentAvailability(
        DraftAttachmentOrigin.REMOTE_ORIGINAL,
        if (probe.previewCached) DraftAttachmentRecoveryAction.NONE else DraftAttachmentRecoveryAction.REBUILD_PREVIEW,
    )
    else -> DraftAttachmentAvailability(
        DraftAttachmentOrigin.INVALID,
        DraftAttachmentRecoveryAction.RESELECT_OR_REMOVE,
    )
}

/** 逐个附件给出可用性结论；取消时直接抛出，不把未查完的附件当成不可用。 */
internal suspend fun draftAttachmentAvailability(
    documents: List<PendingDocument>,
    probe: suspend (WorkspaceFileArtifact) -> DraftAttachmentProbe,
): List<Pair<PendingDocument, DraftAttachmentAvailability>> {
    val result = mutableListOf<Pair<PendingDocument, DraftAttachmentAvailability>>()
    for (document in documents.distinctBy(PendingDocument::workspacePath)) {
        val path = document.workspacePath?.takeIf(String::isNotBlank) ?: continue
        currentCoroutineContext().ensureActive()
        val file = WorkspaceFileArtifact(path, document.name, document.mimeType, document.sizeBytes)
        result += document to draftAttachmentAvailability(probe(file))
    }
    currentCoroutineContext().ensureActive()
    return result
}

/**
 * 附件路径是否仍落在当前会话可读的挂载上：挂载存在、未在移除、有读取能力，且会话目录范围包含它。
 * 切目录、移除挂载或会话撤权后返回 false，本机旧缓存不能再当原件发出。
 */
internal fun draftAttachmentWorkspaceScopeCurrent(
    path: String,
    mounts: List<WorkspaceMount>,
    sessionScope: Set<String>?,
): Boolean {
    if (path.isBlank()) return false
    val known = mounts.mapTo(mutableSetOf()) { it.id }
    val explicit = path.substringBefore(WorkspacePathParser.PREFIX_SEPARATOR, "")
    if (WorkspaceMount.isValidId(explicit) && explicit !in known) return false
    val parsed = WorkspacePathParser.parse(path, known)
    if (WorkspacePathParser.hasParentSegment(parsed.relative)) return false
    val mountId = parsed.mountId ?: WorkspacePathParser.DEFAULT_MOUNT_ID
    val mount = mounts.firstOrNull { it.id == mountId } ?: return false
    if (mount.removalPending || !mount.canRead) return false
    if (sessionScope != null && mountId !in sessionScope) return false
    return true
}

/**
 * 发前实际读取：先查临时授权是否被撤回、目录范围是否仍包含该附件，再核对原件是否可读。只读，不发送、不拿预览充原件。
 */
internal suspend fun probeDraftAttachment(
    workspace: WorkspaceManager,
    file: WorkspaceFileArtifact,
    sessionId: String,
): DraftAttachmentProbe {
    val key = sessionId.takeIf(String::isNotBlank)
    val authorized = workspace.workspaceFileGrantState(key, file.path) != WorkspaceFileGrantState.REVOKED
    val scope = workspace.sessionMountIds(key)
    // 单文件临时授权的会话不限定目录，由授权状态本身判定撤权/过期。
    val singleFileGrant = scope?.any { it.startsWith(WorkspaceFileAccess.SCOPE_PREFIX) } == true
    val scopeCurrent = singleFileGrant || draftAttachmentWorkspaceScopeCurrent(file.path, workspace.mounts(), scope)
    val localReadable = authorized && scopeCurrent && workspace.isArtifactFileAvailable(file, sessionId)
    return DraftAttachmentProbe(
        localOriginalReadable = localReadable,
        remoteOriginalConfigured = false,
        computerOnline = localReadable,
        readAuthorized = authorized,
        previewCached = false,
        workspaceScopeCurrent = scopeCurrent,
    )
}

/** 每个附件实际会以哪种形式交给模型或随消息发出。 */
enum class DraftAttachmentSendLabel {
    /** 原件直接随本次请求发送。 */
    ORIGINAL,
    /** 以工作区链接/引用发送，不附原件字节。 */
    LINK,
    /** 只发送视觉辅助模型给的说明，不发送原图。 */
    VISUAL_DESCRIPTION,
}

/** 发送前逐项展示的附件去向。 */
data class DraftAttachmentSendPreview(
    val attachmentId: String,
    val displayName: String,
    val kind: ComposerMediaKind,
    val orderIndex: Int,
    val label: DraftAttachmentSendLabel?,
    val goesToOtherModel: Boolean,
    val blocked: Boolean,
    val repairable: Boolean,
)

/**
 * 粘贴后逐项说明每个附件实际会发什么。
 *
 * 模型直接支持时算原件；纯文本模型不偷偷把图片交给另一个模型，只有显式开启视觉辅助时才标为
 * 视觉说明并注明会交给另一个模型；损坏或不支持的项标记为可单项修复（移除或重选），
 * 其余附件的顺序与文本草稿保持不变。
 */
fun previewDraftAttachmentSend(
    draft: ScopedComposerDraft,
    capabilities: ModelMediaCapabilities,
    visionHelperEnabled: Boolean = false,
    allowAuxiliaryModel: Boolean = true,
): List<DraftAttachmentSendPreview> = draft.orderedAttachments.map { attachment ->
    fun item(label: DraftAttachmentSendLabel?, other: Boolean = false, blocked: Boolean, repairable: Boolean) =
        DraftAttachmentSendPreview(
            attachmentId = attachment.id,
            displayName = attachment.displayName,
            kind = attachment.kind,
            orderIndex = attachment.orderIndex,
            label = label,
            goesToOtherModel = other,
            blocked = blocked,
            repairable = repairable,
        )
    if (attachment.corrupted) {
        item(null, blocked = true, repairable = true)
    } else {
        when (attachment.kind) {
            ComposerMediaKind.IMAGE -> when {
                capabilities.supportsImageInput -> item(DraftAttachmentSendLabel.ORIGINAL, blocked = false, repairable = false)
                visionHelperMayRunForAttachment(attachment, capabilities.supportsImageInput, visionHelperEnabled, allowAuxiliaryModel) -> item(
                    DraftAttachmentSendLabel.VISUAL_DESCRIPTION, other = true, blocked = false, repairable = false,
                )
                else -> item(null, blocked = true, repairable = true)
            }
            ComposerMediaKind.VIDEO -> when {
                capabilities.supportsVideoInput -> item(DraftAttachmentSendLabel.ORIGINAL, blocked = false, repairable = false)
                else -> item(null, blocked = true, repairable = true)
            }
            ComposerMediaKind.AUDIO -> when {
                capabilities.supportsAudioInput -> item(DraftAttachmentSendLabel.ORIGINAL, blocked = false, repairable = false)
                else -> item(null, blocked = true, repairable = true)
            }
            ComposerMediaKind.DOCUMENT -> if (capabilities.supportsDocumentTextFallback) {
                item(DraftAttachmentSendLabel.LINK, blocked = false, repairable = false)
            } else {
                item(null, blocked = true, repairable = true)
            }
        }
    }
}

/**
 * 图片是否可能交给辅助视觉模型：主模型直接支持、附件损坏、显式禁外发/私密附件或外发被禁时
 * 均不会调用辅助模型（统一视为阻塞，不静默换模型）。
 */
internal fun visionHelperMayRunForAttachment(
    attachment: DraftAttachmentEntry,
    mainSupportsImageInput: Boolean,
    visionHelperEnabled: Boolean,
    allowAuxiliaryModel: Boolean = true,
): Boolean = attachment.kind == ComposerMediaKind.IMAGE &&
    !attachment.corrupted &&
    !mainSupportsImageInput &&
    visionHelperEnabled &&
    allowAuxiliaryModel &&
    !attachment.privateOnly
