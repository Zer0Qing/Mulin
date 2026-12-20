package io.zer0.muse.data.chat

import io.zer0.ai.core.MessageRole
import io.zer0.ai.core.UIMessage
import kotlin.uuid.Uuid

/**
 * P0 对话树模型（v2：每个用户提问版本独立挂助手回复）。
 *
 * 结构：
 * ```
 * 提问组 UserNode（variantGroupId 相同）
 *   ├─ 用户版本 1/N（UserVariant）
 *   │    └─ 助手回复组（重试产生的多版本回答）
 *   ├─ 用户版本 2/N（UserVariant，编辑/重试产生）
 *   │    └─ 各自独立的助手回复组
 *   └─ ...
 * ```
 *
 * 不变式：
 * - 切换用户版本时，助手子树一起切换，互不污染。
 * - 助手重试 = 当前用户版本下最后一个助手组新增助手变体。
 * - 编辑用户消息 = 保留旧版本，新建用户版本并放一个空助手占位组。
 * - 持久化：用户版本由 [UIMessage.variantGroupId/variantIndex/variantCount] 表达；
 *   助手消息 [UIMessage.parentGroupId] 指向所属用户版本的消息 ID（兼容旧数据按组 ID 挂载）。
 */
data class ConversationTree(
    val userNodes: List<UserNode> = emptyList(),
    val selectedUserIndex: Int = 0,
    val standaloneAssistantNodes: List<AssistantNode> = emptyList(),
    internal val snapshotVisibleIds: List<String> = emptyList(),
    private val questionPredecessors: Map<Uuid, String> = emptyMap(),
    private val ambiguousAssistantIds: Set<Uuid> = emptySet(),
) {

    val selectedUserNode: UserNode?
        get() = userNodes.getOrNull(selectedUserIndex)

    /** 当前选中的用户消息。 */
    val selectedUserVariant: UIMessage?
        get() = selectedUserNode?.currentVariant?.message

    val lastAssistantNode: AssistantNode?
        get() = selectedUserNode?.currentVariant?.assistantNodes?.lastOrNull()

    val displayMessages: List<UIMessage>
        get() {
            val selectedUsers = selectedPath()
            val selected = buildList {
                standaloneAssistantNodes.mapNotNull { it.currentVariant }
                    .filter { it.branchAttachmentParent() == null && (userNodes.isEmpty() || it.id !in ambiguousAssistantIds) }
                    .forEach { add(it) }
                selectedUsers.forEach { variant ->
                    add(variant.message)
                    variant.assistantNodes.forEach { node -> node.currentVariant?.let { add(it) } }
                }
            }
            val byAnchor = standaloneAssistantNodes.mapNotNull { it.currentVariant }
                .mapNotNull { message -> message.branchAttachmentParent()?.let { it to message } }
                .groupBy({ it.first }, { it.second })
            val (calls, thread) = selected.partition { it.callReceipt != null }
            val threadWithAttachments = buildList {
                thread.forEach { message ->
                    val (prior, following) = byAnchor[message.id.toString()].orEmpty().partition { attachment ->
                        message.role == MessageRole.ASSISTANT && attachment.delegationReceiptAnchor == null
                    }
                    addAll(prior)
                    add(message)
                    addAll(following)
                }
            }
            if (calls.isEmpty()) return threadWithAttachments
            val callOrder = orderConversationMessages(threadWithAttachments + calls)
            val callsAfter = mutableMapOf<Uuid?, MutableList<UIMessage>>()
            var previous: Uuid? = null
            callOrder.forEach { message ->
                if (message.callReceipt != null) {
                    callsAfter.getOrPut(previous) { mutableListOf() }.add(message)
                } else {
                    previous = message.id
                }
            }
            return buildList {
                addAll(callsAfter[null].orEmpty())
                threadWithAttachments.forEach { message ->
                    add(message)
                    addAll(callsAfter[message.id].orEmpty())
                }
            }
        }

    internal val lastDisplayedQuestion: UIMessage?
        get() = selectedPath().lastOrNull()?.message

    internal val continuationParentId: String?
        get() {
            val turn = selectedPath().lastOrNull()
            if (turn != null) {
                val reply = turn.assistantNodes.lastOrNull { it.currentVariant?.isConversationReply() == true }?.currentVariant
                return (reply ?: turn.message).id.toString()
            }
            return standaloneAssistantNodes.mapNotNull { it.currentVariant }.lastOrNull {
                it.isConversationReply() && it.branchAttachmentParent() == null && it.id !in ambiguousAssistantIds
            }?.id?.toString()
        }

    internal val draftBranchId: String
        get() = selectedPath().asSequence().flatMap { turn ->
            sequenceOf(turn.message) + turn.assistantNodes.asSequence().mapNotNull { it.currentVariant }
        }.lastOrNull { it.variantIndex > 0 }?.id?.toString().orEmpty()

    internal fun predecessorOf(message: UIMessage): String? = message.parentMessageId ?: questionPredecessors[message.id]

    private fun selectedPath(): List<UserVariant> {
        val anchor = selectedUserNode?.currentVariant ?: return emptyList()
        val selected = userNodes.mapNotNull { it.currentVariant }
        val owners = buildMap {
            selected.forEach { user -> user.selectedIds().forEach { put(it, user) } }
        }
        val successors = selected.groupBy { predecessorOf(it.message) }
        val seen = mutableSetOf(anchor.message.id)
        val ancestors = generateSequence(anchor) { child ->
            owners[predecessorOf(child.message)]?.takeIf { seen.add(it.message.id) }
        }.toList().asReversed()
        val descendants = generateSequence(anchor) { parent ->
            parent.selectedIds().asSequence().flatMap { successors[it].orEmpty().asSequence() }
                .lastOrNull { it.message.id !in seen }
                ?.also { seen.add(it.message.id) }
        }.drop(1)
        return ancestors + descendants
    }

    private fun UserVariant.selectedIds(): List<String> =
        listOf(message.id.toString()) + assistantNodes.mapNotNull { it.currentVariant?.id?.toString() }

    /** 当前选中用户版本的全部扁平消息（含所有助手重试变体），用于树重建时保留分支。 */
    val selectedVariantFlatMessages: List<UIMessage>
        get() {
            val variant = selectedUserNode?.currentVariant ?: return emptyList()
            return buildList {
                add(variant.message)
                variant.assistantNodes.forEach { node -> node.variants.forEach { add(it) } }
            }
        }

    /** 全部用户版本及助手重试变体的扁平消息，用于树重建时完整保留所有分支。 */
    val allFlatMessages: List<UIMessage>
        get() = buildList {
            standaloneAssistantNodes.forEach { addAll(it.variants) }
            userNodes.forEach { user ->
                user.variants.forEach { variant ->
                    add(variant.message)
                    variant.assistantNodes.forEach { node -> node.variants.forEach { add(it) } }
                }
            }
        }

    /** 某条消息所属分支组信息，供 UI 渲染变体切换器。 */
    fun branchInfoFor(messageId: Uuid): BranchInfo? {
        standaloneAssistantNodes.firstOrNull { node -> node.variants.any { it.id == messageId } }?.let {
            return it.branchInfo()
        }
        userNodes.forEach { user ->
            user.variants.forEach { variant ->
                if (variant.message.id == messageId) {
                    return BranchInfo(
                        groupId = user.currentVariant?.message?.variantGroupId ?: user.groupId,
                        parentGroupId = null,
                        selectIndex = user.selectIndex,
                        branchCount = user.variants.size,
                    )
                }
                variant.assistantNodes.forEach { assistant ->
                    if (assistant.variants.any { it.id == messageId }) {
                        return BranchInfo(
                            groupId = assistant.groupId,
                            parentGroupId = user.currentVariant?.message?.id?.toString()
                                ?: user.currentVariant?.message?.variantGroupId
                                ?: user.groupId,
                            selectIndex = assistant.selectIndex,
                            branchCount = assistant.variants.size,
                        )
                    }
                }
            }
        }
        return null
    }

    /**
     * v1.0.92: 全量 branchInfo 索引 — 供 UI 高频渲染路径 O(1) 查询。
     *
     * [branchInfoFor] 单次查询是整树遍历;聊天列表每条消息每帧调用一次时
     * 总开销 O(n²),长会话流式期间每 50ms 重算,是卡顿的主要来源之一。
     *
     * 回复版本组使用自己的可见正文作为锚点，避免工具消息重复显示同一组切换器。
     * 用户版本切换器挂在用户消息上。
     */
    fun buildBranchInfoIndex(): Map<String, BranchInfo> {
        val map = HashMap<String, BranchInfo>()
        standaloneAssistantNodes.forEach { node ->
            node.currentVariant?.let { map[it.id.toString()] = node.branchInfo() }
        }
        userNodes.forEach { user ->
            val userGroupId = user.currentVariant?.message?.variantGroupId ?: user.groupId
            user.variants.forEach { variant ->
                val userParentId = variant.message.id.toString()
                // 用户版本切换器:挂在用户消息上(编辑/重试产生的提问版本)
                map.putIfAbsent(
                    userParentId,
                    BranchInfo(
                        groupId = userGroupId,
                        parentGroupId = null,
                        selectIndex = user.selectIndex,
                        branchCount = user.variants.size,
                    ),
                )
                // 末条正文作为本轮默认锚点，因为工具消息可能被聚合显示。
                val replyNode = variant.assistantNodes.lastOrNull { node ->
                    node.variants.any { it.toolCallInfo == null }
                }
                val lastNode = variant.assistantNodes.lastOrNull()
                val anchorNode = replyNode ?: lastNode ?: return@forEach
                // 同一轮中独立编辑的较早正文也有自己的版本切换器。
                for (assistantNode in variant.assistantNodes) {
                    val message = assistantNode.currentVariant ?: continue
                    if (assistantNode !== anchorNode && (
                            assistantNode.variants.size < 2 ||
                                message.role != MessageRole.ASSISTANT || message.toolCallInfo != null
                            )
                    ) {
                        continue
                    }
                    map.putIfAbsent(
                        message.id.toString(),
                        BranchInfo(
                            groupId = assistantNode.groupId,
                            parentGroupId = userParentId,
                            selectIndex = assistantNode.selectIndex,
                            branchCount = assistantNode.variants.size,
                        ),
                    )
                }
            }
        }
        return map
    }

    fun selectUserVariant(userId: String, variantIndex: Int): ConversationTree {
        val index = userNodes.indexOfFirst { it.userId == userId }
        if (index < 0) return this
        val node = userNodes[index]
        val target = node.variants.getOrNull(variantIndex) ?: node.variants.lastOrNull() ?: return this
        return copy(
            userNodes = userNodes.toMutableList().apply {
                this[index] = node.copy(
                    selectIndex = node.variants.indexOfFirst { it.message.id == target.message.id }.coerceAtLeast(0),
                )
            },
            selectedUserIndex = index,
        )
    }

    fun selectAssistantVariant(userGroupId: String, assistantGroupId: String, index: Int): ConversationTree {
        val nodeIndex = userNodes.indexOfFirst { user ->
            val current = user.currentVariant ?: return@indexOfFirst false
            current.message.id.toString() == userGroupId ||
                (current.message.variantGroupId ?: user.groupId) == userGroupId
        }
        if (nodeIndex < 0) return this
        val node = userNodes[nodeIndex]
        val current = node.currentVariant ?: return this

        val updatedVariant = current.copy(
            assistantNodes = current.assistantNodes.map { assistant ->
                if (assistant.groupId == assistantGroupId) assistant.selectVariant(index) else assistant
            },
        )
        return copy(
            userNodes = userNodes.toMutableList().apply {
                this[nodeIndex] = node.copy(
                    variants = node.variants.toMutableList().apply {
                        this[node.selectIndex] = updatedVariant
                    },
                )
            },
            selectedUserIndex = nodeIndex,
        )
    }

    internal fun selectMessageVersion(id: Uuid): ConversationTree? {
        for (node in standaloneAssistantNodes) {
            val index = node.variants.indexOfFirst { it.id == id }
            if (index >= 0) {
                val attached = Uuid.parseOrNull(node.variants[index].branchAttachmentParent().orEmpty())
                val onBranch = attached != null && userNodes.any { user ->
                    user.variants.any { variant ->
                        variant.message.id == attached || variant.assistantNodes.any { reply -> reply.variants.any { it.id == attached } }
                    }
                }
                val owner = if (onBranch) selectMessageVersion(attached) else this
                return owner?.selectStandaloneAssistantVariant(node.groupId, index)
            }
        }
        for (user in userNodes) {
            for ((userIndex, variant) in user.variants.withIndex()) {
                if (variant.message.id == id) return selectUserVariant(user.userId, userIndex).selectAncestors()
                for (node in variant.assistantNodes) {
                    val replyIndex = node.variants.indexOfFirst { it.id == id }
                    if (replyIndex >= 0) {
                        return selectUserVariant(user.userId, userIndex)
                            .selectAssistantVariant(variant.message.id.toString(), node.groupId, replyIndex)
                            .selectAncestors()
                    }
                }
            }
        }
        return null
    }

    private fun selectAncestors(): ConversationTree {
        val selected = selectedUserVariant ?: return this
        val nodes = userNodes.toMutableList()
        val references = buildMap {
            userNodes.forEachIndexed { nodeIndex, node ->
                node.variants.forEachIndexed { index, variant ->
                    put(variant.message.id.toString(), Ancestor(nodeIndex, index))
                    variant.assistantNodes.forEachIndexed { group, assistant ->
                        assistant.variants.forEachIndexed { version, reply ->
                            put(reply.id.toString(), Ancestor(nodeIndex, index, group, version))
                        }
                    }
                }
            }
        }
        var parent = predecessorOf(selected)
        val visited = mutableSetOf(selectedUserIndex)
        while (parent != null) {
            val ref = references[parent] ?: break
            if (!visited.add(ref.node)) break
            val node = nodes[ref.node]
            val variant = node.variants[ref.variant]
            val assistants = variant.assistantNodes.mapIndexed { index, group ->
                if (index == ref.assistant) group.selectVariant(ref.version) else group
            }
            nodes[ref.node] = node.copy(
                selectIndex = ref.variant,
                variants = node.variants.mapIndexed { index, option ->
                    if (index == ref.variant) option.copy(assistantNodes = assistants) else option
                },
            )
            parent = predecessorOf(variant.message)
        }
        return copy(userNodes = nodes)
    }

    private data class Ancestor(val node: Int, val variant: Int, val assistant: Int = -1, val version: Int = 0)

    internal fun selectStandaloneAssistantVariant(groupId: String, index: Int): ConversationTree = copy(
        standaloneAssistantNodes = standaloneAssistantNodes.map { node ->
            if (node.groupId == groupId) node.selectVariant(index) else node
        },
    )

    internal fun mapMessages(transform: (UIMessage) -> UIMessage): ConversationTree = copy(
        standaloneAssistantNodes = standaloneAssistantNodes.map { node -> node.copy(variants = node.variants.map(transform)) },
        userNodes = userNodes.map { user ->
            user.copy(
                variants = user.variants.map { variant ->
                    variant.copy(
                        message = transform(variant.message),
                        assistantNodes = variant.assistantNodes.map { node -> node.copy(variants = node.variants.map(transform)) },
                    )
                },
            )
        },
    )

    /**
     * v1.0.80 (T-4): 从树中移除单条消息(删除消息时同步树)。
     *
     * 删除消息后若树不更新,切回会话时 rebuildConversationTree 会通过
     * mergeRebuildMessages 把旧树里的被删消息合并回来,导致已删消息"复活"
     * (用户反馈:删了重进还在,旧消息突然变最新)。
     * 此方法把该消息从所有用户变体/助手变体中剔除,并重排 variantIndex/variantCount。
     */
    fun removeMessage(messageId: Uuid): ConversationTree = removeMessages(setOf(messageId))

    internal fun removeMessages(messageIds: Set<Uuid>): ConversationTree {
        if (messageIds.isEmpty()) return this
        val standalone = standaloneAssistantNodes.mapNotNull { it.removeMessages(messageIds) }
        var changed = standalone != standaloneAssistantNodes
        val newNodes = userNodes.mapNotNull { user ->
            val remainingVariants = user.variants.mapNotNull { variant ->
                if (variant.message.id in messageIds) {
                    changed = true
                    null
                } else {
                    val newAssistantNodes = variant.assistantNodes.mapNotNull { it.removeMessages(messageIds) }
                    if (newAssistantNodes != variant.assistantNodes) changed = true
                    variant.copy(assistantNodes = newAssistantNodes)
                }
            }
            if (remainingVariants.isEmpty()) {
                changed = true
                null
            } else {
                val reindexed = remainingVariants.mapIndexed { idx, variant ->
                    if (variant.message.variantIndex != idx || variant.message.variantCount != remainingVariants.size) {
                        changed = true
                        variant.copy(
                            message = variant.message.copy(
                                variantIndex = idx,
                                variantCount = remainingVariants.size,
                            ),
                        )
                    } else {
                        variant
                    }
                }
                user.copy(
                    variants = reindexed,
                    selectIndex = selectionAfterRemoval(user.variants, user.selectIndex, reindexed) { it.message.id },
                )
            }
        }
        if (!changed) return this
        val selected = selectionAfterRemoval(userNodes, selectedUserIndex, newNodes) { it.userId }
        return copy(userNodes = newNodes, selectedUserIndex = selected, standaloneAssistantNodes = standalone)
    }

    private fun AssistantNode.removeMessages(messageIds: Set<Uuid>): AssistantNode? {
        val remaining = variants.filterNot { it.id in messageIds }
        if (remaining.isEmpty()) return null
        val reindexed = remaining.mapIndexed { index, message ->
            if (message.variantIndex == index && message.variantCount == remaining.size) {
                message
            } else {
                message.copy(variantIndex = index, variantCount = remaining.size)
            }
        }
        if (reindexed == variants) return this
        return copy(variants = reindexed, selectIndex = selectionAfterRemoval(variants, selectIndex, reindexed) { it.id })
    }

    private fun <T, K> selectionAfterRemoval(before: List<T>, selected: Int, remaining: List<T>, id: (T) -> K): Int {
        val preceding = before.take((selected + 1).coerceAtLeast(0)).mapTo(HashSet(), id)
        return remaining.indexOfLast { id(it) in preceding }.coerceAtLeast(0)
    }

    /** 最新一轮上的按钮使用它自己的消息身份，避免沿用用户刚浏览的较早轮次。 */
    fun retryLatestAssistant(expectedMessageId: Uuid, failedReplyId: Uuid? = null): TreeUpdate {
        val current = selectedPath().lastOrNull() ?: return TreeUpdate(this, null, null)
        val replyNode = current.assistantNodes.lastOrNull { node ->
            node.variants.any { it.role == MessageRole.ASSISTANT && it.toolCallInfo == null }
        }
        val reply = replyNode?.currentVariant
        if (expectedMessageId != current.message.id && expectedMessageId != reply?.id) {
            return TreeUpdate(this, null, null)
        }
        val index = userNodes.indexOfFirst { it.currentVariant?.message?.id == current.message.id }
        val selected = copy(selectedUserIndex = index)
        if (expectedMessageId == current.message.id && reply != null && reply == replyNode.variants.last() &&
            (failedReplyId == null || failedReplyId == reply.id) && reply.isEmptyChatReply() &&
            allFlatMessages.none { it.parentMessageId == reply.id.toString() || it.parentGroupId == reply.id.toString() }
        ) {
            val placeholder = reply.copy(variantGroupId = replyNode.groupId, parentGroupId = current.message.id.toString())
            return TreeUpdate(
                selected.mapMessages { if (it.id == placeholder.id) placeholder else it },
                placeholder,
                replyNode.groupId,
            )
        }
        val retry = selected.retryLastAssistant()
        val newReply = retry.newMessage
        if (replyNode != null || newReply == null || failedReplyId == null || allFlatMessages.any { it.id == failedReplyId }) return retry
        val sameSlot = newReply.copy(id = failedReplyId)
        return retry.copy(tree = retry.tree.mapMessages { if (it.id == newReply.id) sameSlot else it }, newMessage = sameSlot)
    }

    /** 重试当前用户版本下的最后一条助手回复，返回新树 + 需持久化的新消息。 */
    fun retryLastAssistant(): TreeUpdate = retryAssistant(null)

    internal fun retrySelectedAssistant(expectedReplyId: Uuid): TreeUpdate {
        val current = selectedPath().lastOrNull() ?: return TreeUpdate(this, null, null)
        val index = userNodes.indexOfFirst { it.currentVariant?.message?.id == current.message.id }
        return copy(selectedUserIndex = index).retryAssistant(expectedReplyId)
    }

    private fun retryAssistant(expectedReplyId: Uuid?): TreeUpdate {
        val user = selectedUserNode ?: return TreeUpdate(this, null, null)
        val variant = user.currentVariant ?: return TreeUpdate(this, null, null)
        val userMsg = variant.message
        val userGroupId = userMsg.variantGroupId ?: user.groupId

        if (variant.assistantNodes.isEmpty()) {
            if (expectedReplyId != null) return TreeUpdate(this, null, null)
            val groupId = "asg_" + Uuid.random()
            // v1.0.85 (T-1): 重发新消息的 createdAt 用"用户消息+1ms"而非当前时间 —
            // 此前用 System.currentTimeMillis(),重发后消息时序跳到末尾,
            // ConversationTree 把它挂到最后一个用户消息下(第一句回复变最后一句)。
            val newMsg = UIMessage(
                role = MessageRole.ASSISTANT,
                content = "",
                createdAt = userMsg.createdAt + 1,
                variantGroupId = groupId,
                variantIndex = 0,
                variantCount = 1,
                parentGroupId = userMsg.id.toString(),
            )
            val updatedVariant = variant.copy(
                assistantNodes = listOf(AssistantNode(groupId, listOf(newMsg), 0)),
            )
            return TreeUpdate(
                tree = replaceCurrentVariant(updatedVariant),
                newMessage = newMsg,
                changedGroupId = groupId,
            )
        }

        // v1.0.92: 只认「回复节点」— 存在非工具消息变体的节点。工具展示消息
        // (toolCallInfo != null) 是独立节点,不是可重试的「回复」;旧实现直接取 last(),
        // 有工具调用时会把新变体挂进「工具组」,工具卡变成「工具/回复」的 1/2 变体。
        val replyIndex = variant.assistantNodes.indexOfLast { node ->
            if (expectedReplyId == null) {
                node.variants.any { it.role == MessageRole.ASSISTANT && it.toolCallInfo == null }
            } else {
                node.currentVariant?.id == expectedReplyId
            }
        }
        if (replyIndex < 0) {
            if (expectedReplyId != null) return TreeUpdate(this, null, null)
            // 本轮只有工具消息(生成中断/被停止):还没有可重试的回复,
            // 在末尾新增一个全新回复组,重试从「空回复」重新开始。
            val groupId = "asg_" + Uuid.random()
            val anchorAt = variant.assistantNodes.last().currentVariant?.createdAt
                ?: userMsg.createdAt
            val newMsg = UIMessage(
                role = MessageRole.ASSISTANT,
                content = "",
                createdAt = anchorAt + 1,
                variantGroupId = groupId,
                variantIndex = 0,
                variantCount = 1,
                parentGroupId = userMsg.id.toString(),
            )
            val updatedVariant = variant.copy(
                assistantNodes = variant.assistantNodes + AssistantNode(groupId, listOf(newMsg), 0),
            )
            return TreeUpdate(
                tree = replaceCurrentVariant(updatedVariant),
                newMessage = newMsg,
                changedGroupId = groupId,
            )
        }

        val last = variant.assistantNodes[replyIndex]
        val newIndex = last.variants.size
        val newCount = newIndex + 1
        // v1.0.85 (T-1): 新变体继承原组第一条消息的 createdAt(保持位置稳定),
        // 而非当前时间 — 否则重发的回复时序跳到末尾、显示位置错乱。
        val baseCreatedAt = last.variants.firstOrNull()?.createdAt ?: last.currentVariant?.createdAt ?: userMsg.createdAt
        val newMsg = UIMessage(
            role = MessageRole.ASSISTANT,
            content = "",
            createdAt = baseCreatedAt + newIndex,
            variantGroupId = last.groupId,
            variantIndex = newIndex,
            variantCount = newCount,
            parentGroupId = userMsg.id.toString(),
        )
        val updatedAssistant = last.copy(
            variants = last.variants.map { it.copy(variantGroupId = last.groupId, variantCount = newCount) } + newMsg,
            selectIndex = newIndex,
        )
        val updatedVariant = variant.copy(
            // v1.0.92: 按下标替换被重试的回复节点。修复前用 dropLast(1) + 副本,
            // 仅在 last 恰好是列表末项时等价;工具节点排在回复节点之后时,
            // 会把更新副本追加到末尾、原回复组保持旧状态(变体丢失)。
            assistantNodes = variant.assistantNodes.toMutableList().apply {
                this[replyIndex] = updatedAssistant
            },
        )
        return TreeUpdate(
            tree = replaceCurrentVariant(updatedVariant),
            newMessage = newMsg,
            changedGroupId = last.groupId,
        )
    }

    /** 编辑用户消息：保留旧版本，新建用户版本并放一个空助手占位组。 */
    fun editUserMessage(messageId: Uuid, newContent: String): EditUpdate? {
        val nodeIndex = userNodes.indexOfFirst { user ->
            user.variants.any { it.message.id == messageId && it.message.role == MessageRole.USER }
        }
        if (nodeIndex < 0) return null
        val user = userNodes[nodeIndex]
        val original = user.variants.first { it.message.id == messageId }.message

        val userGroupId = user.currentVariant?.message?.variantGroupId ?: user.groupId
        val newIndex = user.variants.size
        val newCount = newIndex + 1
        val now = System.currentTimeMillis()
        // 新变体的 createdAt 必须**贴着原消息**，不能用 now：
        // 重建树（fromMessages）按 createdAt 排序，用 now 会把这条排到整个会话最后，
        // 于是「编辑中间那条」看起来变成「在末尾又发了一条」—— 用户反馈的正是这个。
        // 与助手变体（retryAssistant）保持同一套做法：base + 序号。
        val baseCreatedAt = user.currentVariant?.message?.createdAt ?: now
        val newUserMsg = UIMessage(
            role = MessageRole.USER,
            content = newContent,
            createdAt = baseCreatedAt + newIndex,
            variantGroupId = userGroupId,
            variantIndex = newIndex,
            variantCount = newCount,
            imageUrls = original.imageUrls,
            imageBase64List = original.imageBase64List,
            videoFileUri = original.videoFileUri,
            videoMimeType = original.videoMimeType,
            voiceUri = original.voiceUri,
            voiceDurationMs = original.voiceDurationMs,
            attachments = original.attachments,
            replyToMessageId = original.replyToMessageId,
            parentMessageId = predecessorOf(original),
        )
        val placeholderGroupId = "asg_" + Uuid.random()
        val placeholder = UIMessage(
            role = MessageRole.ASSISTANT,
            content = "",
            createdAt = newUserMsg.createdAt + 1,
            variantGroupId = placeholderGroupId,
            variantIndex = 0,
            variantCount = 1,
            parentGroupId = newUserMsg.id.toString(),
        )
        val newVariant = UserVariant(
            message = newUserMsg,
            assistantNodes = listOf(AssistantNode(placeholderGroupId, listOf(placeholder), 0)),
        )
        val existingReplyParents = mutableMapOf<Uuid, Uuid>()
        val updatedVariants = user.variants.map { variant ->
            val parent = variant.message.id
            val assistantNodes = variant.assistantNodes.map { node ->
                node.copy(
                    variants = node.variants.map { reply ->
                        if (reply.role == MessageRole.ASSISTANT && reply.parentGroupId != parent.toString()) {
                            existingReplyParents[reply.id] = parent
                            reply.copy(parentGroupId = parent.toString())
                        } else {
                            reply
                        }
                    },
                )
            }
            variant.copy(
                message = variant.message.copy(variantGroupId = userGroupId, variantCount = newCount),
                assistantNodes = assistantNodes,
            )
        }
        val updatedUser = user.copy(
            variants = updatedVariants + newVariant,
            selectIndex = newIndex,
        )
        val newNodes = userNodes.toMutableList().apply { this[nodeIndex] = updatedUser }
        return EditUpdate(
            tree = copy(userNodes = newNodes, selectedUserIndex = nodeIndex),
            newUserMessage = newUserMsg,
            newAssistantPlaceholder = placeholder,
            existingReplyParents = existingReplyParents,
        )
    }

    /**
     * v2.5.3 (P3-1): 编辑助手消息 —— 一律新增版本节点，旧版本永久保留在分支里。
     *
     * 与 [retryLastAssistant] 的差别：重试是“重新生成一个空回复变体”，编辑是“用用户写好的内容
     * 作为新回复变体”，两者都遵循“不覆盖、只追加”的多分支原则，旧回复永远可回溯。
     *
     * @return null 表示未找到目标助手消息；否则返回新树 + 新消息（需持久化）。
     */
    fun editAssistantMessage(messageId: Uuid, newContent: String): TreeUpdate? {
        val nodeIndex = userNodes.indexOfFirst { user ->
            user.currentVariant?.assistantNodes?.any { it.currentVariant?.id == messageId } == true
        }
        val user = userNodes.getOrNull(nodeIndex) ?: return null
        val variant = user.currentVariant ?: return null
        val replyIndex = variant.assistantNodes.indexOfFirst { it.currentVariant?.id == messageId }
        val node = variant.assistantNodes.getOrNull(replyIndex) ?: return null
        val original = node.currentVariant ?: return null
        if (original.role != MessageRole.ASSISTANT || original.toolCallInfo != null ||
            !original.toolCalls.isNullOrEmpty() || newContent.isBlank()
        ) {
            return null
        }
        val newIndex = node.variants.size
        val newCount = newIndex + 1
        // 新版本继承原版 createdAt 基准 + index，保持位置稳定（与重生成同口径）。
        val baseCreatedAt = node.variants.firstOrNull()?.createdAt ?: original.createdAt
        val edited =
            UIMessage(
                role = MessageRole.ASSISTANT,
                content = newContent,
                createdAt = baseCreatedAt + newIndex,
                imageUrls = original.imageUrls,
                imageBase64List = original.imageBase64List,
                videoFileUri = original.videoFileUri,
                videoMimeType = original.videoMimeType,
                voiceUri = original.voiceUri,
                voiceDurationMs = original.voiceDurationMs,
                attachments = original.attachments,
                replyToMessageId = original.replyToMessageId,
                variantGroupId = node.groupId,
                variantIndex = newIndex,
                variantCount = newCount,
                parentGroupId = variant.message.id.toString(),
            )
        val updatedNode =
            node.copy(
                variants = node.variants.map {
                    it.copy(variantGroupId = node.groupId, variantCount = newCount, parentGroupId = edited.parentGroupId)
                } + edited,
                selectIndex = newIndex,
            )
        val updatedVariant =
            variant.copy(
                assistantNodes = variant.assistantNodes.toMutableList().apply { this[replyIndex] = updatedNode },
            )
        val updatedUser = user.copy(
            variants = user.variants.toMutableList().apply {
                this[user.selectIndex] = updatedVariant
            },
        )
        return TreeUpdate(
            tree = copy(userNodes = userNodes.toMutableList().apply { this[nodeIndex] = updatedUser }, selectedUserIndex = nodeIndex),
            newMessage = edited,
            changedGroupId = node.groupId,
        )
    }

    private fun replaceCurrentVariant(updated: UserVariant): ConversationTree {
        val user = selectedUserNode ?: return this
        return copy(
            userNodes = userNodes.toMutableList().apply {
                val idx = indexOfFirst { it.userId == user.userId }
                if (idx >= 0) {
                    this[idx] = user.copy(
                        variants = user.variants.toMutableList().apply {
                            this[user.selectIndex] = updated
                        },
                    )
                }
            },
        )
    }

    data class BranchInfo(
        val groupId: String,
        val parentGroupId: String?,
        val selectIndex: Int,
        val branchCount: Int,
    )

    data class TreeUpdate(
        val tree: ConversationTree,
        val newMessage: UIMessage?,
        val changedGroupId: String?,
    )

    data class EditUpdate(
        val tree: ConversationTree,
        val newUserMessage: UIMessage,
        val newAssistantPlaceholder: UIMessage,
        val existingReplyParents: Map<Uuid, Uuid> = emptyMap(),
    )

    /** 用户提问组：同一 variantGroupId 的多个用户版本共享“提问位置”。 */
    data class UserNode(
        val userId: String,
        val groupId: String,
        val variants: List<UserVariant>,
        val selectIndex: Int = variants.lastIndex.coerceAtLeast(0),
    ) {
        val currentVariant: UserVariant?
            get() = variants.getOrNull(selectIndex)

        fun selectVariant(index: Int): UserNode = copy(selectIndex = index.coerceIn(0, variants.lastIndex))
    }

    /** 用户版本：一条用户消息 + 它自己的助手回复组。 */
    data class UserVariant(
        val message: UIMessage,
        val assistantNodes: List<AssistantNode> = emptyList(),
    )

    /** 助手回复组：同一回复位置的多个重试变体。 */
    data class AssistantNode(
        val groupId: String,
        val variants: List<UIMessage>,
        val selectIndex: Int = variants.lastIndex.coerceAtLeast(0),
    ) {
        val currentVariant: UIMessage?
            get() = variants.getOrNull(selectIndex)

        fun selectVariant(index: Int): AssistantNode = copy(selectIndex = index.coerceIn(0, variants.lastIndex))

        internal fun branchInfo() = BranchInfo(groupId, parentGroupId = null, selectIndex = selectIndex, branchCount = variants.size)
    }

    companion object {
        /**
         * 从扁平消息列表重建对话树。
         *
         * 兼容两种数据：
         * 1. 新数据：assistant 消息带 [UIMessage.parentGroupId] = 用户版本消息 ID，精确挂载。
         * 2. 旧数据：parentGroupId 为用户组 ID，挂到该组最后一个用户版本。
         */
        fun build(messages: List<UIMessage>, previous: ConversationTree? = null): ConversationTree {
            if (messages.isEmpty()) return ConversationTree()
            // 树重建不能信任调用方当前 List 的插入顺序：它可能来自旧快照合并、
            // 分页回灌或流式异步更新。统一按持久化顺序先排一次，防止旧消息被挂到最前。
            val orderedMessages = orderConversationMessages(messages)

            val groups = LinkedHashMap<String, MutableList<UIMessage>>()
            val groupOrder = LinkedHashSet<String>()
            orderedMessages.forEach { msg ->
                val gid = msg.variantGroupId ?: msg.id.toString()
                groups.getOrPut(gid) { mutableListOf() }.add(msg)
                groupOrder.add(gid)
            }

            // v1.0.63: 归一化分支索引/计数，修复历史数据中同一组重复 variantIndex。
            groups.forEach { (_, msgs) ->
                val sorted = msgs.sortedWith(compareBy({ it.variantIndex }, { it.createdAt }))
                val normalized = sorted.mapIndexed { idx, msg ->
                    msg.copy(variantIndex = idx, variantCount = sorted.size)
                }
                msgs.clear()
                msgs.addAll(normalized)
            }

            // A window can encounter a reply before the question it explicitly belongs to.
            val userNodes = groupOrder.mapNotNullTo(mutableListOf()) { gid ->
                val variants = groups.getValue(gid)
                if (variants.first().role == MessageRole.USER) {
                    UserNode(userId = "usn_" + Uuid.random(), groupId = gid, variants = variants.map { UserVariant(message = it) })
                } else {
                    null // Only questions create turns.
                }
            }
            val userNodeByGroup = userNodes.withIndex().associate { (index, node) -> node.groupId to index }
            val userVariantById = HashMap<String, UserVariant>()
            userNodes.forEach { node -> node.variants.forEach { userVariantById[it.message.id.toString()] = it } }
            val standalone = mutableListOf<AssistantNode>()
            val unowned = mutableSetOf<Uuid>()
            val assistantIds = orderedMessages.filter { it.role == MessageRole.ASSISTANT }.mapTo(HashSet()) { it.id.toString() }
            var lastUserGroupId: String? = null

            groupOrder.forEach { gid ->
                val groupMsgs = groups.getValue(gid)
                val first = groupMsgs.first()
                if (first.callReceipt != null || first.delegationReceiptAnchor != null ||
                    first.toolCallInfo != null && first.branchAttachmentParent() != null ||
                    first.branchAttachmentParent() in assistantIds
                ) {
                    standalone += AssistantNode(groupId = gid, variants = groupMsgs)
                    return@forEach
                }
                when (first.role) {
                    MessageRole.USER -> lastUserGroupId = gid
                    MessageRole.ASSISTANT -> {
                        val refs = groupMsgs.mapNotNull { it.parentGroupId ?: it.parentMessageId }.distinct()
                        val ref = refs.singleOrNull()
                        val targetVariant = if (refs.isNotEmpty()) {
                            ref?.let { key ->
                                userVariantById[key] ?: userNodeByGroup[key]?.let { userNodes[it].variants.singleOrNull() }
                            }
                        } else {
                            lastUserGroupId?.let { gidRef ->
                                userNodeByGroup[gidRef]?.let { idx ->
                                    val node = userNodes[idx]
                                    val groupCreatedAt = groupMsgs.first().createdAt
                                    node.variants.singleOrNull()
                                        ?: node.variants.singleOrNull { it.message.createdAt <= groupCreatedAt }
                                }
                            }
                        }
                        if (targetVariant == null) {
                            if (refs.isNotEmpty() || lastUserGroupId != null) groupMsgs.mapTo(unowned) { it.id }
                            standalone += AssistantNode(groupId = gid, variants = groupMsgs)
                            return@forEach
                        }
                        val messageId = targetVariant.message.id.toString()
                        replaceUserVariant(userNodes, userVariantById, messageId) { variant ->
                            val existingIdx = variant.assistantNodes.indexOfFirst { it.groupId == gid }
                            if (existingIdx >= 0) {
                                variant.copy(
                                    assistantNodes = variant.assistantNodes.toMutableList().apply {
                                        this[existingIdx] = this[existingIdx].copy(
                                            variants = mergeVariants(this[existingIdx].variants, groupMsgs),
                                        )
                                    },
                                )
                            } else {
                                variant.copy(
                                    assistantNodes = variant.assistantNodes + AssistantNode(
                                        groupId = gid,
                                        variants = groupMsgs,
                                        selectIndex = groupMsgs.lastIndex.coerceAtLeast(0),
                                    ),
                                )
                            }
                        }
                    }
                    else -> {
                        val targetVariant = lastUserGroupId?.let { gidRef ->
                            userNodeByGroup[gidRef]?.let { idx -> userNodes[idx].variants.lastOrNull() }
                        } ?: return@forEach
                        val messageId = targetVariant.message.id.toString()
                        replaceUserVariant(userNodes, userVariantById, messageId) { variant ->
                            variant.copy(
                                assistantNodes = variant.assistantNodes + AssistantNode(
                                    groupId = gid,
                                    variants = groupMsgs,
                                    selectIndex = groupMsgs.lastIndex.coerceAtLeast(0),
                                ),
                            )
                        }
                    }
                }
            }

            val predecessors = inferLegacyPredecessors(userNodes, orderedMessages) + previous?.questionPredecessors.orEmpty()
            val defaultIndex = userNodes.indexOfFirst { node ->
                node.currentVariant?.message?.let { it.parentMessageId == null && it.id !in predecessors } == true
            }.coerceAtLeast(0)
            return restoreSelection(
                ConversationTree(
                    userNodes = userNodes,
                    selectedUserIndex = if (userNodes.drop(1).all { node ->
                            node.currentVariant?.message?.let { it.parentMessageId != null || it.id in predecessors } == true
                        }
                    ) {
                        userNodes.lastIndex.coerceAtLeast(0)
                    } else {
                        defaultIndex
                    },
                    standaloneAssistantNodes = standalone,
                    questionPredecessors = predecessors,
                    ambiguousAssistantIds = unowned,
                ),
                previous,
            )
        }

        private fun inferLegacyPredecessors(nodes: List<UserNode>, orderedMessages: List<UIMessage>): Map<Uuid, String> {
            val positions = orderedMessages.mapIndexed { index, message -> message.id to index }.toMap()
            return buildMap {
                nodes.zipWithNext().forEach { (previous, current) ->
                    val source = current.variants.minBy { positions.getValue(it.message.id) }.message
                    val boundary = positions.getValue(source.id)
                    // A legacy link is recoverable only if the preceding question and final answer were unique at that time.
                    val owner = previous.variants.singleOrNull { positions.getValue(it.message.id) < boundary }
                    val group = owner?.assistantNodes?.lastOrNull { node ->
                        node.variants.any {
                            it.role == MessageRole.ASSISTANT && it.toolCallInfo == null &&
                                positions.getValue(it.id) < boundary
                        }
                    }
                    val inferred = if (group == null) {
                        owner?.message?.id
                    } else {
                        group.variants.singleOrNull { positions.getValue(it.id) < boundary }?.id
                    }
                    val predecessor = source.parentMessageId ?: inferred?.toString()
                    if (predecessor != null) {
                        current.variants.forEach {
                            if (it.message.parentMessageId == null) put(it.message.id, predecessor)
                        }
                    }
                }
            }
        }

        private fun replaceUserVariant(
            userNodes: MutableList<UserNode>,
            userVariantById: MutableMap<String, UserVariant>,
            messageId: String,
            transform: (UserVariant) -> UserVariant,
        ) {
            for (i in userNodes.indices) {
                val node = userNodes[i]
                val idx = node.variants.indexOfFirst { it.message.id.toString() == messageId }
                if (idx >= 0) {
                    val newVariant = transform(node.variants[idx])
                    userNodes[i] = node.copy(
                        variants = node.variants.toMutableList().apply { this[idx] = newVariant },
                    )
                    userVariantById[messageId] = newVariant
                    return
                }
            }
        }

        private fun mergeVariants(existing: List<UIMessage>, incoming: List<UIMessage>): List<UIMessage> {
            val merged = LinkedHashMap<String, UIMessage>()
            (existing + incoming).forEach { msg -> merged[msg.id.toString()] = msg }
            return merged.values.sortedWith(compareBy({ it.variantIndex }, { it.createdAt }))
        }
    }
}

