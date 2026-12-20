package io.zer0.muse.ui

import io.zer0.ai.core.MessageRole
import io.zer0.ai.core.ToolCallInfo
import io.zer0.ai.core.UIMessage
import io.zer0.muse.ui.chat.SHOW_CARD_TOOL_NAME
import io.zer0.muse.ui.chat.buildChatReplyTraceIndex
import io.zer0.muse.ui.chat.inlineDeliverableMessageIds
import io.zer0.muse.ui.chat.isRenderableChatWindowMessage
import io.zer0.muse.ui.chat.isInlineDeliverableTool
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.file.Files
import java.nio.file.Path

/**
 * v2.6.8 卡片交互链路回归（源码级 wiring 断言）。
 *
 * 真机反馈的两件事其实是同一条断链的两端：
 *  1. 卡片被收进任务卡的步骤里，得展开执行计划才看得见；
 *  2. 打开的那张卡里所有控件都没反应，长按弹系统选字菜单。
 *
 * 根因一处是「任务卡路径把桥硬编码成 null」，一处是「javaScriptEnabled = bridge != null」——
 * 没有回传回调时 JS 整个关闭，事件绑定从不执行。这些测试锁住三件事：
 *  - 桥必须能到产物卡（任一路径都不许再把它置空）；
 *  - JS 不许再依赖桥；
 *  - show_card 属于交付物，不被任务卡吸收。
 *
 * 纯源码/纯函数断言，不需要跑 Compose 渲染。
 */
class CardInteractionWiringTest {

    // ── 1. 任务卡路径必须传桥 ────────────────────────────────────────────

    @Test
    fun `inline direct output forwards the card bridge instead of nulling it`() {
        val source = readUi("chat/MessageBubbleExtras.kt")
        val block = source.substringAfter("internal fun DirectToolOutputInline(")
            .substringBefore("@Composable\nprivate fun DirectToolOutput(")

        assertFalse(
            "DirectToolOutputInline 曾经硬编码 onCardAction = null，任务卡里的卡片因此永远无桥",
            block.contains("onCardAction = null"),
        )
        assertTrue("必须把调用方传进来的桥继续往下传", block.contains("onCardAction = onCardAction"))
        assertTrue("参数里必须有桥", block.contains("onCardAction: ((io.zer0.muse.ui.markdown.CardAction) -> Unit)? = null"))
    }

    @Test
    fun `chat screen passes one shared bridge into the task card path`() {
        val screen = readUi("ChatScreen.kt")
        val messageBubbleCall = screen.substringAfter("taskCard = taskCard,")
            .substringBefore("visionAssistProgress =")
        assertTrue(
            "任务卡必须拿到回传处理器，且复用 handleCardAction（不另造第二套）",
            messageBubbleCall.contains("onTaskCardCardAction = handleCardAction"),
        )
    }

    @Test
    fun `message bubble forwards its task card bridge down to the task card`() {
        val bubble = readUi("chat/MessageBubble.kt")
        val taskCardContent = bubble.substringAfter("val taskCardContent:")
            .substringBefore("val toolPayloadVisible")
        val taskCardCall = taskCardContent.substringAfter("io.zer0.muse.ui.taskcard.TaskCard(")
        assertTrue("任务卡必须收到 messageId 维度的回传处理器", taskCardCall.contains("onCardAction = cardAction"))
        assertTrue(taskCardContent.contains("val cardAction = remember(onTaskCardCardAction, onCardAction)"))
        assertTrue(
            "没传 messageId 维度的处理器时要回落到本条消息的处理器，不能静默无桥",
            bubble.contains("onTaskCardCardAction ?: onCardAction?.let"),
        )
    }

    // ── 2. 任务卡产物卡的 cardId 必须是消息 id，不是 toolCallId ──────────

    @Test
    fun `task card step output uses the message id as card identity`() {
        val source = readUi("taskcard/TaskCard.kt") + readUi("taskcard/TaskStepRow.kt")

        assertFalse(
            "toolCallId 与消息 id 是两个 id 空间：用它做 cardId 会让卡片读不到自己的数据、保存工件挂错消息",
            source.contains("cardId = step.toolCallId"),
        )
        val taskCardFn = source.substringAfter("fun TaskCard(")
            .substringBefore("/** 阶段徽章")
        assertTrue("步骤行必须拿到消息 id", taskCardFn.contains("cardId = data.id"))

        val stepRow = source.substringAfter("fun TaskStepRow(")
        assertTrue("步骤行的产物卡必须用传入的 cardId（消息 id）", stepRow.contains("cardId = cardId"))
    }

