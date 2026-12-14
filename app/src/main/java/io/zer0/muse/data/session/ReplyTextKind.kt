package io.zer0.muse.data.session

internal enum class ReplyTextKind { EMPTY, EMOJI, BODY }

// Keep the classification consistent across Android releases with different Unicode tables.
// These disjoint ranges are Unicode 17.0 Emoji_Presentation and Emoji minus Emoji_Presentation.
private const val EMOJI_PRESENTATION =
    """\x{231a}-\x{231b}\x{23e9}-\x{23ec}\x{23f0}\x{23f3}\x{25fd}-\x{25fe}\x{2614}-\x{2615}""" +
        """\x{2648}-\x{2653}\x{267f}\x{2693}\x{26a1}\x{26aa}-\x{26ab}\x{26bd}-\x{26be}""" +
        """\x{26c4}-\x{26c5}\x{26ce}\x{26d4}\x{26ea}\x{26f2}-\x{26f3}\x{26f5}\x{26fa}""" +
        """\x{26fd}\x{2705}\x{270a}-\x{270b}\x{2728}\x{274c}\x{274e}\x{2753}-\x{2755}""" +
        """\x{2757}\x{2795}-\x{2797}\x{27b0}\x{27bf}\x{2b1b}-\x{2b1c}\x{2b50}\x{2b55}""" +
        """\x{1f004}\x{1f0cf}\x{1f18e}\x{1f191}-\x{1f19a}\x{1f1e6}-\x{1f1ff}\x{1f201}""" +
        """\x{1f21a}\x{1f22f}\x{1f232}-\x{1f236}\x{1f238}-\x{1f23a}\x{1f250}-\x{1f251}""" +
        """\x{1f300}-\x{1f320}\x{1f32d}-\x{1f335}\x{1f337}-\x{1f37c}\x{1f37e}-\x{1f393}""" +
        """\x{1f3a0}-\x{1f3ca}\x{1f3cf}-\x{1f3d3}\x{1f3e0}-\x{1f3f0}\x{1f3f4}\x{1f3f8}-\x{1f43e}""" +
        """\x{1f440}\x{1f442}-\x{1f4fc}\x{1f4ff}-\x{1f53d}\x{1f54b}-\x{1f54e}\x{1f550}-\x{1f567}""" +
        """\x{1f57a}\x{1f595}-\x{1f596}\x{1f5a4}\x{1f5fb}-\x{1f64f}\x{1f680}-\x{1f6c5}""" +
        """\x{1f6cc}\x{1f6d0}-\x{1f6d2}\x{1f6d5}-\x{1f6d8}\x{1f6dc}-\x{1f6df}\x{1f6eb}-\x{1f6ec}""" +
        """\x{1f6f4}-\x{1f6fc}\x{1f7e0}-\x{1f7eb}\x{1f7f0}\x{1f90c}-\x{1f93a}\x{1f93c}-\x{1f945}""" +
        """\x{1f947}-\x{1f9ff}\x{1fa70}-\x{1fa7c}\x{1fa80}-\x{1fa8a}\x{1fa8e}-\x{1fac6}""" +
        """\x{1fac8}\x{1facd}-\x{1fadc}\x{1fadf}-\x{1faea}\x{1faef}-\x{1faf8}"""