private fun UIMessage.branchAttachmentParent(): String? =
    if (role == MessageRole.ASSISTANT) parentMessageId ?: parentGroupId?.takeIf { toolCallInfo != null } else null

private fun UIMessage.isConversationReply(): Boolean = role == MessageRole.ASSISTANT && toolCallInfo == null && callReceipt == null

internal fun List<UIMessage>.forChatRequest(): List<UIMessage> = filter {
    it.delegationReceiptAnchor == null && it.toolCallInfo == null &&
        !(it.role == MessageRole.ASSISTANT && it.content == io.zer0.muse.data.session.MessageMarkers.NO_VISIBLE_REPLY)
}.mapNotNull { message ->
    val markers = io.zer0.muse.data.session.MessageMarkers
    if (message.role != MessageRole.ASSISTANT || markers.restartInterruption(message.reasoningReceiptJson) == null) {
        return@mapNotNull message
    }
    message.copy(reasoningReceiptJson = markers.clearRestartInterruption(message.reasoningReceiptJson))
        .takeUnless { it.content.isBlank() && it.isEmptyChatReply() }
}

internal fun projectChatWarmupHistory(dbHistory: List<UIMessage>, displayed: List<UIMessage>): List<UIMessage> {
    val question = displayed.lastOrNull { it.role == MessageRole.USER } ?: return displayed.forChatRequest()
    val known = dbHistory.mapTo(HashSet()) { it.id }
    val full = ConversationTree.build(dbHistory + displayed.filter { it.id !in known }, ConversationTree.build(displayed))
    val visible = full.selectMessageVersion(question.id)?.displayMessages ?: return displayed.forChatRequest()
    val boundary = visible.indexOfFirst { it.id == question.id }
    return (if (boundary < 0) displayed else visible.take(boundary + 1)).forChatRequest()
}