    // ── 3. javascriptEnabled 不许再依赖桥 ────────────────────────────────

    @Test
    fun `rich content card keeps javascript enabled regardless of the bridge`() {
        // v2.6.12：渲染已收敛到 markdown/card/CardRuntime，JS 开关与桥注入都在那里。
        // 负向断言对两个文件都跑：任一处重新绑上桥，都是同一个回归。
        val legacy = readUi("markdown/RichContentCard.kt").codeOnly()
        val runtime = readUi("markdown/card/CardRuntime.kt").codeOnly()
        for (source in listOf(legacy, runtime)) {
            assertFalse(
                "JS 依赖桥是「控件全死」的直接原因：无回传回调时事件绑定从不执行，" +
                    "长按还退化成 WebView 默认选字",
                source.contains("javaScriptEnabled = bridge != null"),
            )
            assertFalse(
                "高度首测也不该以桥为前提，否则无桥卡会被裁切",
                source.contains("onPageFinished = if (bridge != null)"),
            )
        }
        // 单一的渲染点是 CardRuntime：JS 无条件开启，桥仅在能回传时注入。
        assertTrue("卡片渲染要始终启用 JS", runtime.contains("javaScriptEnabled = true"))
        assertTrue(
            "桥仍然只在有回传时注入（安全边界不变）",
            runtime.contains("bridge?.let { webView.addJavascriptInterface"),
        )
    }

    // ── 4. show_card 是交付物，不被任务卡吸收 ────────────────────────────

    @Test
    fun `show card is classified as an inline deliverable`() {
        assertTrue(isInlineDeliverableTool(SHOW_CARD_TOOL_NAME))
        assertFalse(isInlineDeliverableTool("render_data"))
        assertFalse(isInlineDeliverableTool("generate_image"))
        assertFalse(isInlineDeliverableTool(null))
    }

    @Test
    fun `inline deliverable ids collect only show card tool messages`() {
        val owner = UIMessage(role = MessageRole.ASSISTANT, content = "")
        val card = toolMessage(owner, "show_card")
        val image = toolMessage(owner, "generate_image")
        val plain = UIMessage(role = MessageRole.ASSISTANT, content = "回复")

        val ids = inlineDeliverableMessageIds(listOf(owner, card, image, plain))

        assertEquals(setOf(card.id.toString()), ids)
    }

    @Test
    fun `chat screen keeps show card out of the task card dedupe set`() {
        val screen = readUi("ChatScreen.kt")
        val dedupe = screen.substringAfter("val cardRenderedByTaskCard = remember(")
            .substringBefore("val showReasoning")
        assertTrue(
            "交付物必须从「已由任务卡渲染」集合里摘出去，否则卡片会被隐藏，" +
                "用户只能展开执行计划才看得到",
            dedupe.contains("inlineDeliverableMessageIds(visibleMessages)"),
        )
        assertTrue(dedupe.contains("toolMessageIdsCoveredByTaskCards(visibleMessages, state.taskCards.keys) -"))
    }

    @Test
    fun `show card is never folded into a grouped tool run card`() {
        val screen = readUi("ChatScreen.kt").codeOnly()
        val window = screen.substringAfter("val traceReceipts =").substringBefore("val visibleMessages =")
        assertTrue(window.contains("buildChatReplyTraceIndexFromParents("))
        assertTrue(window.contains("receiptsByOwner = traceReceipts"))
        assertTrue(window.contains("pinnedReceiptIds = nonNullPlanMessageIds + multiBranchIds"))
        assertTrue(window.contains("traceIndex = traceIndex"))
        assertTrue(screen.contains("traceIndex.receiptsByOwner[msg.id.toString()]"))

        val owner = UIMessage(role = MessageRole.ASSISTANT, content = "")
        val tool = toolMessage(owner, "read_file")
        val shownCard = toolMessage(owner, SHOW_CARD_TOOL_NAME)
        val renderedData = toolMessage(owner, "render_data")
        val plan = toolMessage(owner, "read_file")
        val branch = toolMessage(owner, "read_file")
        val ownerId = owner.id.toString()
        val planId = plan.id.toString()
        val branchId = branch.id.toString()
        val grouped = buildChatReplyTraceIndex(
            listOf(owner, tool, shownCard, renderedData, plan, branch),
            includeOperations = true,
            includeReasoning = true,
            pinnedReceiptIds = setOf(planId, branchId),
        )

        assertEquals(mapOf(tool.id.toString() to ownerId), grouped.ownerByHiddenReceipt)
        assertTrue(tool in grouped.receiptsByOwner.getValue(ownerId))
        assertFalse(plan in grouped.receiptsByOwner.getValue(ownerId))
        assertFalse(branch in grouped.receiptsByOwner.getValue(ownerId))
        fun renderable(msg: UIMessage, baseVisible: Boolean) = isRenderableChatWindowMessage(
            message = msg,
            showToolCallDetails = true,
            showProcess = true,
            planMessageIds = setOf(planId),
            traceIndex = grouped,
            taskCardOwnerIds = emptySet(),
            hasMultipleBranches = msg.id == branch.id,
            baseRenderable = { baseVisible },
        )

        assertTrue("A process-only assistant row remains visible", renderable(owner, baseVisible = false))
        assertFalse("An ordinary grouped tool receipt has no duplicate row", renderable(tool, baseVisible = true))
        assertTrue("A show_card delivery remains directly reachable", renderable(shownCard, baseVisible = true))
        assertTrue("A render_data delivery remains directly reachable", renderable(renderedData, baseVisible = true))
        assertTrue(renderable(plan, baseVisible = false))
        assertTrue(renderable(branch, baseVisible = false))
    }

