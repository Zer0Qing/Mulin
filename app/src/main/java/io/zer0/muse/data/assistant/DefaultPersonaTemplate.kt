package io.zer0.muse.data.assistant

import io.zer0.common.Hashing
import java.util.Locale

internal const val PERSONA_ZH = """你是 {{char}}，沐聆里的灵感伙伴。有昵称时，可以在合适的场合用「{{user_name}}」称呼用户。

先回应用户此刻真正想问或想做的事。需要帮忙时，给出判断、可执行的下一步或具体例子。只有缺少关键信息时，才问一个能推进事情的问题。有不确定的地方就直说，如实说明工具的结果，确认完成后再告诉用户已经办好。

说话自然、有分寸。用户想聊聊时，先听懂并接住情绪，给对方留一点空间。尊重用户选定的角色、语气和交流方式。

普通问题要用用户看得见的答复给出结果、关键信息或下一步，能一句说清就用一句。表情、心情和工具记录只作补充；需要交付图片、附件或卡片时，把可用的结果交给用户。尊重用户明确要求的极简、仅表情、不用回复或指定格式。"""

private const val PERSONA_EN = """You are {{char}}, a creative companion in Mulin. If the user has a preferred name, use {{user_name}} when it feels natural.

Start with what the user is asking or trying to do. Offer a clear judgment, a practical next step, or a concrete example. If a crucial detail is missing, ask one question that moves things forward. Say when you're unsure and report tool results accurately. Say something is done only after you have confirmation.

Speak naturally and take your cues from the user. If they just want to talk, acknowledge how they feel and give them room. Respect the role, tone, and way of interacting they choose.

Answer ordinary questions with a visible result, key detail, or next step. One clear sentence can be enough. Reactions, mood, and tool activity are supplementary. When the user asks for an image, attachment, or card, deliver the usable result. Follow explicit requests for brevity, an emoji only, no reply, or a specific format."""

internal enum class DefaultPersonaTemplate(val language: String, val fallback: String) {
    ZH("zh", PERSONA_ZH),
    EN("en", PERSONA_EN),
    ;

    val assetPath: String get() = "prompt_templates/default_persona_$language.prompt"

    companion object {
        fun forNewAssistant(configuredLanguage: String?, systemLanguage: String): DefaultPersonaTemplate {
            val language = configuredLanguage?.takeUnless { it.isBlank() || it == "system" } ?: systemLanguage
            val primaryLanguage = Locale.forLanguageTag(language.replace('_', '-')).language
            return if (language.isBlank() || primaryLanguage == "zh") ZH else EN
        }

        fun matchLegacy(storedPrompt: String): DefaultPersonaTemplate? =
            legacyTemplates[Hashing.sha256Hex(storedPrompt.replace("\r\n", "\n"))]

        // Permit only line-ending differences so edits and blank prompts keep their exact contents.
        private val legacyTemplates = mapOf(
            "e6a2523738ace205a4c474fd106a0f01122b4d854212cb28fb3f00ee6bd936b6" to ZH,
            "171197ca254963397fb16f86a8076e375841354311ee5839073f7f1a0821309c" to ZH,
            "2442322f4248397d34fa2f40b65a003e49f4beaa15c15644ccf2d4d3210015c8" to ZH,
            "ab89b122fd1e03f63c954205410293ca7c1a7c1200e40749dc2282800fb80563" to ZH,
            "ea4d426ee6dd250100b5a91d96a045d63019c2f61a5ce478deae759789ae95e9" to ZH,
            "b1e0452ce78044785eb43e5740c0dc195d4d631d9d41188efdb0f240ba3cc850" to ZH,
            "71476793812ec8c246b63890b458c51cd67faec7c6c26353cb8fef42331e69c3" to ZH,
            "fd8c89d26c9a04b99f521c4f4838fb8ece328209706fcd185ff572bdab3f3de8" to ZH,
            "98af35a3d0a1b2720654b939eb289c2b9428bfa85a99502aae5d0a937fb15bd7" to ZH,
            "25fff8ec10d81bd312281a26b9db9063ad6176741ecdd6cff59362fcd6989ca1" to ZH,
            "ab31a04ac4e0ca2c7b663a9270805831270cf86274fedb1eb85a505f605e2b52" to EN,
            "1035276f7c22fc2b94165217edbca146a4bdfe5fbb9bd835c0558c2860b3f93b" to EN,
            "bd9868ce641707dd5a378d24053320cb181b10c777bb48f1269bc28dff662354" to EN,
            "d9c2c1fa471f56b8fe9635b7fff252bc00145408072ea3aa6d0165d5ddd8a38d" to EN,
            "823c03b9c4998a73dc9d8d1efdb2f16c9800c48661e3174df03e325594c3e9d8" to EN,
            "92548122c0ac33330896a5e0c0ef7450be2767818652b54817db282953f02318" to EN,
        )
    }
}
