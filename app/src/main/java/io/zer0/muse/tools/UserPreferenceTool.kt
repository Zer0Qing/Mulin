package io.zer0.muse.tools

import io.zer0.muse.data.PreferenceEditResult
import io.zer0.muse.data.PreferenceStore
import kotlinx.coroutines.flow.first

/**
 * 用户偏好工具 —— 把「以后别…」变成硬约束。
 *
 * ## 为什么需要它
 *
 * 助手自审第 20 条：「用户偏好学习：比如你习惯我别用空泛鼓励、别列三点总结，
 * 这些能沉淀成硬约束而不是靠我临场判断。」
 *
 * 现状：用户说「以后别用鼓励的话」，模型这一轮记住了，下一轮就忘 ——
 * 因为没有任何地方把这句话存下来。这个工具补的就是这一步。
 *
 * ## 何时调用（写进 description，让模型自己判断）
 *
 * 只在用户**明确表达长期要求**时调用：「以后都…」「别再…」「我不喜欢…」。
 * 一次性的要求（「这次简短点」）不该存 —— 存了会污染后续所有对话。
 */
object UserPreferenceTool {

    const val TOOL_NAME = "remember_preference"

    fun toolDef() = ToolRegistry.ToolDef(
        name = TOOL_NAME,
        description = "Save a lasting user preference so it applies to all future conversations. " +
            "Call ONLY when the user states a durable rule about how you should behave " +
            "(e.g. \"stop using generic encouragement\", \"don't end with a 3-point summary\", " +
            "\"always answer in Chinese\"). " +
            "Do NOT call for one-off requests like \"be brief this time\" — those apply to this turn only.",
        parameters =
        mapOf(
            "rule" to "Required. The preference as an imperative sentence in the user's own language, " +
                "e.g. \"回答不要用空泛的鼓励\".",
            "source" to "Required. Quote the user's actual words in this turn, including the expression of lasting intent.",
            "replace_id" to "ID of the existing global preference only when the user clearly changes that lasting preference.",
            "expected_rule" to "Current text of the preference identified by replace_id.",
        ),
        required = setOf("rule", "source"),
        category = "built-in",
        riskLevel = ToolRiskLevel.NORMAL,
    )

    suspend fun execute(
        args: Map<String, String>,
        store: PreferenceStore,
        currentUserText: String?,
        isAuthorized: (() -> Boolean)?,
    ): String {
        val rule = args["rule"]?.trim().orEmpty()
        val source = args["source"]?.trim().orEmpty()
        if (isAuthorized?.invoke() != true) return "Error: Memory is paused for this turn."
        if (rule.isBlank() || rule.length > PreferenceStore.MAX_RULE_LENGTH) return "Error: Provide one short preference."
        if (!hasLastingPreference(
                currentUserText,
                source,
            )
        ) {
            return "Error: A lasting preference must be explicit in the current user message."
        }
        suspend fun verified(id: String? = null) = store.preferencesFlow.first().any {
            it.scope == null && (id == null || it.id == id) && it.rule == rule
        }
        val replaceId = args["replace_id"]?.trim().orEmpty()
        if (replaceId.isNotBlank()) {
            val expected = args["expected_rule"].orEmpty()
            return when (store.replace(replaceId, expected, rule, source, isAuthorized)) {
                PreferenceEditResult.UPDATED -> if (verified(replaceId)) {
                    "Updated the global reply preference."
                } else {
                    "Error: Preference update could not be verified."
                }
                PreferenceEditResult.UNCHANGED -> "The global reply preference is already current."
                PreferenceEditResult.DUPLICATE -> "That global reply preference already exists."
                PreferenceEditResult.STALE -> "The preference changed or is no longer available."
                PreferenceEditResult.INVALID -> "Error: Provide one short preference."
            }
        }
        return if (store.add(rule, source, isAuthorized) && verified()) {
            "Saved to global reply preferences."
        } else {
            "The preference already exists or memory is paused."
        }
    }

    internal fun hasLastingPreference(userText: String?, quote: String): Boolean =
        !userText.isNullOrBlank() && quote.isNotBlank() && userText.contains(quote) && lastingIntent.containsMatchIn(quote)

    private val lastingIntent = Regex(
        "以后|今后|往后|从现在起|一直|别再|每次|今後|これから|毎回|앞으로|항상|매번|впредь|всегда|" +
            "a partir de ahora|de ahora en adelante|siempre|a partir de agora|de agora em diante|sempre|" +
            "from now on|going forward|in future|always|every time|never again|stop using",
        RegexOption.IGNORE_CASE,
    )
}
