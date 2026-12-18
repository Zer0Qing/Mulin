package io.zer0.muse.tools

import android.content.Context
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import io.zer0.common.Logger
import io.zer0.common.ProcessWriteGate
import io.zer0.muse.data.assistant.AssistantEntity
import io.zer0.muse.data.session.MuseDb
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map

private val Context.assistantToolDataStore by preferencesDataStore("muse_assistant_tool_policies")

internal enum class AssistantToolPolicy {
    ASK, INHERIT, DENY,
}

internal class AssistantToolPolicyStore(context: Context) {
    private val context = context.applicationContext

    fun observe(assistant: AssistantEntity) = context.assistantToolDataStore.data
        .map { readToolPolicies(it[assistantToolPolicyKey(assistant)]) }
        .catch { error ->
            if (error !is java.io.IOException) throw error
            Logger.w("AssistantToolPolicy", "Could not read assistant policies", error)
            emit(mapOf(ToolConfigStore.UNREADABLE to ToolApprovalPolicy.ALWAYS_DENY))
        }

    suspend fun current(assistantId: String, toolName: String): AssistantToolPolicy = try {
        val generation = ProcessWriteGate.generation
        val assistant = currentAssistant(assistantId)
        if (assistant == null || ProcessWriteGate.restoring) {
            AssistantToolPolicy.DENY
        } else {
            val policies = observe(assistant).first()
            if (ProcessWriteGate.restoring || ProcessWriteGate.generation != generation ||
                currentAssistant(assistantId)?.createdAt != assistant.createdAt
            ) {
                AssistantToolPolicy.DENY
            } else {
                assistantToolPolicyOf(policies, toolName)
            }
        }
    } catch (error: CancellationException) {
        throw error
    } catch (error: Exception) {
        Logger.w("AssistantToolPolicy", "Could not verify the assistant tool policy", error)
        AssistantToolPolicy.DENY
    }

    suspend fun set(
        assistant: AssistantEntity,
        toolName: String,
        expected: AssistantToolPolicy,
        choice: AssistantToolPolicy,
        generation: Long,
    ): Boolean {
        val key = assistantToolPolicyKey(assistant)
        var saved = false
        context.assistantToolDataStore.edit { prefs ->
            if (ProcessWriteGate.restoring || ProcessWriteGate.generation != generation ||
                currentAssistant(assistant.id)?.createdAt != assistant.createdAt
            ) return@edit
            val raw = prefs[key]
            val policies = readToolPolicies(raw)
            if (ToolConfigStore.UNREADABLE in policies || assistantToolPolicyOf(policies, toolName) != expected) {
                return@edit
            }
            if (choice != expected) {
                val stored = when (choice) {
                    AssistantToolPolicy.INHERIT -> null
                    AssistantToolPolicy.ASK -> ToolApprovalPolicy.ASK_EVERY_TIME
                    AssistantToolPolicy.DENY -> ToolApprovalPolicy.ALWAYS_DENY
                }
                prefs[key] = updateToolPolicy(raw, toolName, stored)
                if (toolName == "delegate_agent") DelegationPermission.invalidate(assistant.id)
            }
            saved = true
        }
        return saved
    }

    private suspend fun currentAssistant(id: String): AssistantEntity? =
        MuseDb.get(context).assistantDao().getById(id)?.takeIf { it.enabled }
}

internal fun assistantToolPolicyKey(assistant: AssistantEntity) =
    stringPreferencesKey("assistant:${assistant.createdAt}:${assistant.id}")

internal fun assistantToolPolicyOf(policies: Map<String, ToolApprovalPolicy>, name: String): AssistantToolPolicy =
    when (policies[ToolConfigStore.UNREADABLE] ?: policies[name]) {
        null, ToolApprovalPolicy.ALWAYS_ALLOW -> AssistantToolPolicy.INHERIT
        ToolApprovalPolicy.ASK_EVERY_TIME -> AssistantToolPolicy.ASK
        ToolApprovalPolicy.ALWAYS_DENY, ToolApprovalPolicy.AUTO_REVIEW -> AssistantToolPolicy.DENY
    }

internal fun AssistantToolPolicy.applyTo(existing: ToolApprovalState): ToolApprovalState = when {
    existing is ToolApprovalState.Denied -> existing
    this == AssistantToolPolicy.DENY ->
        ToolApprovalState.Denied("Tool disabled for this assistant", source = DenySource.POLICY)
    this == AssistantToolPolicy.ASK && existing == ToolApprovalState.Auto -> ToolApprovalState.Pending
    // The existing decision carries session, risk and argument restrictions.
    else -> existing
}
