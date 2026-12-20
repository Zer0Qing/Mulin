package io.zer0.muse.tools

import android.content.Context
import io.zer0.muse.R

/** Only a receipt from the host may attest a mutation. Keep user text out of the status line. */
internal class MemoryReceipts(private val context: Context) {
    private val statuses = mutableListOf<String>()

    fun label(name: String): String = context.getString(
        when (name) {
            "save_memory" -> R.string.memory_hub_add_cd
            "update_memory" -> R.string.assistant_detail_edit_memory_dialog_title
            "delete_memory" -> R.string.memory_delete_confirm_title
            "merge_memories" -> R.string.memory_center_merge_title
            "restore_memory" -> R.string.memory_audit_restore_before
            "compile_memories" -> R.string.memory_compile_section_facts
            "organize_memories" -> R.string.memory_organize_action
            "pin_memory" -> R.string.memory_menu_pin
            "unpin_memory" -> R.string.memory_menu_unpin
            "record_experience" -> R.string.memory_screen_experience_add_dialog_title
            "recall_experience" -> R.string.memory_screen_experience_title
            "remember_preference" -> R.string.memory_graph_category_preference
            "memory_history" -> R.string.memory_menu_history
            "memory_config_set", "memory_config_get" -> R.string.settings_memory_page_title
            "note_thought" -> R.string.agent_hub_tab_follow_up
            else -> R.string.tool_label_search_memory
        },
    )

    private fun verified(name: String, output: String): Boolean = when (name) {
        "save_memory" -> output.startsWith("Saved to long-term memory")
        "update_memory" -> output.startsWith("Updated id=")
        "delete_memory" -> output.startsWith("Deleted id=")
        "merge_memories" -> output.startsWith("Merged id=")
        "organize_memories" -> output.startsWith("Organized groups=")
        "compile_memories" -> output.startsWith("Compiled FACTS rows=")
        "restore_memory" -> output.startsWith("Restored id=")
        "pin_memory" -> output.startsWith("Pinned successfully")
        "unpin_memory" -> output.startsWith("Unpinned successfully")
        "record_experience" -> output.startsWith("Experience recorded")
        "remember_preference" -> output == "Updated the global reply preference." || output == "Saved to global reply preferences."
        else -> false
    }

    fun record(name: String, output: String, success: Boolean) {
        if (name !in MemoryActions.writes || name == "note_thought" || name == "memory_config_set") return
        val verified = success && verified(name, output)
        val status = when {
            verified -> R.string.common_done
            "超时" in output || "timed out" in output -> R.string.agent_bot_error_approval_expired
            "用户拒绝" in output || "denied by user" in output -> R.string.agent_history_denied
            "No safe duplicate groups" in output -> R.string.memory_organize_stage_no_duplicates
            "candidates=" in output -> R.string.ux91_traceui_blocked
            "stale" in output -> R.string.memory_audit_save_failed
            "authorization changed" in output || "paused" in output -> R.string.tools_retry_context_changed
            else -> R.string.ui107_group_run_failed
        }
        val suffix = if (verified) {
            Regex("""(?:id[:=] ?|rows=|groups=)(\d+)""").find(output.substringBefore(" text="))?.let { " · " + it.value }.orEmpty()
        } else {
            Regex("""candidates=\[([\d, ]+)]""").find(output)?.let {
                " · " + context.getString(R.string.settings_screen_memory_notification) + " · " + it.groupValues[1]
            }.orEmpty()
        }
        statuses += label(name) + " · " + context.getString(status) + suffix
    }

    fun finish(userText: String?, answer: String): String {
        if (statuses.isNotEmpty()) return statuses.joinToString("\n")
        if (MemoryActions.exampleOnly(userText.orEmpty())) return answer
        val requested = MemoryActions.preferred(userText.orEmpty())
        val blocked = when {
            !claimsCompletion(answer) -> null
            MemoryActions.readOnly(userText.orEmpty()) -> "save_memory"
            requested in MemoryActions.writes -> requested
            else -> null
        }
        return if (blocked == null) answer else label(blocked) + " · " + context.getString(R.string.ux91_traceui_blocked)
    }

    private companion object {
        fun claimsCompletion(answer: String): Boolean = answer.lineSequence()
            .map { it.trim().removePrefix("**") }
            .filterNot { it.startsWith(">") || it.startsWith("“") || it.startsWith("「") || it.startsWith("\"") }
            .any { successClaim.containsMatchIn(it) }

        val successClaim = Regex(
            "^(?:好的[，,。 ]*)?(?:我)?已(?:经)?(?:帮你|为你)?(?:记住|保存|修改|更新|合并|编译|整理|删除|恢复|置顶|取消置顶)|^记住了|^记下了|^改好了|^合并了|^编译好了|" +
                "^I(?:'ve| have)? (?:saved|updated|deleted|merged|compiled|restored|remembered|pinned|unpinned)",
            RegexOption.IGNORE_CASE,
        )
    }
}
