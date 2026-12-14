package io.zer0.muse.data.settings

internal object ChatTextColorSearchTerms {
    private val textColorKeywords = listOf(
        "聊天文字颜色", "聊天字体颜色", "正文颜色", "智能反色", "chat text color", "font color", "auto contrast",
        "文字色", "자동 대비", "цвет текста", "contraste automático",
    )

    val own = textColorKeywords + listOf("我的文字颜色", "my text color", "user text color")
    val assistant = textColorKeywords + listOf("助手文字颜色", "对方文字颜色", "assistant text color")
}
