package io.zer0.muse.tools

import io.zer0.common.ProcessWriteGate
import io.zer0.memory.runtime.FactDetail
import io.zer0.memory.runtime.FactPlan
import io.zer0.memory.runtime.FactToolException
import io.zer0.memory.runtime.FactTools
import io.zer0.memory.runtime.MemorySearchRequest
import io.zer0.memory.runtime.MemorySearchResult
import io.zer0.memory.runtime.MemoryUseCases
import io.zer0.memory.runtime.factTools
import kotlinx.serialization.json.JsonPrimitive

internal class MemoryFactTools(private val memory: MemoryUseCases) {
    private class Invalid(val reason: String) : IllegalArgumentException()

    private fun String?.positive(): Long = this?.toLongOrNull()?.takeIf { it > 0 } ?: throw Invalid("Invalid fact or revision ID.")
    private fun Map<String, String>.content() = get("content")?.trim()?.takeIf { it.isNotEmpty() }
        ?: throw Invalid("Supply the complete proposed text.")
    private fun Map<String, String>.version() = get("version")?.takeUnless(String::isBlank)
        ?: throw Invalid("Call get_memory first for the current version.")
    private fun Map<String, String>.ids(): List<Long> {
        val ids = get("ids").orEmpty().split(',').map { it.trim().positive() }
        if (ids.size !in 2..20 || ids.distinct().size != ids.size) throw Invalid("Choose 2–20 distinct local facts.")
        return ids
    }

    private fun FactDetail.line() = "id=${fact.id} version=$version type=fact category=${fact.category} " +
        "pinned=${fact.pinnedAt != null} text=${JsonPrimitive(fact.fact)}"

    private fun FactPlan.targets() = groups.joinToString("\n") { group ->
        group.joinToString(" + ") { "#${it.fact.id} ${JsonPrimitive(it.fact.fact.take(72))}" }
    }

    private fun authorized(context: ToolExecutionContext): Boolean = !context.isSubagentContext && context.mayUseMemory?.invoke() == true

    private suspend fun open(name: String, context: ToolExecutionContext): FactTools {
        MemoryActions.blocked(name, context.memoryUserText)?.let { throw Invalid(it.removePrefix("Error: ")) }
        if (!authorized(context) || context.mayExecute?.invoke() == false) throw Invalid("Memory is paused for this turn.")
        return memory.factTools(context.scopeKey()) { authorized(context) }
    }

    private suspend fun <T> checked(fail: (String) -> T, action: suspend () -> T): T =
        when (val result = io.zer0.common.resultOf { action() }) {
            is io.zer0.common.Result.Success -> result.data
            is io.zer0.common.Result.Error -> when (val error = result.throwable) {
                is Invalid -> fail(error.reason)
                is FactToolException -> fail("Memory operation not confirmed (${error.code}). Re-read before retrying.")
                else -> {
                    io.zer0.common.Logger.w("MemoryTools", "Operation unavailable: ${error?.javaClass?.simpleName}")
                    fail("Memory operation could not be verified. Check Memory Center before retrying.")
                }
            }
        }

    suspend fun preview(name: String, args: Map<String, String>, context: ToolExecutionContext?): SettingsProposalOutcome =
        checked({ SettingsProposalOutcome.Denied(it) }) {
            if (context == null) throw Invalid("Open this request in the original conversation.")
            val generation = ProcessWriteGate.generation
            val ops = open(name, context)
            val (version, summary) = when (name) {
                "merge_memories" -> {
                    val plan = ops.previewMerge(args.ids(), args.content())
                    plan.version to "${plan.targets()}\n→ ${JsonPrimitive(args.content())}"
                }
                "organize_memories" -> {
                    val plan = ops.previewOrganize()
                    if (plan.groups.isEmpty()) throw Invalid("No safe duplicate groups. Nothing changed.")
                    plan.version to plan.targets()
                }
                "compile_memories" -> ops.previewCompile() to "FACTS · ${ops.stats().current}"
                "restore_memory" -> {
                    val id = args["id"].positive()
                    val current = ops.detail(id)
                    if (current.version != args.version()) throw Invalid("Stale version. Read the fact again.")
                    val revision = args["revision_id"].positive()
                    val row = ops.revision(id, revision)
                    if (row.factId != id || row.id != revision || !row.changesContent() || row.oldContent.isBlank()) {
                        throw Invalid("This revision cannot restore content. Choose a text change from memory_history.")
                    }
                    current.version to "#$id · r$revision\n${JsonPrimitive(current.fact.fact)} → ${JsonPrimitive(row.oldContent)}"
                }
                else -> throw Invalid("Unknown action.")
            }
            if (!authorized(context)) throw Invalid("Memory authorization changed.")
            val proposal = SettingsChangeProposal(
                name,
                name,
                context.spaceId,
                listOf(SettingChange("facts", name, "", summary)),
                args.toMap(),
            )
            val approval = settingsChangeProposalLedger.put(
                context.toolCallId, context, proposal, SettingsResourceVersion.Facts(version), generation,
            ) ?: throw Invalid("Approval expired. Request a new preview.")
            SettingsProposalOutcome.Proposal(proposal, "$name · ${context.spaceId}\n$summary", approval)
        }

