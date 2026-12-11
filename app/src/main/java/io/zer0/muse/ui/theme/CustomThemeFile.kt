package io.zer0.muse.ui.theme

import io.zer0.common.AppJson
import io.zer0.common.Hashing
import io.zer0.common.Logger
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.longOrNull

internal object CustomThemeFile {
    const val MAX_NAME_LENGTH = 128

    fun parse(text: String): CustomTheme? {
        val json = try {
            AppJson.parseToJsonElement(text) as? JsonObject
        } catch (error: SerializationException) {
            logRejectedTheme(error)
            null
        } ?: return null
        val primary = json["primaryColorArgb"] as? JsonPrimitive
        if (primary == null || primary.isString || primary.longOrNull?.let(::validArgb) != true) return null

        val theme = decodeTheme(json)?.takeIf(::isValidTheme) ?: return null

        val inputId = (json["id"] as? JsonPrimitive)?.contentOrNull
        return if (inputId.isNullOrBlank()) theme.copy(id = copyPrefix(theme.copy(id = ""))) else theme
    }

    private fun decodeTheme(json: JsonObject): CustomTheme? = try {
        AppJson.decodeFromJsonElement<CustomTheme>(json)
    } catch (error: SerializationException) {
        logRejectedTheme(error)
        null
    }

    private fun logRejectedTheme(error: SerializationException) {
        // The caller displays a file-format error. Exception messages can contain input from the file.
        Logger.w("CustomThemeFile", "Rejected theme file (${error.javaClass.simpleName})")
    }

    fun resolveImport(theme: CustomTheme, existing: List<CustomTheme>): CustomTheme {
        val reservedIds = PresetThemes.map { it.id }.toSet() + LegacyPresetThemeIds
        val byId = existing.associateBy { it.id }
        if (theme.id !in reservedIds && byId[theme.id] == theme) return theme
        val prefix = copyPrefix(theme)
        existing.firstOrNull { it.id.startsWith("$prefix-") && it.copy(id = theme.id) == theme }?.let { return it }
        if (theme.id !in reservedIds && theme.id !in byId) return theme
        return generateSequence(1) { it + 1 }
            .map { theme.copy(id = "$prefix-$it") }
            .first { it.id !in byId }
    }

    fun conflictsWith(theme: CustomTheme, existing: List<CustomTheme>): Boolean =
        PresetThemes.any { it.id == theme.id } || theme.id in LegacyPresetThemeIds ||
            existing.any { it.id == theme.id && it != theme }

    private fun copyPrefix(theme: CustomTheme): String {
        val encoded = AppJson.encodeToString(CustomTheme.serializer(), theme)
        return "custom-${Hashing.sha256Hex(encoded).take(44)}"
    }

    private fun isValidTheme(theme: CustomTheme): Boolean = theme.name.length <= MAX_NAME_LENGTH &&
        theme.id.length <= 128 &&
        theme.id.none(Char::isISOControl) &&
        theme.secondaryColorArgb?.let(::validArgb) != false &&
        theme.tertiaryColorArgb?.let(::validArgb) != false

    // Editors have written both signed Int and unsigned Long representations of ARGB.
    private fun validArgb(value: Long): Boolean = value in Int.MIN_VALUE.toLong()..0xFFFFFFFFL
}