/**
 * 重建树时合并旧树全部分支与当前扁平显示，保证新消息不丢、旧重试/编辑分支保留。
 *
 * @param summarizedIds v2.3.2 (D): 已被上下文摘要覆盖的消息 id —— 这些原文不再从旧树合并回来，
 *        否则"摘要 + 原文"会同时留在上下文里(token 双计)，压缩等于白做。
 *        (调用方从 `io.zer0.muse.transformer.CompressionSummaryStore` 取;缺省空集 = 旧行为。)
 */
fun mergeRebuildMessages(tree: ConversationTree, current: List<UIMessage>, summarizedIds: Set<String> = emptySet()): List<UIMessage> {
    // Snapshot 只保存分支选择。SnapshotStore 为了还原树形结构会构造 createdAt=0、
    // content 为空、随机 id 的虚拟用户节点；这些节点绝不能混入真实消息，否则会被
    // 排到列表最前面，表现为“旧消息跑到最前面”。
    val persistedTreeMessages =
        tree.allFlatMessages.filter { it.createdAt > 0L && it.id.toString() !in summarizedIds }
    if (persistedTreeMessages.isEmpty()) return orderConversationMessages(current)
    val merged = linkedMapOf<String, UIMessage>()
    // 旧树只负责补充当前列表缺失的分支；同一 id 的内容必须由当前列表胜出。
    // 否则流式最终回复会被较早的树快照覆盖，表现为正文闪现后消失。
    val source = persistedTreeMessages + current
    source.forEach { message -> merged[message.id.toString()] = message }
    return orderConversationMessages(merged.values.toList())
}

