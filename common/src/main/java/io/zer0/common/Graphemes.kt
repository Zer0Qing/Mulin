package io.zer0.common

import java.text.BreakIterator
import java.util.Locale

/** 头像和名称的长度按可见字符计算，避免拆开代理对、组合音标或连字表情。 */
fun String.takeGraphemes(limit: Int): String {
    require(limit >= 0)
    if (length <= limit) return this
    val boundaries = BreakIterator.getCharacterInstance(Locale.ROOT)
    boundaries.setText(this)
    repeat(limit) {
        if (boundaries.next() == BreakIterator.DONE) return this
    }
    return substring(0, boundaries.current())
}

/** 简单大写映射不会把一个首字扩展成两个字母，后面的组合标记按原样保留。 */
fun String.avatarInitial(uppercase: Boolean = false): String {
    val initial = trimStart().takeGraphemes(1)
    if (!uppercase || initial.isEmpty()) return initial
    val first = initial.codePointAt(0)
    val upper = Character.toUpperCase(first)
    if (upper == first) return initial
    return String(Character.toChars(upper)) + initial.substring(Character.charCount(first))
}

fun String.graphemeCount(): Int {
    if (isEmpty()) return 0
    val boundaries = BreakIterator.getCharacterInstance(Locale.ROOT)
    boundaries.setText(this)
    var count = 0
    while (boundaries.next() != BreakIterator.DONE) count++
    return count
}
