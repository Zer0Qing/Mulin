package io.zer0.muse.worldbook

import java.util.regex.PatternSyntaxException
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull

internal data class WorldBookImportPreview(
    val entries: List<WorldBookEntryEntity>,
    val skipped: Int,
    val ignoredFields: List<WorldBookImportIgnored> = emptyList(),
)

internal data class WorldBookImportIgnored(val entryName: String, val fields: List<String>)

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

private val SILLY_TAVERN_MATCH_SOURCES = listOf(
    "matchPersonaDescription",
    "matchCharacterDescription",
    "matchCharacterPersonality",
    "matchCharacterDepthPrompt",
    "matchScenario",
    "matchCreatorNotes",
)

/** SillyTavern 字段在当前条目存储里没有对应列，且非默认值会改变激活或注入条件。 */
internal fun ignoredSillyTavernFields(
    obj: JsonObject,
    alwaysActive: Boolean,
    position: Int,
    role: Int,
    depth: Int,
    scanDepth: Int,
    mixedDepthRoles: Boolean,
): List<String> {
    val ignored = mutableListOf<String>()
    fun text(name: String): String? = (obj[name] as? JsonPrimitive)?.contentOrNull
    fun int(name: String): Int? = (obj[name] as? JsonPrimitive)?.intOrNull
    fun flag(name: String): Boolean? = text(name)?.toBooleanStrictOrNull()
    fun size(name: String): Int = (obj[name] as? JsonArray)?.size ?: 0

    if ((int("sticky") ?: 0) != 0) ignored += "sticky"
    if ((int("cooldown") ?: 0) != 0) ignored += "cooldown"
    if ((int("delay") ?: 0) != 0) ignored += "delay"
    if ((flag("useProbability") ?: true) && (int("probability") ?: 100) != 100) ignored += "probability"
    if (!alwaysActive && (flag("selective") ?: true) && size("keysecondary") > 0) ignored += "keysecondary"
    if (!text("group").isNullOrBlank()) ignored += "group"
    if (!text("automationId").isNullOrBlank()) ignored += "automationId"
    if (size("triggers") > 0) ignored += "triggers"
    if (flag("excludeRecursion") == true) ignored += "excludeRecursion"
    if (flag("preventRecursion") == true) ignored += "preventRecursion"
    if (flag("delayUntilRecursion") == true || (int("delayUntilRecursion") ?: 0) > 0) ignored += "delayUntilRecursion"
    if (!alwaysActive && flag("vectorized") == true) ignored += "vectorized"
    if (!alwaysActive && SILLY_TAVERN_MATCH_SOURCES.any { flag(it) == true }) ignored += "matchSources"
    val filter = obj["characterFilter"] as? JsonObject
    if (filter != null && listOf("names", "tags").any { (filter[it] as? JsonArray)?.isNotEmpty() == true }) {
        ignored += "characterFilter"
    }
    if (position !in setOf(0, 1, 4)) ignored += "position"
    if (role !in setOf(0, 1, 2)) ignored += "role"
    if (position == 4 && depth < 0) ignored += "depth"
    if (!alwaysActive && scanDepth < 1) ignored += "scanDepth"
    if (mixedDepthRoles) ignored += "mixedDepthRoles"
    return ignored
}
