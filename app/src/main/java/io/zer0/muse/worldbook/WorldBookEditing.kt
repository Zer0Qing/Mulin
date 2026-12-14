package io.zer0.muse.worldbook

import java.util.regex.PatternSyntaxException

internal data class WorldBookImportPreview(val entries: List<WorldBookEntryEntity>, val skipped: Int)

internal enum class WorldBookEntryIssue { MISSING_CONTENT, MISSING_KEYWORDS, INVALID_REGEX }

internal fun parseWorldBookKeywordInput(input: String, regex: Boolean): List<String> = input.lineSequence()
    .flatMap { line -> if (regex) sequenceOf(line) else line.splitToSequence(',', '，') }
    .map(String::trim)
    .filter(String::isNotEmpty)
    .distinct()
    .toList()

internal fun WorldBookEntryEntity.withEditedTriggers(text: String, regex: Boolean, depth: Int, always: Boolean): WorldBookEntryEntity {
    val previous = WorldBookRepository.parseKeywords(keywordsJson).joinToString("\n")
    val encoded = if (text == previous && regex == isRegex) {
        keywordsJson
    } else {
        WorldBookRepository.encodeKeywords(parseWorldBookKeywordInput(text, regex))
    }
    return copy(keywordsJson = encoded, isRegex = regex, scanDepth = depth, alwaysActive = always)
}

internal fun WorldBookEntryEntity.activationIssue(): WorldBookEntryIssue? {
    if (!enabled) return null
    if (content.isBlank()) return WorldBookEntryIssue.MISSING_CONTENT
    if (alwaysActive) return null
    val keywords = WorldBookRepository.parseKeywords(keywordsJson).filter(String::isNotBlank)
    if (keywords.isEmpty()) return WorldBookEntryIssue.MISSING_KEYWORDS
    if (isRegex && keywords.any { !validWorldBookRegex(it) }) return WorldBookEntryIssue.INVALID_REGEX
    return null
}

private fun validWorldBookRegex(pattern: String): Boolean = try {
    Regex(pattern)
    true
} catch (error: PatternSyntaxException) {
    // The editor reports the invalid expression beside the trigger field.
    io.zer0.common.Logger.d("WorldBookEditing", "Invalid regular expression at index ${error.index}")
    false
}
