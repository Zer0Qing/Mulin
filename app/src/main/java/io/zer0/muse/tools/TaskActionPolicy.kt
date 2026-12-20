package io.zer0.muse.tools

import java.text.Normalizer

/** Only host-owned task input can tighten the policy. No model argument can opt out. */
internal object TaskActionPolicy {
    const val RESTRICTED = "[未派发] 无法核实费用、赠额或服务条件。请在原服务核对，本次不会自动提交或发码。"
    const val UNVERIFIED = "[结果未知] 尚未核实上次操作。请在原服务核对，确认前不会重复提交。"
    const val ALREADY_SENT = "[未派发] 本任务已派发过这项操作。请核对原回执，不要重复提交。"
    const val STALE = "[未派发] 需要针对当前目标和参数重新确认。"

    private val zeroCurrencyPrefix = """(?:[\u0024¥€£]|rmb|cny|usd|eur|gbp|人民币|人民幣|美元|欧元|歐元|英镑|英鎊)?"""
    private val zeroCurrencySuffix = """(?:元|圆|圓|块|塊|块钱|塊錢|rmb|cny|usd|eur|gbp|人民币|人民幣|美元|欧元|歐元|英镑|英鎊)?"""
    private val zeroToken = """(?:零(?!售|星|散|件|食|部件)|(?<![0-9])0+(?:\.0+)?(?![0-9]|\.[0-9]|e[+-]?[0-9]))"""
    private val budgetPrefix = """(?:本次|這次|这次|当前|當前|本轮|本輪|所有|一切|任何|全部|整体|整體|总|總|可用|最高|最大|最终|最終|后续|後續){0,4}"""
    private val budgetNoun = """(?:预算|預算|费用|費用|支出|成本|花费|花費|开销|開銷|自付|自費|付费|付費|实付|實付|消费|消費)"""
    private val budgetModifier = """(?:都|均|上限|限額|限额|额度|額度|总额|總額|封顶|封頂|必须|必需|必|务必|務必|一定|严格|嚴格|一律|只能|仅能|僅能|只可|应当|應當|应该|應該|應|应|需要|需|须|須|要|不得超过|不得超過|不能超过|不能超過|不可超过|不可超過|不超过|不超過|不能大于|不能大於|不得大于|不得大於|最多|至多|最高|控制在|控制为|控制為|限制在|限制为|限制為|限定为|限定為|限定在|设定为|設定為|设为|設為|设成|設成|锁定为|鎖定為|固定为|固定為|等于|等於|小于等于|小於等於|小于或等于|小於或等於|不高于|不高於|不大于|不大於|≤|<=|保持|维持|維持|为|為|是|=|:)"""
    private val zeroBudget = Regex(
        budgetPrefix + budgetNoun + "(?:" + budgetModifier + "){0,12}" +
            zeroCurrencyPrefix + zeroToken + zeroCurrencySuffix,
    )
    private val directZeroCost = Regex(
        """(?:零|(?<![0-9])0+(?:\.0+)?(?![0-9]|\.[0-9]|e[+-]?[0-9]))(?:预算|預算|费用|費用|成本|支出|自付|自費|开销|開銷|消费|消費|付费|付費|花费|花費|元(?:购|購|以内|以內|以下))""",
    )
    private val zeroBudgetEnglish = Regex(
        """(?:budget|cost|spending|spend|expense|fee|charge|payment)(?:limit|cap|total|max|maximum|ceiling)?(?:mustbe|shouldbe|hastobe|needstobe|is|be|equals|equalto|exactly|strictly|atmost|nomorethan|notmorethan|mustnotexceed|shouldnotexceed|nottoexceed|notexceed|limitedto|cappedat|setto|staysat|stay|to|only|just){0,8}[\u0024¥€£]?(?:zero|(?<![0-9])0+(?:\.0+)?(?![0-9]|\.[0-9]|e[+-]?[0-9]))(?:usd|eur|gbp|rmb|cny|dollars?|yuan)?""",
    )
    private val directZeroEnglish = Regex(
        """(?:zero|(?<![0-9])0+(?:\.0+)?(?![0-9]|\.[0-9]|e[+-]?[0-9]))(?:budget|cost|fee|charge|payment|spend)""",
    )
    private val zeroNegationBefore = Regex(
        """(?:不是|并非|並非|不为|不為|不能为|不能為|不得为|不得為|不需要|无需|無須|无须|不允许|不允許|不接受|禁止|严禁|嚴禁|杜绝|杜絕|拒绝|拒絕|避免|不要|不能要求|不得要求|别|別|勿|非|not|never|without|avoid|no|non)\z""",
    )
    private val budgetSeparators = Regex("""[\s\p{Z}\p{Cf}、_]+""")
    private val zeroRangeSuffix = Regex("""^(?:以上|及以上|起|起步|或更多|到|至|to)""")
    private val constraint = Regex(
        """(?:只用|只能|只可|只使用|仅用|僅用|仅能|僅能|仅限|僅限|仅使用|僅使用|仅可|僅可|优先用|优先使用|優先使用|依靠|靠).{0,12}(?:赠额|赠金|赠送|贈額|贈金|贈送|送的|免费|免費|试用金|代金|抵扣|体验金|优惠券|福利金|活动金)|""" +
            """(?:赠额|赠金|赠送额度|贈額|贈金|赠款|赠品余额|免费额度|不付钱|不要钱|不用钱|不充钱|不花钱|不綁卡|不儲值|不續費|免绑卡|免充值)|""" +
            """(?:不|别|禁|严禁|無須|无须|无需|避免|勿|杜绝|拒绝|防止|切勿).{0,12}(?:花钱|花一|花费|付款|付费|支付|自付|实付|出钱|扣款|扣费|扣钱|(?<!零)(?<!0)(?:费用|費用|开销|開銷)|充值|充钱|绑(?:定)?(?:任何|我的|新)?(?:卡|支付|借记卡|储蓄卡)|綁(?:定)?卡|续费|续订|续约|消费|掏钱|转付费|收费|垫付|垫钱|开通订阅|信用卡|银行卡)|""" +
            """(?:一分钱|一分錢)(?:都)?(?:不|别|別|勿).{0,4}(?:花|花费|花費|支付|付)|""" +
            """(?:取消|关掉|关闭|禁用|关停).{0,6}(?:续费|续订|订阅)|""" +
            """(?:验证码|驗證碼|發碼|发码|重发短信|短信重发|短信码|安全码|校验码|动态码|短信验证|接码|动态口令|一次性密码|开通试用|申请号码|注册账号|开户)|""" +
            """(?:only|just)(?:use|using|spend|spending|relyon).{0,16}(?:free(?:credits?|quota|allowance|balance)|gift(?:credits?|balance)|promo(?:credits?|allowance)|bonus(?:credits?|balance)|trial(?:credits?|allowance)|credits?)|""" +
            """(?:use|using).{0,16}(?:free|gift|promo|bonus|trial|credit)(?:only|exclusively)|(?:credit|free|gift|trial)s?only|""" +
            """(?:no|never|don['’]?t|donot|without|avoid).{0,16}(?:pay|charge|spend|card|topup|renew|cost|fee|expense|payment|deposit|billing|subscription)|""" +
            """(?:verificationcode|resendcode|onetimepassword|sendotp|resendotp|smscode)""",
    )

