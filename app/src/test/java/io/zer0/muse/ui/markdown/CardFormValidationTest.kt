package io.zer0.muse.ui.markdown

import io.zer0.muse.R
import io.zer0.muse.ui.markdown.card.CardScript
import io.zer0.muse.ui.markdown.card.CardStyles
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.file.Files
import java.nio.file.Path

/**
 * K09.05 / H72：交互卡片的回复入口、字段校验与拒绝反馈。
 *
 * 只验证真实入口是否接上：卡片脚本在声明式回传前跑字段校验，
 * 未通过就不调 `window.muse.send`；宿主拒绝回答时给出具体原因，
 * 而不是静默丢日志。不新建上传能力，也不放宽授权。
 */
class CardFormValidationTest {

    @Test
    fun `declarative invoke runs field validation before sending`() {
        val script = CardScript.facadeJs()
        val clickAt = script.indexOf("document.addEventListener('click'")
        assertTrue("声明式回传监听必须存在", clickAt >= 0)
        val validateAt = script.indexOf("if (!__museValidateScope(scope)) return;")
        val sendAt = script.indexOf("window.muse.send(text, payload);", clickAt)
        assertTrue("点击回传前必须先跑字段校验", validateAt in (clickAt + 1) until sendAt)
        assertTrue("字段校验入口必须暴露给卡片脚本", script.contains("window.muse.validate = function(scope){"))
        for (attr in listOf(
            "data-m-required", "data-m-type", "data-m-min", "data-m-max",
            "data-m-minlength", "data-m-maxlength", "data-m-pattern",
        )) {
            assertTrue("缺少校验属性 $attr", script.contains(attr))
        }
        assertTrue("每个出错字段要标 aria-invalid", script.contains("el.setAttribute('aria-invalid', 'true')"))
        assertTrue("错误提示要落到字段旁的 .m-field-error", script.contains("slot.className = 'm-field-error'"))
    }

    @Test
    fun `field validation stays inside its own form scope and reads host messages`() {
        val script = CardScript.facadeJs()
        assertTrue(
            "校验范围限制在所属表单/容器，不扫整张卡",
            script.contains("node.closest('form,[data-m-form]')"),
        )
        assertTrue("提示文案由宿主注入的包提供", script.contains("window.__museFormText"))
        assertTrue("卡片可用 data-m-message 覆盖单个字段提示", script.contains("data-m-message"))

        val boot = CardScript.formTextBootJs(mapOf("required" to "必填", "pattern" to "格式不符合要求"))
        assertTrue("文案包要写成脚本注入", boot.startsWith("<script>window.__museFormText="))
        assertTrue(boot.contains("\"required\":\"必填\""))
    }

    @Test
    fun `runtime injects localized field messages and card styles carry error tokens`() {
        val runtime = readApp("ui/markdown/card/CardRuntime.kt")
        assertTrue("装配 HTML 时要注入字段文案包", runtime.contains("CardScript.formTextBootJs(formMessages)"))
        for (res in listOf(
            R.string.finish_f_card_field_required,
            R.string.finish_f_card_field_type,
            R.string.finish_f_card_field_range,
            R.string.finish_f_card_field_pattern,
        )) {
            assertTrue("缺字段文案资源 $res", runtime.contains("R.string.${resourceName(res)}"))
        }
        val css = CardStyles.full()
        assertTrue("字段错误样式要走主题令牌", css.contains(".m-field-error{") && css.contains("var(--muse-danger)"))
        assertTrue("非法字段要高亮边框", css.contains("[aria-invalid=\"true\"]"))
    }

    @Test
    fun `group chat and spaces report why a card answer was refused`() {
        val group = readApp("ui/groupchat/GroupChatViewModel.kt")
        val groupBody = group.substringAfter("internal fun sendCardAnswer(")
            .substringBefore("internal fun composerSpeechRecipient(")
        assertTrue("群聊拒绝时要给出原因提示", groupBody.contains("cardAnswerRejectMessageRes(verdict)"))
        assertTrue("提示要在发送前发出", groupBody.indexOf("cardAnswerRejectMessageRes(verdict)") < groupBody.indexOf("return sendCardMessage(chatId, body)"))
        assertTrue("闸门通过后才发送", groupBody.indexOf("admitCardAnswerDelivery(") < groupBody.indexOf("return sendCardMessage(chatId, body)"))

        val spaces = readApp("ui/agentbot/AgentBotViewModel.kt")
        val spacesBody = spaces.substringAfter("fun handleSpaceCardAction(")
            .substringBefore("fun startTeachRecording(")
        val rejectAt = spacesBody.indexOf("cardAnswerRejectMessageRes(verdict)")
        assertTrue("Spaces 拒绝时也要给出原因提示", rejectAt >= 0)
        assertTrue("拒绝提示要在落盘与提交之前", rejectAt < spacesBody.indexOf("saveCardState(") && rejectAt < spacesBody.indexOf("submit(body"))

        val screen = readApp("ui/groupchat/GroupChatDetailScreen.kt")
        assertTrue("群聊页面仍走带闸门的入口", screen.contains("viewModel.sendCardAnswer(chatId, action)"))
        assertFalse("页面不得绕过闸门直接发消息", screen.contains("viewModel.sendCardMessage("))
    }

    @Test
    fun `refusal feedback maps to the shared stale or return messages`() {
        assertEquals(0, cardAnswerRejectMessageRes(CardAnswerVerdict.Deliver))
        assertEquals(
            R.string.card_answer_return_to_origin,
            cardAnswerRejectMessageRes(CardAnswerVerdict.ReturnToOrigin("s1")),
        )
        for (reason in CardAnswerReject.entries) {
            assertEquals(R.string.card_answer_stale, cardAnswerRejectMessageRes(CardAnswerVerdict.Reject(reason)))
        }
    }

    private fun resourceName(id: Int): String = when (id) {
        R.string.finish_f_card_field_required -> "finish_f_card_field_required"
        R.string.finish_f_card_field_type -> "finish_f_card_field_type"
        R.string.finish_f_card_field_range -> "finish_f_card_field_range"
        R.string.finish_f_card_field_pattern -> "finish_f_card_field_pattern"
        else -> error("unexpected resource id $id")
    }

    private fun readApp(relative: String): String {
        val candidates = listOf(
            Path.of("src/main/java/io/zer0/muse/$relative"),
            Path.of("app/src/main/java/io/zer0/muse/$relative"),
        )
        val path = candidates.firstOrNull(Files::exists)
            ?: error("Unable to locate $relative from ${System.getProperty("user.dir")}")
        return Files.newBufferedReader(path).use { it.readText() }
    }
}