private const val TEXT_PRESENTATION_EMOJI =
    """\x{a9}\x{ae}\x{203c}\x{2049}\x{2122}\x{2139}\x{2194}-\x{2199}""" +
        """\x{21a9}-\x{21aa}\x{2328}\x{23cf}\x{23ed}-\x{23ef}\x{23f1}-\x{23f2}\x{23f8}-\x{23fa}""" +
        """\x{24c2}\x{25aa}-\x{25ab}\x{25b6}\x{25c0}\x{25fb}-\x{25fc}\x{2600}-\x{2604}""" +
        """\x{260e}\x{2611}\x{2618}\x{261d}\x{2620}\x{2622}-\x{2623}\x{2626}\x{262a}\x{262e}-\x{262f}""" +
        """\x{2638}-\x{263a}\x{2640}\x{2642}\x{265f}-\x{2660}\x{2663}\x{2665}-\x{2666}""" +
        """\x{2668}\x{267b}\x{267e}\x{2692}\x{2694}-\x{2697}\x{2699}\x{269b}-\x{269c}""" +
        """\x{26a0}\x{26a7}\x{26b0}-\x{26b1}\x{26c8}\x{26cf}\x{26d1}\x{26d3}\x{26e9}\x{26f0}-\x{26f1}""" +
        """\x{26f4}\x{26f7}-\x{26f9}\x{2702}\x{2708}-\x{2709}\x{270c}-\x{270d}\x{270f}""" +
        """\x{2712}\x{2714}\x{2716}\x{271d}\x{2721}\x{2733}-\x{2734}\x{2744}\x{2747}\x{2763}-\x{2764}""" +
        """\x{27a1}\x{2934}-\x{2935}\x{2b05}-\x{2b07}\x{3030}\x{303d}\x{3297}\x{3299}""" +
        """\x{1f170}-\x{1f171}\x{1f17e}-\x{1f17f}\x{1f202}\x{1f237}\x{1f321}\x{1f324}-\x{1f32c}""" +
        """\x{1f336}\x{1f37d}\x{1f396}-\x{1f397}\x{1f399}-\x{1f39b}\x{1f39e}-\x{1f39f}""" +
        """\x{1f3cb}-\x{1f3ce}\x{1f3d4}-\x{1f3df}\x{1f3f3}\x{1f3f5}\x{1f3f7}\x{1f43f}""" +
        """\x{1f441}\x{1f4fd}\x{1f549}-\x{1f54a}\x{1f56f}-\x{1f570}\x{1f573}-\x{1f579}""" +
        """\x{1f587}\x{1f58a}-\x{1f58d}\x{1f590}\x{1f5a5}\x{1f5a8}\x{1f5b1}-\x{1f5b2}""" +
        """\x{1f5bc}\x{1f5c2}-\x{1f5c4}\x{1f5d1}-\x{1f5d3}\x{1f5dc}-\x{1f5de}\x{1f5e1}""" +
        """\x{1f5e3}\x{1f5e8}\x{1f5ef}\x{1f5f3}\x{1f5fa}\x{1f6cb}\x{1f6cd}-\x{1f6cf}\x{1f6e0}-\x{1f6e5}""" +
        """\x{1f6e9}\x{1f6f0}\x{1f6f3}"""

// Keycap digits need their combining keycap. Error punctuation and mathematical operators keep their text form.
private val emojiAtom = Regex(
    """[0-9#*]\uFE0F?\u20E3|[$TEXT_PRESENTATION_EMOJI](?:\uFE0F|(?=[\x{1f3fb}-\x{1f3ff}]|\u200D))|""" +
        """(?<=\u200D)[$TEXT_PRESENTATION_EMOJI]|[❤☺☹](?!\uFE0E)|""" +
        """(?![\u2753-\u2755\u2757\u2795-\u2797](?!\uFE0F))[$EMOJI_PRESENTATION](?!\uFE0E)""",
).toPattern()
private const val REACTION_DECORATION = "*~_.,:;!?…'\"“”‘’、。，；：！？«»"

internal fun classifyReplyText(text: String): ReplyTextKind {
    val emoji = emojiAtom.matcher(text).useTransparentBounds(true)
    var hasEmoji = false
    var hasPunctuation = false
    var offset = 0
    while (offset < text.length) {
        if (emoji.region(offset, text.length).lookingAt()) {
            hasEmoji = true
            offset = emoji.end()
            continue
        }
        val point = text.codePointAt(offset)
        if (!isInvisibleReplyCodePoint(point)) {
            if (point > Char.MAX_VALUE.code || point.toChar() !in REACTION_DECORATION) return ReplyTextKind.BODY
            hasPunctuation = true
        }
        offset += Character.charCount(point)
    }
    return when {
        hasEmoji -> ReplyTextKind.EMOJI
        hasPunctuation -> ReplyTextKind.BODY
        else -> ReplyTextKind.EMPTY
    }
}

internal fun hasVisibleReplyCodePoint(text: String): Boolean {
    var offset = 0
    while (offset < text.length) {
        val codePoint = text.codePointAt(offset)
        if (!isInvisibleReplyCodePoint(codePoint)) return true
        offset += Character.charCount(codePoint)
    }
    return false
}

internal fun isInvisibleReplyCodePoint(point: Int): Boolean {
    if (Character.isWhitespace(point) || Character.isSpaceChar(point)) return true
    return when (Character.getType(point)) {
        Character.FORMAT.toInt(), Character.CONTROL.toInt(), Character.SURROGATE.toInt() -> true
        else ->
            point == 0x034F || point in 0x115F..0x1160 || point in 0x17B4..0x17B5 ||
                point in 0x180B..0x180F || point == 0x2065 || point == 0x2800 || point == 0x3164 ||
                point in 0xFE00..0xFE0F || point == 0xFFA0 || point in 0xFFF0..0xFFF8 || point in 0xE0000..0xE0FFF
    }
}