    fun received(
        result: String,
        outcome: ToolResultSemantics.Verdict? = null,
        providerReceiptRequired: Boolean = false,
    ): Boolean {
        if (outcome != null) return outcome == ToolResultSemantics.Verdict.CONFIRMED
        // Legacy in-process callers supply their own execution callback.
        val parsed = ToolResultSemantics.postExecution(result, structured = true)
        return parsed == ToolResultSemantics.Verdict.CONFIRMED ||
            !providerReceiptRequired && parsed == ToolResultSemantics.Verdict.IGNORED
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
    private val localEffects = setOf(
        "clipboard_write", "notify", "terminal_job_start", "terminal_job_kill",
    )

    private fun normalize(source: String) =
        Normalizer.normalize(source, Normalizer.Form.NFKC).lowercase().replace(separators, "")

    private fun hasUnnegatedZero(text: String, pattern: Regex): Boolean = pattern.findAll(text).any { match ->
        val before = text.substring(maxOf(0, match.range.first - 12), match.range.first)
        val after = text.substring(match.range.last + 1)
        !zeroNegationBefore.containsMatchIn(before) && !zeroRangeSuffix.containsMatchIn(after)
    }

    fun hardLimit(source: String): Boolean {
        val budgetText = Normalizer.normalize(source, Normalizer.Form.NFKC).lowercase().replace(budgetSeparators, "")
        return hasUnnegatedZero(budgetText, zeroBudget) ||
            hasUnnegatedZero(budgetText, zeroBudgetEnglish) ||
            hasUnnegatedZero(budgetText, directZeroCost) ||
            hasUnnegatedZero(budgetText, directZeroEnglish) ||
            constraint.containsMatchIn(normalize(source))
    }

    fun followUpOnly(source: String): Boolean = followUp.matches(normalize(source))

    fun restricted(source: String): Boolean = hardLimit(source) || followUpOnly(source)

    fun challengeRequest(name: String, arguments: String): Boolean =
        unsupportedChallenge.containsMatchIn((name + arguments).lowercase().replace(separators, ""))

    fun notice(
        result: String,
        toolName: String? = null,
        definition: ToolRegistry.ToolDef? = null,
    ): String? = when {
        result == RESTRICTED || result == STALE || result == ALREADY_SENT -> result
        result == UNVERIFIED || isUnknownOutcome(result, toolName, definition) -> UNVERIFIED
        else -> null
    }

    fun isUnknownOutcome(
        result: String?,
        toolName: String? = null,
        definition: ToolRegistry.ToolDef? = null,
    ): Boolean {
        if (result == null) return false
        val structured = toolName.isNullOrBlank() || requiresTrustedReceipt(toolName, definition)
        return ToolResultSemantics.explicitlyUnknown(result, structured)
    }

    fun allowedWhileRestricted(name: String, snapshot: ToolRouteSnapshot?): Boolean {
        val definition = snapshot?.registrations?.get(name)?.definition ?: return false
        return name in localReads && snapshot.routeFor(name) == ToolRouteSnapshot.Route.Local &&
            definition.category == "built-in" && definition.mcpOrigin == null && definition.riskLevel == ToolRiskLevel.SAFE
    }

    fun requiresApproval(name: String): Boolean =
        name in external || name.startsWith("mcp_") && "__" in name ||
            name.startsWith("send_") && name != "send_voice" || name.startsWith("submit_")

    fun requiresTrustedReceipt(name: String, definition: ToolRegistry.ToolDef? = null): Boolean =
        definition?.category == "mcp" || definition?.mcpOrigin != null ||
            name in localEffects || requiresApproval(name)
}
