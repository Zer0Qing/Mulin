package io.zer0.muse.tools

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.text.Normalizer

/** Only host-owned task input can tighten the policy. No model argument can opt out. */
internal object TaskActionPolicy {
    const val RESTRICTED = "[未派发] 无法核实费用、赠额或服务条件。请在原服务核对，本次不会自动提交或发码。"
    const val UNVERIFIED = "[结果未知] 尚未核实上次操作。请在原服务核对，确认前不会重复提交。"
    const val ALREADY_SENT = "[未派发] 本任务已派发过这项操作。请核对原回执，不要重复提交。"
    const val STALE = "[未派发] 需要针对当前目标和参数重新确认。"

    private val constraint = Regex(
        """(?:只|仅|限|用|靠|优先|僅).{0,12}(?:赠额|赠金|赠送|贈額|贈金|贈送|送的|免费|免費|试用金|代金|抵扣|体验金|优惠券|福利金|活动金)|""" +
            """(?:(?:预算|預算|费用|費用|支出|成本|花费|自付)(?:为|為|是|只有|上限为|最多|不超过|等于|=)?[¥￥]?(?:零|0(?!\d))|零预算|零預算|0预算|零开销|零付费)|""" +
            """(?:赠额|赠金|赠送额度|贈額|贈金|赠款|赠品余额|免费额度|零支出|零自付|零费用|零成本|零消费|(?<![0-9])0元|不付钱|不要钱|不用钱|不充钱|不花钱|不綁卡|不儲值|不續費|0费用|免绑卡|免充值)|""" +
            """(?:不|别|禁|严禁|無須|无须|无需|避免|勿|杜绝|拒绝|防止|切勿).{0,12}(?:花钱|花一|花费|付款|付费|支付|自付|实付|出钱|扣款|扣费|扣钱|费用|費用|开销|充值|充钱|绑(?:定)?(?:任何|我的|新)?(?:卡|支付|借记卡|储蓄卡)|綁(?:定)?卡|续费|续订|续约|消费|掏钱|转付费|收费|垫付|垫钱|开通订阅|信用卡|银行卡)|""" +
            """(?:取消|关掉|关闭|禁用|关停).{0,6}(?:续费|续订|订阅)|""" +
            """(?:验证码|驗證碼|發碼|发码|重发短信|短信重发|短信码|安全码|校验码|动态码|短信验证|接码|动态口令|一次性密码|开通试用|申请号码|注册账号|开户)|""" +
            """(?:only|just|use).{0,18}(?:free|gift|promo|bonus|trial|credit)|(?:credit|free|gift|trial)s?only|""" +
            """(?:no|never|don['’]?t|donot|without|zero|avoid).{0,16}(?:pay|charge|spend|card|topup|renew|cost|deposit|billing|subscription)|""" +
            """(?:verificationcode|resendcode|onetimepassword|sendotp|resendotp|smscode)""",
    )
    private val unresolved = Regex(
        """(?:\bHTTP(?:/\S+)?\s+429\b|\b429\s+Too Many Requests|outcome unknown|\bunknown\b|unverified|结果未知|待核实|尚未确认|未确认|状态不明)""",
        RegexOption.IGNORE_CASE,
    )

    fun received(result: String): Boolean {
        if (result.isBlank() || !ToolResultJudge.isSuccess(result) || unresolved.containsMatchIn(result)) return false
        val payload = result.trimStart()
        if (!payload.startsWith("{") && !payload.startsWith("[")) return true
        val receipt = runCatching { Json.parseToJsonElement(payload) }.getOrNull() ?: return false
        return conclusive(receipt)
    }

    private fun conclusive(value: JsonElement): Boolean = when (value) {
        is JsonArray -> value.isNotEmpty() && value.all(::conclusive)
        is JsonObject -> value.isNotEmpty() && value.all { (key, field) ->
            val state = (field as? JsonPrimitive)?.content?.trim()?.lowercase()
            when (key.lowercase()) {
                "status", "outcome" -> state in setOf("ok", "success", "succeeded", "complete", "completed", "done", "confirmed", "200")
                "ok", "success" -> state == "true"
                "error", "iserror", "outcomeunknown" -> state == "false" || state == "null"
                else -> conclusive(field)
            }
        }
        is JsonPrimitive -> true
    }

    private val followUp = Regex(
        """(?:请|帮我|那就|好|好的)?(?:继续|接着|重试|再试|再来|重新提交|进度|好了|已验证|已登录|继续办理|继续刚才|""" +
            """进度如何|进度怎么样了|确认完成|continue|resume|retry|again|proceed|done)(?:下去|吧|一下|执行|任务|刚才的|上次的|申请|提交|操作|一次|生成)*""",
    )
    private val separators = Regex("""[\s\p{Z}\p{Cf}。！!，,、？?._:：-]+""")
    private val unsupportedChallenge = Regex(
        """(?:send|resend|request|issue|retry|trigger)(?:sms|email)?(?:verificationcode|verifycode|otp|smscode|passcode)|重发验证码|发送验证码|发码""",
    )
    private val localReads = setOf("current_status", "tool_status", "find_tools")
    private val external = setOf(
        "call_connector", "browser_click", "browser_type", "send_sms", "send_email", "send_message",
        "make_phone_call", "share_text", "execute_shell", "execute_python_script", "execute_node_script",
        "automation_workflow", "ui_agent", "screen_tap", "screen_tap_text", "virtual_screen_input",
        "device_shell", "terminal_exec", "termux_exec", "execute_javascript",
    )

    private fun normalize(source: String) =
        Normalizer.normalize(source, Normalizer.Form.NFKC).lowercase().replace(separators, "")

    fun hardLimit(source: String): Boolean = constraint.containsMatchIn(normalize(source))

    fun followUpOnly(source: String): Boolean = followUp.matches(normalize(source))

    fun restricted(source: String): Boolean = hardLimit(source) || followUpOnly(source)

    fun challengeRequest(name: String, arguments: String): Boolean =
        unsupportedChallenge.containsMatchIn((name + arguments).lowercase().replace(separators, ""))

    fun notice(result: String): String? = when (result) {
        RESTRICTED, STALE, ALREADY_SENT, UNVERIFIED -> result
        else -> null
    }

    fun allowedWhileRestricted(name: String, snapshot: ToolRouteSnapshot?): Boolean {
        val definition = snapshot?.registrations?.get(name)?.definition ?: return false
        return name in localReads && snapshot.routeFor(name) == ToolRouteSnapshot.Route.Local &&
            definition.category == "built-in" && definition.mcpOrigin == null && definition.riskLevel == ToolRiskLevel.SAFE
    }

    fun requiresApproval(name: String): Boolean =
        name in external || name.startsWith("mcp_") && "__" in name ||
            name.startsWith("send_") && name != "send_voice" || name.startsWith("submit_")
}
