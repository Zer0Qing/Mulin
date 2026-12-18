package io.zer0.muse.proactive

import io.zer0.muse.data.assistant.AgentDirective
import io.zer0.muse.data.assistant.DirectivePolarity
import io.zer0.muse.data.assistant.ProactiveDeliverySettings
import io.zer0.muse.data.proactive.PendingThoughtEntity
import io.zer0.muse.notification.MuseNotificationTarget

internal data class ProactiveDeliveryPlan(
    val defaults: ProactiveDeliverySettings,
    val rule: AgentDirective? = null,
    val thoughtId: String? = null,
) {
    val channel get() = rule?.deliveryChannel ?: defaults.channel

    fun accepts(modelThoughtId: String?): Boolean = rule == null || modelThoughtId == thoughtId

    companion object {
        fun resolve(
            defaults: ProactiveDeliverySettings,
            directives: List<AgentDirective>,
            candidates: List<PendingThoughtEntity>,
        ): ProactiveDeliveryPlan {
            val rules = directives.filter {
                it.enabled && it.polarity == DirectivePolarity.SHOULD && it.deliveryCondition.isNotBlank()
            }.sortedWith(compareBy<AgentDirective> { it.position }.thenBy { it.createdAt }.thenBy { it.id })
            for (thought in candidates) {
                val rule = rules.firstOrNull {
                    it.agentId == thought.assistantId && thought.seed.contains(it.deliveryCondition, ignoreCase = true)
                }
                if (rule != null) return ProactiveDeliveryPlan(defaults, rule, thought.id)
            }
            return ProactiveDeliveryPlan(defaults)
        }
    }
}

internal fun proactiveDeliveryTarget(
    sessionId: String,
    outcomeId: String,
    messageId: String?,
): MuseNotificationTarget = if (messageId?.startsWith("proactive-inbox:") == true) {
    MuseNotificationTarget.ProactiveInbox(outcomeId)
} else {
    MuseNotificationTarget.ProactiveOutcome(sessionId, outcomeId)
}