/** 会话消息唯一的内存排序规则，必须与 MessageDao/MessageProjector 保持一致。 */
fun orderConversationMessages(messages: List<UIMessage>): List<UIMessage> {
    fun UIMessage.stableOrder(): Long? = when {
        commitSeq > 0L -> commitSeq
        seq > 0L -> seq
        else -> null
    }

    // 旧导入/旧快照可能完全没有 seq。此时 createdAt 也可能不可信，
    // 不能无条件重排，数据库传入顺序才是唯一可用顺序。
    if (messages.none { it.stableOrder() != null }) return messages

    // v2.3.2: 改成"先给每条消息算一个键,再单键排序" —— 原实现逐对比较,对"一边有序一边无序"
    // 的一对退回 createdAt,三个消息就能成环(实测 A(seq=10,createdAt=3000)、B(seq=0,createdAt=1000)、
    // C(seq=20,createdAt=100) 会同时得出 A>C、A<B、B<C),TimSort 下可能抛
    // "Comparison method violates its general contract!" 或给出不稳定顺序。
    // 标尺:有序消息按 seq 排名占偶数位(seq 优先,与既有一致);
    //       无序消息按"createdAt 早于它的有序消息条数"占奇数位(仍按时间插回正确时间段)。
    // 键在排序前一次算好,因此比较器是严格全序(传递、反对称、自反),不再依赖比较顺序。
    val ordered = messages.filter { it.stableOrder() != null }.sortedBy { it.stableOrder() }
    val unordered = messages.filter { it.stableOrder() == null }
    val keys = HashMap<String, Long>(messages.size)
    ordered.forEachIndexed { index, message -> keys[message.id.toString()] = index * 2L }
    val orderedTimes = ordered.map { it.createdAt }.sorted()
    unordered.forEach { message ->
        val found = orderedTimes.binarySearch { it.compareTo(message.createdAt) }
        val earlierCount = if (found >= 0) found else -(found + 1)
        keys[message.id.toString()] = earlierCount * 2L - 1
    }
    return messages.sortedWith(
        compareBy({ keys[it.id.toString()] ?: Long.MAX_VALUE }, { it.createdAt }, { it.id.toString() }),
    )
}

