package io.zer0.muse.data.assistant

import io.zer0.common.AppJson
import io.zer0.muse.transformer.RegexTransformer
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject

internal sealed interface AssistantRegexEdit {
    data class Add(val rule: AssistantRegex) : AssistantRegexEdit
    data class Change(val expected: AssistantRegex, val rule: AssistantRegex) : AssistantRegexEdit
    data class Delete(val expected: AssistantRegex) : AssistantRegexEdit
}

internal enum class AssistantRegexWrite { SAVED, STALE, UNREADABLE }

internal data class RegexRuleChange(val json: String, val outcome: AssistantRegexWrite)

internal fun applyRegexRuleEdit(json: String, edit: AssistantRegexEdit): RegexRuleChange {
    val objects: List<JsonObject>
    val rules: List<AssistantRegex>
    try {
        objects = RegexTransformer.decodeRuleObjects(json)
        rules = objects.map(RegexTransformer::decodeRule)
    } catch (error: IllegalArgumentException) {
        io.zer0.common.Logger.w("AssistantRegex", "Cannot edit unreadable regex configuration", error)
        return RegexRuleChange(json, AssistantRegexWrite.UNREADABLE)
    }
    if (rules.distinctBy(AssistantRegex::id).size != rules.size) return RegexRuleChange(json, AssistantRegexWrite.UNREADABLE)
    val updated = objects.toMutableList()
    when (edit) {
        is AssistantRegexEdit.Add -> {
            val prior = rules.find { it.id == edit.rule.id }
            if (prior != null) {
                return RegexRuleChange(
                    json,
                    if (prior == edit.rule) AssistantRegexWrite.SAVED else AssistantRegexWrite.STALE,
                )
            }
            updated.add(ruleObject(edit.rule))
        }
        is AssistantRegexEdit.Change -> {
            val index = rules.indexOfFirst { it.id == edit.expected.id }
            if (index < 0 || edit.rule.id != edit.expected.id) return RegexRuleChange(json, AssistantRegexWrite.STALE)
            if (rules[index] == edit.rule) return RegexRuleChange(json, AssistantRegexWrite.SAVED)
            if (rules[index] != edit.expected) return RegexRuleChange(json, AssistantRegexWrite.STALE)
            updated[index] = JsonObject(objects[index] + ruleObject(edit.rule))
        }
        is AssistantRegexEdit.Delete -> {
            val index = rules.indexOfFirst { it.id == edit.expected.id }
            if (index < 0) return RegexRuleChange(json, AssistantRegexWrite.SAVED)
            if (rules[index] != edit.expected) return RegexRuleChange(json, AssistantRegexWrite.STALE)
            updated.removeAt(index)
        }
    }
    return RegexRuleChange(JsonArray(updated).toString(), AssistantRegexWrite.SAVED)
}

private fun ruleObject(rule: AssistantRegex): JsonObject = AppJson.encodeToJsonElement(AssistantRegex.serializer(), rule).jsonObject