    suspend fun execute(name: String, args: Map<String, String>, context: ToolExecutionContext): String = checked({ "Error: $it" }) {
        val claim = if (name in MemoryActions.confirm) {
            settingsChangeProposalLedger.take(name, context)?.takeIf { it.proposal.requested == args }
                ?: throw Invalid("Fresh one-time confirmation required. Retry with a new preview.")
        } else {
            null
        }
        val bound = if (claim == null) context else context.copy(mayUseMemory = { claim.isCurrent() && authorized(context) })
        val ops = open(name, bound)
        val result = when (name) {
            "update_memory" -> "Updated " + ops.revise(args["id"].positive(), args.version(), args.content()).line()
            "delete_memory" -> delete(ops, args, bound)
            in MemoryActions.confirm -> {
                val version = (claim?.version as? SettingsResourceVersion.Facts)?.token
                    ?: throw Invalid("Expired memory approval.")
                when (name) {
                    "merge_memories" -> "Merged " + ops.merge(args.ids(), args.content(), version).line()
                    "organize_memories" -> ops.organize(version).let { rows ->
                        if (rows.isEmpty()) throw Invalid("No verified merges.")
                        "Organized groups=${rows.size} ids=${rows.joinToString { it.fact.id.toString() }}"
                    }
                    "compile_memories" -> "Compiled FACTS rows=${ops.compile(version)}"
                    "restore_memory" -> "Restored " + ops.restore(args["id"].positive(), version, args["revision_id"].positive()).line()
                    else -> throw Invalid("Unsupported memory operation.")
                }
            }
            else -> read(name, args, ops)
        }
        if (!authorized(bound)) throw Invalid("Authorization changed. Verify the outcome in Memory Center.")
        result
    }

    private suspend fun delete(ops: FactTools, args: Map<String, String>, context: ToolExecutionContext): String {
        if ("match" in args) {
            if ("id" in args || args["match"].isNullOrBlank()) throw Invalid("Choose one local ID or supply a search term.")
            val matches = memory.search(MemorySearchRequest(context.scopeKey(), args["match"], limit = 10, includeSuppressed = true))
            val ids = (matches as? MemorySearchResult.Found)?.facts.orEmpty().map { it.id }
            return "Error: Nothing deleted. Local candidates=$ids. Ask the user to select one, then get_memory and delete by id + version."
        }
        val id = args["id"].positive()
        if (!ops.delete(id, args.version())) throw Invalid("Deletion not verified.")
        return "Deleted id=$id"
    }

    private suspend fun read(name: String, args: Map<String, String>, ops: FactTools): String {
        val offset = (args["offset"] ?: "0").toIntOrNull()?.takeIf { it >= 0 } ?: throw Invalid("Invalid offset.")
        val limit = (args["limit"] ?: "20").toIntOrNull()?.takeIf { it in 1..50 } ?: throw Invalid("Invalid limit.")
        fun page(rows: List<String>) = "type=fact scope=current assistant/current space offset=$offset count=${rows.size}\n" +
            rows.joinToString("\n")
        return when (name) {
            "list_memories" -> if (args.getOrDefault("type", "fact") == "fact") {
                page(ops.list(offset, limit).map { it.line() })
            } else {
                GUIDE
            }
            "get_memory" -> ops.detail(args["id"].positive()).line()
            "find_duplicate_memories" -> page(ops.candidates(offset, limit).map { "${it.kind} ids=${it.ids}" })
            "memory_history" -> page(
                ops.history(args["id"].positive(), offset, limit).map {
                    "revision_id=${it.id} at=${it.changedAt} previous=${JsonPrimitive(it.oldContent)} next=${JsonPrimitive(it.newContent)}"
                },
            )
            "memory_statistics" -> ops.stats().let {
                "Current assistant/current space facts=${it.current} suppressed=${it.suppressed} " +
                    "pinned=${it.pinned} conflicts=${it.conflicts}"
            }
            else -> "Error: Unknown memory tool."
        }
    }

    private companion object {
        const val GUIDE = "Facts: current assistant and space. Shared facts and compiled text: search_memory fallback, read only. " +
            "Independent pins: pin_memory/unpin_memory, Assistant → Memory. " +
            "Experience: assistant-wide recall_experience/record_experience. " +
            "Global reply rules: remember_preference with current quote and sharing. Local rules: Settings → Preferences. " +
            "Summaries, impressions, graph, revisions, spaces, Dream: Memory Center. Profile: Settings → Profile. " +
            "Group summaries: Group memory. BOT profiles: Workbench. Original chat: search_conversation with permission. " +
            "Plugin memory: plugin permissions. IDs from these views cannot edit facts."
    }
}