    @Test
    fun `task card renders only a reference line for a generated card`() {
        // v2.6.8 拆分：步骤行一族已搬到 TaskStepRow.kt（TaskCard.kt 超了函数数上限）。
        // 断言内容不变，只是指针跟着代码走。
        val source = readUi("taskcard/TaskStepRow.kt")
        val stepRow = source.substringAfter("fun TaskStepRow(")
        assertTrue(
            "任务卡里只留一行「已生成卡片」引用",
            source.contains("isInlineDeliverableTool(step.toolName)"),
        )
        assertTrue(
            "引用行文案走资源，不是硬编码中文",
            source.contains("stringResource(R.string.task_card_card_generated)"),
        )
        assertTrue("这个判断必须在步骤结果区里", stepRow.isNotEmpty())
    }

    @Test
    fun `generated card reference string exists in all shipped locales`() {
        val locales = listOf(
            "values",
            "values-en",
            "values-ja",
            "values-ko",
            "values-ru",
            "values-es",
            "values-pt-rBR",
        )
        locales.forEach { locale ->
            val dir = listOf(
                Path.of("app/src/main/res/$locale"),
                Path.of("src/main/res/$locale"),
            ).firstOrNull(Files::isDirectory)
                ?: error("missing resource dir for $locale")
            val text = dir.toFile().listFiles()
                ?.filter { it.isFile && it.name.startsWith("strings") && it.name.endsWith(".xml") }
                ?.sortedBy { it.name }
                ?.joinToString("\n") { it.readText() }
                ?: ""
            assertTrue(
                "$locale 缺 task_card_card_generated（七语言必须同步）",
                text.contains("name=\"task_card_card_generated\""),
            )
        }
    }

    // ── 辅助 ────────────────────────────────────────────────────────────

    private fun toolMessage(owner: UIMessage, toolName: String) = UIMessage(
        role = MessageRole.ASSISTANT,
        content = "",
        parentMessageId = owner.id.toString(),
        toolCallInfo = ToolCallInfo(
            toolName = toolName,
            arguments = """{"title":"t","code":"<div/>"}""",
            result = "ok",
            isSuccess = true,
        ),
    )

    private fun readUi(relative: String): String {
        val candidates = listOf(
            Path.of("src/main/java/io/zer0/muse/ui/$relative"),

            Path.of("src/main/java/io/zer0/muse/ui/chat/$relative"),

            Path.of("app/src/main/java/io/zer0/muse/ui/chat/$relative"),
            Path.of("app/src/main/java/io/zer0/muse/ui/$relative"),

            Path.of("src/main/java/io/zer0/muse/ui/chat/$relative"),

            Path.of("app/src/main/java/io/zer0/muse/ui/chat/$relative"),
        )
        val path = candidates.firstOrNull(Files::exists)
            ?: error("Unable to locate ui/$relative from ${System.getProperty("user.dir")}")
        return Files.newBufferedReader(path).use { it.readText() }
    }

    /** 丢掉 `//` 行注释，避免注释里提到旧实现时被误判为命中。 */
    private fun String.codeOnly(): String = lineSequence()
        .filterNot { it.trimStart().startsWith("//") }
        .joinToString("\n")
}
