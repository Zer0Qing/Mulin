package io.zer0.muse.ui.artifact

import androidx.annotation.StringRes
import io.zer0.muse.R
import io.zer0.muse.data.artifact.WorkspaceDeliveryReview
import io.zer0.muse.data.artifact.WorkspaceDeliveryUnverifiedKind

/** 交付复核结论对应的界面说明；已核对一致时没有额外提示。 */
@StringRes
internal fun workspaceDeliveryMessageRes(review: WorkspaceDeliveryReview): Int? = when (review) {
    is WorkspaceDeliveryReview.Verified -> null
    is WorkspaceDeliveryReview.Changed -> if (review.sameSize) {
        R.string.artifact_delivery_changed_same_size
    } else {
        R.string.artifact_delivery_changed
    }
    is WorkspaceDeliveryReview.Missing -> R.string.artifact_delivery_missing
    is WorkspaceDeliveryReview.PermissionRevoked -> R.string.artifact_delivery_revoked
    is WorkspaceDeliveryReview.Unverified -> when (review.kind) {
        WorkspaceDeliveryUnverifiedKind.PENDING_MOVE -> R.string.artifact_delivery_pending_move
        WorkspaceDeliveryUnverifiedKind.LEGACY,
        WorkspaceDeliveryUnverifiedKind.OVERSIZED,
        WorkspaceDeliveryUnverifiedKind.UNAVAILABLE,
        -> R.string.artifact_delivery_unverified
    }
}

/** 权限已撤回时不再提供重新定位入口，避免继续读取原目录。 */
internal fun workspaceDeliveryAllowsRelink(review: WorkspaceDeliveryReview): Boolean = when (review) {
    is WorkspaceDeliveryReview.PermissionRevoked -> false
    else -> true
}

/** 交付版本还能从现有工作区历史里取回时，才显示复用入口。 */
internal fun workspaceDeliveryHistoryAvailable(review: WorkspaceDeliveryReview): Boolean = when (review) {
    is WorkspaceDeliveryReview.Changed -> review.historyVersion != null
    is WorkspaceDeliveryReview.Missing -> review.historyVersion != null
    is WorkspaceDeliveryReview.Verified,
    is WorkspaceDeliveryReview.PermissionRevoked,
    is WorkspaceDeliveryReview.Unverified,
    -> false
}