private fun restoreSelection(tree: ConversationTree, previous: ConversationTree?): ConversationTree {
    if (previous == null) return tree.selectedUserVariant?.id?.let(tree::selectMessageVersion) ?: tree
    val previousStandalone = previous.standaloneAssistantNodes.associateBy { it.groupId }
    val standalone = tree.standaloneAssistantNodes.map { node -> node.restoreSelection(previousStandalone[node.groupId]) }
    if (previous.userNodes.isEmpty() && previousStandalone.isEmpty()) return tree
    val previousUserGroup = previous.selectedUserNode?.groupId
    // 新追加了一轮用户消息时,把选中层切到最新一轮,保证 retry/续聊都指向新消息;
    // 同一提问组内切换版本时仍保留之前的选中索引。
    val selectedUserIndex =
        tree.userNodes.indexOfFirst { it.groupId == previousUserGroup }.takeIf { it >= 0 } ?: tree.selectedUserIndex
    val previousUsers = previous.userNodes.associateBy { it.groupId }
    val restoredNodes = tree.userNodes.map { user ->
        val prevUser = previousUsers[user.groupId]
        val selectedId = prevUser?.currentVariant?.message?.id
        val userSelect = user.variants.indexOfFirst { it.message.id == selectedId }.takeIf { it >= 0 }
            ?: prevUser?.selectIndex?.coerceIn(0, user.variants.lastIndex.coerceAtLeast(0))
            ?: user.selectIndex
        val previousVariants = prevUser?.variants.orEmpty().associateBy { it.message.id }
        val variants = user.variants.mapIndexed { index, variant ->
            // Older snapshots identify the selected question by its index alone.
            val previousVariant = previousVariants[variant.message.id]
                ?: prevUser?.currentVariant?.takeIf { it.message.createdAt == 0L && index == userSelect }
            val previousReplies = previousVariant?.assistantNodes.orEmpty().associateBy { it.groupId }
            variant.copy(
                assistantNodes = variant.assistantNodes.map { reply ->
                    // A loaded older page can reunite an independently displayed reply with its question.
                    reply.restoreSelection(previousReplies[reply.groupId] ?: previousStandalone[reply.groupId])
                },
            )
        }
        user.copy(selectIndex = userSelect, variants = variants)
    }
    val restored = tree.copy(userNodes = restoredNodes, selectedUserIndex = selectedUserIndex, standaloneAssistantNodes = standalone)
    val latestId = restored.lastDisplayedQuestion?.id ?: return restored
    val addedOnPath = previous.userNodes.none { user -> user.variants.any { it.message.id == latestId } }
    return if (addedOnPath) {
        restored.copy(
            selectedUserIndex = restored.userNodes.indexOfFirst { it.currentVariant?.message?.id == latestId },
        )
    } else {
        restored
    }
}

private fun ConversationTree.AssistantNode.restoreSelection(prior: ConversationTree.AssistantNode?): ConversationTree.AssistantNode {
    if (prior == null) return this
    val replyId = prior.currentVariant?.id
    val selection = variants.indexOfFirst { it.id == replyId }.takeIf { it >= 0 }
        ?: prior.selectIndex.coerceIn(0, variants.lastIndex.coerceAtLeast(0))
    return copy(selectIndex = selection)
}
