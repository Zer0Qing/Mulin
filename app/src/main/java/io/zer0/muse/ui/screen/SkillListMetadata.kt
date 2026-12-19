package io.zer0.muse.ui.screen

import android.content.res.Resources
import io.zer0.muse.R
import io.zer0.muse.data.skill.SkillEntity

// Built-in purpose labels stay independent of the instructions sent to the model.
internal val builtInSkillPurposeStrings = mapOf(
    "read_file" to R.string.skill_list_purpose_read_file,
    "write_file" to R.string.skill_list_purpose_write_file,
    "http_get" to R.string.skill_list_purpose_http_get,
    "http_post" to R.string.skill_list_purpose_http_post,
    "web_search" to R.string.skill_list_purpose_web_search,
    "web_fetch" to R.string.skill_list_purpose_web_fetch,
    "knowledge_search" to R.string.skill_list_purpose_knowledge_search,
    "arxiv_search" to R.string.skill_list_purpose_arxiv_search,
    "install_skill" to R.string.skill_list_purpose_install_skill,
    "author_plugin" to R.string.skill_list_purpose_author_plugin,
    "delegate_agent" to R.string.skill_list_purpose_delegate_agent,
    "channel_reply" to R.string.skill_list_purpose_channel_reply,
    "channel_pass" to R.string.skill_list_purpose_channel_pass,
    "channel_read_context" to R.string.skill_list_purpose_channel_read_context,
    "agent_phone" to R.string.skill_list_purpose_agent_phone,
    "list_dir" to R.string.skill_list_purpose_list_dir,
    "delete_file" to R.string.skill_list_purpose_delete_file,
    "file_exists" to R.string.skill_list_purpose_file_exists,
    "file_download" to R.string.skill_list_purpose_file_download,
    "read_public_file" to R.string.skill_list_purpose_read_public_file,
    "save_to_downloads" to R.string.skill_list_purpose_save_to_downloads,
    "list_public_files" to R.string.skill_list_purpose_list_public_files,
    "list_skills" to R.string.skill_list_purpose_list_skills,
    "skill_resource" to R.string.skill_list_purpose_skill_resource,
    "uninstall_skill" to R.string.skill_list_purpose_uninstall_skill,
    "disable_skill" to R.string.skill_list_purpose_disable_skill,
    "enable_skill" to R.string.skill_list_purpose_enable_skill,
    "update_skill" to R.string.skill_list_purpose_update_skill,
    "task_plan" to R.string.skill_list_purpose_task_plan,
    "update_plan_step" to R.string.skill_list_purpose_update_plan_step,
    "list_stickers" to R.string.skill_list_purpose_list_stickers,
    "send_sticker" to R.string.skill_list_purpose_send_sticker,
    "generate_image" to R.string.skill_list_purpose_generate_image,
    "translate" to R.string.skill_list_purpose_translate,
)

internal fun SkillEntity.matchesListQuery(query: String, resources: Resources): Boolean {
    if (query.isEmpty() || name.contains(query, ignoreCase = true) ||
        resources.spanishSkillTitle(id)?.contains(query, ignoreCase = true) == true ||
        id.contains(query, ignoreCase = true) || description.contains(query, ignoreCase = true)
    ) {
        return true
    }
    val purpose = builtInSkillPurposeStrings[id] ?: return false
    return resources.getString(purpose).contains(query, ignoreCase = true)
}
