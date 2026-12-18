package io.zer0.muse.data.review

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 真实入口与关键边界的静态契约：
 * 菜单 → 显式选另一位助手 → 预览（跨供应商确认默认关闭）→ 确认后才提交只读无工具请求 → 原会话消息下展示。
 */
class MessageReviewWiringTest {

    private val appMain = File("src/main")
    private val javaRoot = File(appMain, "java/io/zer0/muse")

    @Test
    fun messageMenuExposesReviewEntryOnlyForDeliveredAssistantMessages() {
        val bubble = File(javaRoot, "ui/chat/MessageBubble.kt").readText()
        val screen = File(javaRoot, "ui/chat/ChatScreen.kt").readText()

        assertTrue(bubble.contains("onRequestMessageReview: (() -> Unit)? = null"))
        assertTrue(bubble.contains("R.string.message_review_action"))
        assertTrue(bubble.contains("msg.toolCallInfo == null"))
        assertTrue(bubble.contains("MuseIcons.shield"))

        assertTrue(screen.contains("pendingMessageReview = ChatMessageHandoffSelection("))
        assertTrue(screen.contains("onRequestMessageReview = onRequestMessageReview"))
        assertTrue(screen.contains("msg.role == MessageRole.ASSISTANT"))
        assertTrue(screen.contains("resolveChatMessageHandoffSource("))
        assertTrue(screen.contains("MessageReviewResultCard("))
        val cardIndex = screen.indexOf("messageReviewCurrent[msg.id.toString()]?.let")
        assertTrue(cardIndex > 0)
        assertTrue(screen.indexOf("MessageBubble(") < cardIndex)
    }

    @Test
    fun reviewerMustBeOtherAssistantAndCrossProviderRequiresExplicitConfirm() {
        val screen = File(javaRoot, "ui/chat/ChatScreen.kt").readText()
        val ui = File(javaRoot, "ui/chat/MessageReviewUi.kt").readText()
        val coordinator = File(javaRoot, "ui/chat/MessageReviewCoordinator.kt").readText()
        val routing = File(javaRoot, "data/review/MessageReviewRouting.kt").readText()

        assertTrue(screen.contains("ChatAssistantPicker("))
        assertTrue(screen.contains("state.assistants.filter { it.enabled && it.id != source.sourceAssistantId }"))
        assertTrue(screen.contains("messageReviewCoordinator.prepare(source, assistant.id)"))
        assertTrue(screen.contains("MessageReviewPreviewDialog("))

        val onConfirmIndex = screen.indexOf("onConfirm = { crossAcknowledged ->")
        val submitIndex = screen.indexOf("messageReviewCoordinator.submit(")
        assertTrue(onConfirmIndex > 0)
        assertTrue(submitIndex > onConfirmIndex)

        assertTrue(ui.contains("var crossAcknowledged by remember("))
        assertTrue(ui.contains("mutableStateOf(false)"))
        assertTrue(ui.contains("confirmEnabled = !submitting && (!draft.scope.crossProvider || crossAcknowledged)"))
        assertTrue(ui.contains("if (draft.scope.crossProvider)"))
        assertTrue(ui.contains("MuseCheckbox("))
        assertTrue(ui.contains("R.string.message_review_readonly"))
        assertTrue(ui.contains("R.string.message_review_scope_cross"))

        assertTrue(coordinator.contains("MessageReviewProblem.SELF_REVIEW"))
        assertTrue(coordinator.contains("MessageReviewProblem.CROSS_PROVIDER_UNCONFIRMED"))
        assertTrue(coordinator.contains("draft.scope.crossProvider && !crossProviderAcknowledged"))
        assertTrue(routing.contains("if (provider.isToolPkgProvider) return null"))
    }

    @Test
    fun coordinatorValidatesSpaceSourceDigestAndUsesReadOnlyNoToolsRequest() {
        val coordinator = File(javaRoot, "ui/chat/MessageReviewCoordinator.kt").readText()
        val prepareIndex = coordinator.indexOf("suspend fun prepare(")
        val submitIndex = coordinator.indexOf("suspend fun submit(")
        val completeIndex = coordinator.indexOf("chatService.completeText(")

        assertTrue(prepareIndex > 0)
        assertTrue(submitIndex > prepareIndex)
        assertTrue(completeIndex > submitIndex)

        // prepare 阶段不得发出模型请求。
        assertTrue(coordinator.substring(prepareIndex, submitIndex).contains("loadSubject(source)"))
        assertFalse(coordinator.substring(prepareIndex, submitIndex).contains("chatService.completeText"))

        assertEquals(1, Regex("chatService\\.completeText\\(").findAll(coordinator).count())
        assertTrue(coordinator.contains("tools = null"))
        assertTrue(coordinator.contains("toolChoice = null"))
        assertTrue(coordinator.contains("nativeWebSearch = false"))
        assertTrue(coordinator.contains("singleAttempt = true"))
        assertFalse(coordinator.contains("streamChat("))

        assertTrue(coordinator.contains("settings.currentSpaceIdFlow.first() != draft.spaceId"))
        assertTrue(coordinator.contains("settings.currentSpaceIdFlow.first() != spaceBefore"))
        assertTrue(coordinator.contains("freshHandoff.digest != draft.handoff.digest"))
        assertTrue(coordinator.contains("fresh.source.sourceVersion != draft.source.sourceVersion"))
        assertTrue(coordinator.contains("ProcessWriteGate.generation != draft.generation"))
        assertTrue(coordinator.contains("MESSAGE_REVIEW_ERROR_SOURCE_CHANGED"))
        assertTrue(coordinator.contains("MESSAGE_REVIEW_ERROR_SPACE_CHANGED"))
        assertTrue(coordinator.indexOf("freshHandoff.digest != draft.handoff.digest") < completeIndex)
        assertTrue(coordinator.contains("MessageReviewPrompt.SYSTEM_PROMPT"))
        assertTrue(coordinator.contains("MessageReviewPrompt.userPrompt(freshHandoff)"))
    }

