package io.zer0.muse.ui.common.chat

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue

/**
 * 单轮过程里可独立折叠的节点展开状态。
 *
 * 思考块与单步操作可能带默认展开（活跃中 / 单次搜索），因此额外记录显式收起，
 * 只有与默认值不同的覆盖项才会被保存下来。
 */
data class ReplyProcessExpansion(
    val expandedReasoningIds: Set<String> = emptySet(),
    val collapsedReasoningIds: Set<String> = emptySet(),
    val expandedGroupIds: Set<String> = emptySet(),
    val expandedOperationIds: Set<String> = emptySet(),
    val collapsedOperationIds: Set<String> = emptySet(),
    val collapsedGroupIds: Set<String> = emptySet(),
) {
    fun isReasoningExpanded(id: String, defaultExpanded: Boolean = false): Boolean = when {
        id in expandedReasoningIds -> true
        id in collapsedReasoningIds -> false
        else -> defaultExpanded
    }

    fun toggleReasoning(id: String, defaultExpanded: Boolean = false): ReplyProcessExpansion =
        setReasoningExpanded(id, expanded = !isReasoningExpanded(id, defaultExpanded), defaultExpanded = defaultExpanded)

    fun setReasoningExpanded(id: String, expanded: Boolean, defaultExpanded: Boolean = false): ReplyProcessExpansion = when {
        expanded == defaultExpanded -> copy(
            expandedReasoningIds = expandedReasoningIds - id,
            collapsedReasoningIds = collapsedReasoningIds - id,
        )

        expanded -> copy(
            expandedReasoningIds = expandedReasoningIds + id,
            collapsedReasoningIds = collapsedReasoningIds - id,
        )

        else -> copy(
            expandedReasoningIds = expandedReasoningIds - id,
            collapsedReasoningIds = collapsedReasoningIds + id,
        )
    }

    fun isGroupExpanded(id: String, containsOpenStep: Boolean = false): Boolean =
        id in expandedGroupIds || (containsOpenStep && id !in collapsedGroupIds)

    fun toggleGroup(id: String, containsOpenStep: Boolean = false): ReplyProcessExpansion =
        if (isGroupExpanded(id, containsOpenStep)) {
            copy(expandedGroupIds = expandedGroupIds - id, collapsedGroupIds = collapsedGroupIds + id)
        } else {
            copy(expandedGroupIds = expandedGroupIds + id, collapsedGroupIds = collapsedGroupIds - id)
        }

    fun isOperationExpanded(id: String, defaultExpanded: Boolean = false): Boolean = when {
        id in expandedOperationIds -> true
        id in collapsedOperationIds -> false
        else -> defaultExpanded
    }

    fun toggleOperation(id: String, defaultExpanded: Boolean = false): ReplyProcessExpansion =
        setOperationExpanded(id, expanded = !isOperationExpanded(id, defaultExpanded), defaultExpanded = defaultExpanded)

    fun setOperationExpanded(id: String, expanded: Boolean, defaultExpanded: Boolean = false): ReplyProcessExpansion = when {
        expanded == defaultExpanded -> copy(
            expandedOperationIds = expandedOperationIds - id,
            collapsedOperationIds = collapsedOperationIds - id,
        )

        expanded -> copy(
            expandedOperationIds = expandedOperationIds + id,
            collapsedOperationIds = collapsedOperationIds - id,
        )

        else -> copy(
            expandedOperationIds = expandedOperationIds - id,
            collapsedOperationIds = collapsedOperationIds + id,
        )
    }

    companion object {
        val None = ReplyProcessExpansion()
    }
}

/** 交给具体操作行的展开/收起控制，供嵌入时间线的工具卡复用同一份状态。 */
internal data class ReplyOperationDisclosure(
    val expanded: Boolean,
    val onExpandedChange: (Boolean) -> Unit,
)

internal enum class ReplyProcessNodeKind { REASONING, GROUP, OPERATION }

/** 单轮过程展开状态的键控容器；内部默认按 owner 键存进 rememberSaveable，也可由外部提升。 */
@Stable
internal class ReplyProcessExpansionStateHolder(initial: ReplyProcessExpansion = ReplyProcessExpansion()) {
    var expansion by mutableStateOf(initial)
        private set

    fun update(value: ReplyProcessExpansion) {
        expansion = value
    }

    fun toggle(kind: ReplyProcessNodeKind, id: String, defaultExpanded: Boolean = false) {
        expansion = when (kind) {
            ReplyProcessNodeKind.REASONING -> expansion.toggleReasoning(id, defaultExpanded)
            ReplyProcessNodeKind.GROUP -> expansion.toggleGroup(id)
            ReplyProcessNodeKind.OPERATION -> expansion.toggleOperation(id, defaultExpanded)
        }
    }

    companion object {
        private const val SEPARATOR = "\u0001"

        internal fun saver(): Saver<ReplyProcessExpansionStateHolder, List<String>> = Saver(
            save = { holder ->
                listOf(
                    holder.expansion.expandedReasoningIds.joinToString(SEPARATOR),
                    holder.expansion.collapsedReasoningIds.joinToString(SEPARATOR),
                    holder.expansion.expandedGroupIds.joinToString(SEPARATOR),
                    holder.expansion.expandedOperationIds.joinToString(SEPARATOR),
                    holder.expansion.collapsedOperationIds.joinToString(SEPARATOR),
                    holder.expansion.collapsedGroupIds.joinToString(SEPARATOR),
                )
            },
            restore = { saved ->
                fun decode(index: Int): Set<String> = saved.getOrNull(index)
                    .orEmpty()
                    .split(SEPARATOR)
                    .filter { it.isNotEmpty() }
                    .toSet()
                ReplyProcessExpansionStateHolder(
                    ReplyProcessExpansion(
                        expandedReasoningIds = decode(0),
                        collapsedReasoningIds = decode(1),
                        expandedGroupIds = decode(2),
                        expandedOperationIds = decode(3),
                        collapsedOperationIds = decode(4),
                        collapsedGroupIds = decode(5),
                    ),
                )
            },
        )
    }
}

@Composable
internal fun rememberReplyProcessExpansionState(key: String? = null): ReplyProcessExpansionStateHolder =
    rememberSaveable(key, saver = ReplyProcessExpansionStateHolder.saver()) { ReplyProcessExpansionStateHolder() }

/** 过程时间线的测试标记。 */
internal object ReplyProcessTags {
    const val HEADER = "reply-process-header"
    const val GLYPH = "reply-process-glyph"
    const val TIMELINE = "reply-process-timeline"
    const val REASONING_BODY = "reply-process-reasoning-body"
    fun reasoning(id: String): String = "reply-process-reasoning-$id"
    fun group(key: String): String = "reply-process-group-$key"
    fun operation(id: String): String = "reply-process-operation-$id"
}
