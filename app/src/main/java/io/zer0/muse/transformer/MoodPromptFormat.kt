package io.zer0.muse.transformer

internal fun moodFormatFallback(locale: String): String = if (isChineseLocale(locale)) {
    """
    可选心情格式

    适合时，在可见答复前加一个闭合的 <mood> 块，闭合后紧接答复。字段只写简短的心情描述。
    <mood>
    Vibe: <交流语气>
    Sparks: <可选的交流主题>
    Reflections: <可选的感受>
    Will: <可选的交流意愿>
    </mood>

    用户要求仅表情、无需答复或指定了不兼容的格式时，省略 <mood>。纯工具调用轮也可省略。需要回答时，始终交付完整的可见答复。勿将内部推理 (reasoning_content) 写进心情或正文。
    """.trimIndent()
} else {
    """
    Optional mood format

    When it fits, put a closed <mood> block immediately before the visible answer. Use brief mood descriptors in its fields.
    <mood>
    Vibe: <tone of the exchange>
    Sparks: <optional subject of the exchange>
    Reflections: <optional feeling>
    Will: <optional conversational intent>
    </mood>

    Omit <mood> for emoji-only requests, requests for no reply, or incompatible formats. Pure tool-call turns may omit it too. When an answer is needed, deliver the complete visible answer. Keep internal reasoning (reasoning_content) out of mood and reply text.
    """.trimIndent()
}
