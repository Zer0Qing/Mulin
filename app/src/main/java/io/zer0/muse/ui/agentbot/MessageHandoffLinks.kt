package io.zer0.muse.ui.agentbot

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.zer0.common.ProcessWriteGate
import io.zer0.muse.R
import io.zer0.muse.data.SettingsRepository
import io.zer0.muse.data.agentbot.AgentBotRepository
import io.zer0.muse.data.agentbot.HandoffDestination
import io.zer0.muse.data.session.SessionRepository
import io.zer0.muse.ui.common.feedback.MuseDialog
import io.zer0.muse.ui.common.form.MuseTextAction
import kotlinx.coroutines.flow.map
import org.koin.compose.koinInject

@Composable
internal fun rememberHandoffLinks(sourceSessionId: String?): Map<String, List<HandoffDestination>> {
    if (sourceSessionId.isNullOrBlank()) return emptyMap()
    val tasks: AgentBotRepository = koinInject()
    val sessions: SessionRepository = koinInject()
    val settings: SettingsRepository = koinInject()
    val ledger = tasks.handoffs ?: return emptyMap()
    val space by settings.currentSpaceIdFlow.collectAsStateWithLifecycle(initialValue = null)
    val restore by ProcessWriteGate.restoreChanges.collectAsStateWithLifecycle()
    if (space == null || ProcessWriteGate.restoring) return emptyMap()
    return key(sourceSessionId, space, restore) {
        val flow = remember(ledger, sessions) {
            ledger.observe(sourceSessionId).map { rows ->
                buildMap {
                    for ((rawId, destinations) in rows) {
                        val id = sessions.handoffDisplayId(rawId)
                        put(id, destinations.filter { it.origin.spaceId == space })
                    }
                }
            }
        }
        val links by flow.collectAsStateWithLifecycle(initialValue = emptyMap())
        links
    }
}

@Composable
internal fun MessageHandoffLink(links: List<HandoffDestination>, onOpen: (HandoffDestination) -> Unit) {
    if (links.isEmpty()) return
    val single = links.singleOrNull()
    var choosing by remember(links) { mutableStateOf(false) }
    MuseTextAction(
        text = if (single == null) stringResource(R.string.agent_screen_open_task) else handoffLabel(single),
        onClick = { if (single != null) onOpen(single) else choosing = true },
    )
    if (choosing) {
        MuseDialog(
            onDismissRequest = { choosing = false },
            title = stringResource(R.string.agent_screen_open_task),
            onDismiss = { choosing = false },
            content = {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    links.forEach { link ->
                        MuseTextAction(
                            text = handoffLabel(link),
                            onClick = {
                                choosing = false
                                onOpen(link)
                            },
                        )
                    }
                }
            },
        )
    }
}

@Composable
private fun handoffLabel(link: HandoffDestination): String {
    val label = when {
        link.approvedReceiptId != null -> stringResource(R.string.delegation_reply_open_result)
        link.status != null -> agentStatusLabel(link.status)
        link.proposalId != null -> stringResource(R.string.mu317_newplan_view)
        else -> stringResource(R.string.hana_handoff_source)
    }
    return listOf(link.assistantName, label).filter(String::isNotBlank).joinToString(" · ")
}
