package io.zer0.muse.data.agentbot

import io.zer0.common.Hashing
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

internal class BotGoalPlanDraft private constructor(
    val plan: BotGoalPlan,
    private val content: Content,
    private val blockRange: IntRange,
) {
    val objective: String get() = content.objective
    val scope: String get() = content.scope
    val deliverable: String get() = content.deliverable
    val acceptance: List<String> get() = content.acceptance
    val workspaceMarkdownPath: String? get() = content.workspaceMarkdownPath
    val snapshot: String get() = Json.encodeToString(Content.serializer(), content)

    val executionBrief: String
        get() = buildString {
            appendLine(plan.title)
            appendLine("Objective: $objective")
            appendLine("Scope: $scope")
            appendLine("Steps:")
            plan.steps.forEachIndexed { index, step -> appendLine("${index + 1}. $step") }
            appendLine("Deliverable: $deliverable")
            workspaceMarkdownPath?.let { appendLine("Workspace Markdown path: $it") }
            appendLine("Acceptance criteria:")
            acceptance.forEach { appendLine("- $it") }
        }.trimEnd()

    fun withoutPlanBlock(source: String): String = listOf(
        source.substring(0, blockRange.first).trimEnd(),
        source.substring(blockRange.last + 1).trimStart(),
    ).filter(String::isNotBlank).joinToString("\n\n")

    @Serializable
    private data class Content(
        val schema: Int,
        val title: String,
        val objective: String,
        val scope: String,
        val steps: List<String>,
        val deliverable: String,
        val acceptance: List<String>,
        val workspaceMarkdownPath: String? = null,
    ) {
        fun isComplete(): Boolean = schema == SCHEMA && title.isField(160) && objective.isField(800) &&
            scope.isField(800) && deliverable.isField(800) && steps.size in 1..12 && steps.all { it.isField(400) } &&
            acceptance.size in 1..8 && acceptance.all { it.isField(400) } &&
            (workspaceMarkdownPath == null || workspaceMarkdownPath.length <= 240 &&
                BotGoalFileDelivery.isWorkspaceMarkdownPath(workspaceMarkdownPath))

        private fun String.isField(maxLength: Int): Boolean =
            isNotBlank() && length <= maxLength && this == trim() && none { it.isISOControl() && it != '\n' }
    }

    companion object {
        const val LANGUAGE = "bot-goal-plan"
        const val SNAPSHOT_LANGUAGE = "bot-goal-plan-snapshot"
        private const val SCHEMA = 1
        private const val MAX_BODY_CHARS = 12_000
        private const val MAX_SOURCE_CHARS = 64_000
        private val fence = Regex("(?m)^ {0,3}(`{3,}|~{3,})([^\\r\\n]*)")

        val prompt = """
            If the user requests a plan for review before execution, provide the plan only. Do not call tools that
            start, queue, or carry out work. End your reply with exactly one top-level fenced ```bot-goal-plan block.
            The block contains one JSON object. Use the user's language for descriptive values.
            {"schema":1,"title":"Short title","objective":"Desired outcome","scope":"What the work covers","steps":["One verifiable action per step"],"deliverable":"What the user will receive","acceptance":["One observable completion check per item"]}
            Include 1 to 12 steps and 1 to 8 completion checks. For a requested Markdown file in the app workspace,
            include workspaceMarkdownPath with the exact proposed relative .md path. Otherwise omit the field.
            The structured draft proposes work for the user to review. The user's app confirmation submits it.
        """.trimIndent()

        fun read(sourceMessageId: String, text: String): BotGoalPlanDraft? =
            readBlock(sourceMessageId, text, LANGUAGE)

        fun readSnapshot(snapshotMessageId: String, text: String): BotGoalPlanDraft? =
            readBlock(snapshotMessageId, text, SNAPSHOT_LANGUAGE)?.takeIf { it.blockRange == text.indices }

        private fun readBlock(sourceMessageId: String, text: String, language: String): BotGoalPlanDraft? {
            if (sourceMessageId.isBlank() || text.length > MAX_SOURCE_CHARS || language !in text) return null
            val range = findBlock(text, language) ?: return null
            val body = text.substring(range.payload).trim()
            if (body.length !in 1..MAX_BODY_CHARS) return null
            val content = try {
                Json.decodeFromString(Content.serializer(), body)
            } catch (_: IllegalArgumentException) {
                // A malformed proposal stays in the conversation as ordinary text.
                return null
            }
            if (!content.isComplete()) return null
            val normalized = Json.encodeToString(Content.serializer(), content)
            val digest = Hashing.sha256Hex("$sourceMessageId\u0000$normalized")
            val plan = BotGoalPlan(digest, SCHEMA, content.title, content.steps, sourceMessageId)
            return BotGoalPlanDraft(plan, content, range.block)
        }

        private fun findBlock(text: String, language: String): Block? {
            var opening: MatchResult? = null
            var found: Block? = null
            for (line in fence.findAll(text)) {
                val delimiter = line.groupValues[1]
                val info = line.groupValues[2].trim()
                val start = opening
                if (start == null) {
                    if (delimiter.first() != '`' || '`' !in info) opening = line
                    continue
                }
                val openingDelimiter = start.groupValues[1]
                if (delimiter.first() != openingDelimiter.first() || delimiter.length < openingDelimiter.length ||
                    info.isNotEmpty()
                ) continue
                opening = null
                if (openingDelimiter != "```" || !start.value.startsWith("```") ||
                    start.groupValues[2].trim() != language
                ) continue
                if (found != null) return null
                found = Block(start.range.first..line.range.last, start.range.last + 1 until line.range.first)
            }
            if (opening?.groupValues?.get(2)?.trim() == language) return null
            return found
        }

        private data class Block(val block: IntRange, val payload: IntRange)
    }
}
