package io.zer0.muse.data.skill

import io.zer0.common.AppJson
import kotlinx.serialization.json.JsonObject

// Existing plugin and recipe descriptions may be longer than the package description limit.
private const val MAX_DESCRIPTION_CHARS = 2_048
private const val MAX_DESCRIPTION_LINES = 40
private const val MAX_PURPOSE_CHARS = 384
private const val MAX_SCHEMA_CHARS = 16_384

private val technicalHeadings = listOf(
    "parameters?", "arguments?", "(?:input|parameter) schema", "invocation", "call signature", "syntax",
    "参数(?:说明|列表)?", "參數(?:說明|列表)?", "输入结构", "輸入結構", "调用(?:方式|约定|示例)?", "呼叫(?:方式|範例)?",
    "パラメータ[ー]?", "引数", "呼び出し(?:方|方法)?", "構文",
    "매개\\s*변수", "인수", "호출(?:\\s*방법)?", "구문",
    "par[aáâ]metros?", "argumentos?", "sintaxis", "sintaxe", "invocaci[oó]n", "invoca[cç][aã]o",
    "параметры", "аргументы", "вызов", "синтаксис",
).joinToString("|")

private val purposeHeadings = listOf(
    "purpose", "summary", "overview", "用途", "功能", "简介", "簡介", "概要", "目的", "용도", "개요",
    "prop[oó]sito", "resumen", "finalidade", "resumo", "назначение", "описание",
    "usage", "用法", "使い方", "사용법", "uso", "использование",
).joinToString("|")

// Match section labels at line or sentence boundaries to preserve words within prose.
private val sectionHeading = Regex(
    """(?:^(?:#{1,6}\h+)?|(?<=[.!?。！？;；])\h*)\*{0,2}""" +
        """(?:(?<technical>$technicalHeadings)|$purposeHeadings)\*{0,2}(?:\h*[:：]\*{0,2}\h*|\h*$)""",
    RegexOption.IGNORE_CASE,
)
private val markdownHeading = Regex("""^#{1,6}\h+""")
private val codeFence = Regex("""^(?:>[\t ]*)?(`{3,}|~{3,})""")
private val jsonStart = Regex("""^(?:\[?\h*\{\h*(?:"|[}\s]*$)|\[\h*(?:["\[\]]))""")
private val jsonToken = Regex("""(?:"(?:[^"\\]|\\.)*"|[{}\[\]])""")
private const val JSON_TYPES = "string|integer|number|float|double|boolean|bool|object|array|list|null"
private val parameterLine = Regex("""^(?:[-*+]\h+|\d+[.)]\h+)?(`?)([\p{L}_][\p{L}\p{N}_.-]*)\1\h*""")
private val declaredType = Regex("""^(?:[:：]\h*(?:$JSON_TYPES)(?=\h*(?:$|[,;=]))|\(\h*(?:$JSON_TYPES)(?=\h*[,)]))""")
private val parameterDirective = Regex(
    """^(?:(?:pass|supply|provide|set|takes?|pasa|indica|informe|passe|передайте|укажите)\h+|""" +
        """(?:调用时|使用时)?(?:传入|传递)\h*|引数に\h*|매개\s*변수로\h*)(`[\p{L}\p{N}_.-]+`|[A-Za-z]\w*_\w+)(?![\p{L}\p{N}_])""",
    RegexOption.IGNORE_CASE,
)
private val fieldSeparator = Regex("""^[:：=]""")
private val callLine = Regex("""^(`?)([A-Za-z_][\w.-]*)\(([^)]*)\)\1[.;。]?$""")

internal fun SkillEntity.listPurpose(): String =
    extractSkillListPurpose(description, callableNames = setOf(id, implementationKotlin.substringAfterLast(':'))) {
        if (parametersJson.length !in 3..MAX_SCHEMA_CHARS) return@extractSkillListPurpose emptySet()
        val schema = runCatching { AppJson.parseToJsonElement(parametersJson) as? JsonObject }.getOrNull()
        (schema?.get("properties") as? JsonObject)?.keys.orEmpty()
    }

internal fun extractSkillListPurpose(
    description: String,
    callableNames: Set<String> = emptySet(),
    parameterNames: () -> Set<String> = { emptySet() },
): String {
    val parameters = lazy(LazyThreadSafetyMode.NONE, parameterNames)
    val purpose = StringBuilder()
    var technicalSection = false

    description@ for (line in linesOutsideCode(description.boundedPrefix(MAX_DESCRIPTION_CHARS))) {
        if (line.isEmpty() && purpose.isNotEmpty()) break
        var heading = sectionHeading.find(line)
        if (technicalSection && heading == null && markdownHeading.containsMatchIn(line)) {
            technicalSection = false
            continue
        }

        var start = 0
        while (true) {
            val text = line.substring(start, heading?.range?.first ?: line.length).trim()
            if (!technicalSection && text.isNotEmpty()) {
                if (isTechnicalLine(text, parameters, callableNames)) {
                    if (purpose.isNotEmpty()) break@description
                } else {
                    if (purpose.isNotEmpty()) purpose.append('\n')
                    purpose.append(text)
                    if (purpose.length >= MAX_PURPOSE_CHARS) break@description
                }
            }

            val marker = heading ?: break
            if (purpose.isNotEmpty()) break@description
            technicalSection = marker.groups["technical"] != null
            start = marker.range.last + 1
            heading = marker.next()
        }
    }
    return purpose.toString().boundedPrefix(MAX_PURPOSE_CHARS).trimEnd()
}

private fun String.boundedPrefix(limit: Int): String {
    if (length <= limit) return this
    val end = if (this[limit - 1].isHighSurrogate() && this[limit].isLowSurrogate()) limit - 1 else limit
    return substring(0, end)
}

private fun linesOutsideCode(description: String): Sequence<String> = sequence {
    var openFence: String? = null
    var jsonDepth = 0
    for (rawLine in description.lineSequence().take(MAX_DESCRIPTION_LINES)) {
        val line = rawLine.trim()
        val fence = codeFence.find(line)?.groupValues?.get(1)
        when {
            openFence != null || fence != null -> {
                openFence = when {
                    openFence == null -> fence
                    fence != null && fence.startsWith(openFence) -> null
                    else -> openFence
                }
                yield("")
            }
            jsonDepth > 0 || jsonStart.containsMatchIn(line) -> {
                jsonDepth += jsonToken.findAll(line).fold(0) { depth, token ->
                    depth + when (token.value) {
                        "{", "[" -> 1
                        "}", "]" -> -1
                        else -> 0
                    }
                }
                yield("")
            }
            else -> yield(line)
        }
    }
}

private fun isTechnicalLine(line: String, parameterNames: Lazy<Set<String>>, callableNames: Set<String>): Boolean {
    val field = parameterLine.find(line)
    if (field != null) {
        val (_, codeMark, name) = field.groupValues
        val definition = line.substring(field.range.last + 1).trimStart()
        if (declaredType.containsMatchIn(definition) ||
            fieldSeparator.containsMatchIn(definition) && (codeMark.isNotEmpty() || name in parameterNames.value)
        ) {
            return true
        }
    }
    val parameter = parameterDirective.find(line)?.groupValues?.get(1)?.trim('`')
    if (parameter != null && parameter in parameterNames.value) return true
    val call = callLine.matchEntire(line) ?: return false
    val (codeMark, name, args) = call.destructured
    return codeMark.isNotEmpty() || name in callableNames ||
        args.isNotBlank() && args.splitToSequence(',').any { it.substringBefore('=').trim() in parameterNames.value }
}