    @Test
    fun selfReportIsNeverEvidenceAndPromptCarriesProvenance() {
        val handoff = File(javaRoot, "data/review/MessageReviewHandoff.kt").readText()
        val models = File(javaRoot, "data/review/MessageReviewModels.kt").readText()

        assertTrue(handoff.contains("助手自述永远不算验证证据"))
        assertTrue(handoff.contains("仅助手自述，无工具结果或明确退出码佐证"))
        assertTrue(handoff.contains("ReviewVerification.UNVERIFIED"))
        assertTrue(handoff.contains("只有带明确退出码的命令才算验证证据"))
        assertTrue(handoff.contains("退出码 0 为验证通过，非 0 为验证失败；没有明确退出码的命令为未验证"))
        assertTrue(models.contains("val passedCommands: Int"))
        assertTrue(models.contains("val failedCommands: Int"))
        assertTrue(models.contains("val unverifiedCommands: Int"))
        assertTrue(models.contains("data class ReviewSourceRef("))
        assertTrue(handoff.contains("parentMessageId"))
    }

    @Test
    fun independentReviewStringsCoverChineseAndEnglish() {
        val zhFile = File(appMain, "res/values/strings_chat.xml")
        val enFile = File(appMain, "res/values-en/strings_chat.xml")
        assertTrue(zhFile.exists())
        assertTrue(enFile.exists())
        val keyPattern = Regex("""<string name="(message_review_[a-z0-9_]+)">""")
        val zhKeys = keyPattern.findAll(zhFile.readText()).map { it.groupValues[1] }.toSet()
        val enKeys = keyPattern.findAll(enFile.readText()).map { it.groupValues[1] }.toSet()
        assertTrue(zhKeys.size > 30)
        assertEquals(zhKeys, enKeys)

        val sources = listOf(
            "ui/chat/MessageBubble.kt",
            "ui/chat/ChatScreen.kt",
            "ui/chat/MessageReviewUi.kt",
        ).joinToString("\n") { File(javaRoot, it).readText() }
        val referenced = Regex("""R\.string\.(message_review_[a-z0-9_]+)""")
            .findAll(sources)
            .map { it.groupValues[1] }
            .toSet()
        assertTrue(referenced.isNotEmpty())
        assertTrue(referenced.all { it in zhKeys })
        assertTrue(referenced.all { it in enKeys })
        val zhContent = zhFile.readText()
        val enContent = enFile.readText()
        assertTrue(zhContent.contains("请另一位复核"))
        assertTrue(enContent.contains("Ask another assistant to review"))
        assertTrue(zhContent.contains("跨供应商发送"))
        assertTrue(enContent.contains("Cross-provider send"))
    }

    @Test
    fun reviewPiecesAreNewFilesWithoutKoinOrNavigationWiring() {
        val reviewDir = File(javaRoot, "data/review")
        val files = reviewDir.listFiles()?.map { it.name }?.toSet().orEmpty()
        assertTrue(files.containsAll(listOf("MessageReviewModels.kt", "MessageReviewHandoff.kt", "MessageReviewRouting.kt", "MessageReviewStore.kt")))
        val uiDir = File(javaRoot, "ui/chat")
        assertTrue(File(uiDir, "MessageReviewCoordinator.kt").exists())
        assertTrue(File(uiDir, "MessageReviewUi.kt").exists())
        // 无新增 Koin 注册或导航目的地：复核仍在原会话内完成。
        val koin = File(appMain, "java/io/zer0/muse/AppKoinModule.kt").readText()
        assertFalse(koin.contains("MessageReview"))
        val destinations = File(appMain, "java/io/zer0/muse/ui/navigation").walkTopDown()
            .filter { it.isFile && it.extension == "kt" }
            .joinToString("\n") { it.readText() }
        assertFalse(destinations.contains("MessageReview"))
    }
}
