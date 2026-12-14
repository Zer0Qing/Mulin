package io.zer0.muse.ui.agentbot

import android.content.Intent
import android.net.Uri
import android.text.format.DateFormat
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import io.zer0.muse.R
import io.zer0.muse.data.SettingsRepository
import io.zer0.muse.data.agentbot.BotLiveFeatures
import io.zer0.muse.data.agentbot.BotLiveWorkClick
import io.zer0.muse.data.agentbot.BotLiveWorkFence
import io.zer0.muse.data.agentbot.BotLiveWorkGate
import io.zer0.muse.data.agentbot.BotLiveWorkHandoff
import io.zer0.muse.data.agentbot.BotLiveWorkQuery
import io.zer0.muse.data.agentbot.BotLiveWorkResearch
import io.zer0.muse.data.agentbot.BotLiveWorkSearch
import io.zer0.muse.data.agentbot.BotLiveWorkSearchProvider
import io.zer0.muse.data.agentbot.botLiveWorkAttempt
import io.zer0.muse.data.agentbot.botLiveWorkProvider
import io.zer0.muse.data.agentbot.openBotLiveWorkEditor
import io.zer0.muse.ui.common.feedback.MuseDialog
import io.zer0.muse.ui.theme.MuseSpacing
import java.util.Date
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import org.koin.compose.koinInject
import org.koin.core.qualifier.named

@Composable
internal fun BotLiveWorkSearchPanel(
    fence: BotLiveWorkFence,
    gate: BotLiveWorkGate,
    settings: SettingsRepository,
    provider: BotLiveWorkSearchProvider?,
    enabled: Boolean,
) {
    val context = LocalContext.current
    val client: OkHttpClient = koinInject(qualifier = named("webSearch"))
    val search = remember(client) { BotLiveWorkSearch(client) }
    val scope = rememberCoroutineScope()
    var site by remember { mutableStateOf("") }
    var keywords by remember { mutableStateOf("") }
    var result by remember { mutableStateOf<BotLiveWorkResearch?>(null) }
    var notice by remember { mutableStateOf<Int?>(null) }
    var pending by remember(enabled, provider) { mutableStateOf<BotLiveWorkClick<BotLiveWorkQuery>?>(null) }
    var worker by remember { mutableStateOf<Job?>(null) }
    var notes by remember { mutableStateOf("") }
    var draft by remember { mutableStateOf<String?>(null) }
    val active = remember(enabled, provider) { AtomicBoolean(enabled) }
    DisposableEffect(active) {
        onDispose {
            active.set(false)
            worker?.cancel()
        }
    }
    LaunchedEffect(active) {
        if (notice == R.string.bot_live_work_search_wait && !active.get()) notice = R.string.bot_live_work_locked
    }
    fun searchAllowed(): Boolean = active.get() && gate.locallyEnabled() && BotLiveFeatures.web(fence.binding.botId)

    Column(verticalArrangement = Arrangement.spacedBy(MuseSpacing.xs)) {
        if (enabled && provider != null) {
            BotLiveWorkField(R.string.bot_live_work_site, site, worker?.isActive != true, "bot_live_work_site") {
                site = it.take(255)
            }
            BotLiveWorkField(R.string.bot_live_work_keywords, keywords, worker?.isActive != true, "bot_live_work_keywords") {
                keywords = it.take(280)
            }
            BotLiveWorkButton(
                stringResource(R.string.bot_live_work_review_search),
                "bot_live_work_review_search",
                site.isNotBlank() && keywords.isNotBlank() && worker?.isActive != true,
            ) {
                val query = BotLiveWorkQuery.from(provider, site, keywords)
                notice = if (query == null) R.string.bot_live_work_bad_query else null
                pending = query?.let { BotLiveWorkClick(fence, it) }
            }
        }
        notice?.let { BotLiveWorkNote(it) }
        result?.let { research ->
            val date = Date(research.queriedAt)
            Ui106BotDeskSurface {
                Column(
                    Modifier.padding(MuseSpacing.md),
                    verticalArrangement = Arrangement.spacedBy(MuseSpacing.xs),
                ) {
                    BotLiveWorkText(
                        stringResource(
                            R.string.bot_live_work_search_evidence,
                            research.query.host,
                            research.query.keywords,
                            DateFormat.getDateFormat(context).format(date),
                            DateFormat.getTimeFormat(context).format(date),
                        ),
                    )
                    BotLiveWorkNote(R.string.bot_live_work_index_only)
                }
            }
            research.sources.forEachIndexed { index, source ->
                SelectionContainer {
                    Column(verticalArrangement = Arrangement.spacedBy(MuseSpacing.xs)) {
                        Text(source.title, Modifier.semantics { heading() }, style = MaterialTheme.typography.titleSmall)
                        BotLiveWorkText(source.url)
                        if (source.excerpt.isNotBlank()) BotLiveWorkText(source.excerpt)
                    }
                }
                if (enabled) {
                    BotLiveWorkButton(
                        stringResource(R.string.bot_live_work_open_source),
                        "bot_live_work_open_source_$index",
                        true,
                    ) {
                        scope.launch {
                            val valid = botLiveWorkAttempt({ false }) { gate.current() && searchAllowed() }
                            notice = when {
                                !valid -> R.string.bot_live_work_locked
                                openBotLiveWorkEditor(
                                    context, Intent(Intent.ACTION_VIEW, Uri.parse(source.url)).addCategory(Intent.CATEGORY_BROWSABLE),
                                ) == BotLiveWorkHandoff.NO_EDITOR -> R.string.bot_live_work_no_editor
                                else -> null
                            }
                        }
                    }
                }
            }
            if (research.sources.isNotEmpty()) {
                BotLiveWorkField(R.string.bot_live_work_notes, notes, enabled, "bot_live_work_notes", singleLine = false) {
                    notes = it.take(3_000)
                    draft = null
                }
                if (enabled) {
                    BotLiveWorkButton(
                        stringResource(R.string.bot_live_work_prepare),
                        "bot_live_work_prepare_research",
                        true,
                    ) {
                        val text = notes.trim()
                        scope.launch {
                            if (botLiveWorkAttempt({ false }) { gate.current() && searchAllowed() }) {
                                draft = text
                            } else {
                                notice = R.string.bot_live_work_locked
                            }
                        }
                    }
                }
                draft?.let { text ->
                    BotLiveWorkNote(R.string.bot_live_work_draft_preview)
                    SelectionContainer {
                        Column(verticalArrangement = Arrangement.spacedBy(MuseSpacing.xs)) {
                            if (text.isNotBlank()) BotLiveWorkText(text)
                            research.sources.forEach { source -> BotLiveWorkText(source.url) }
                        }
                    }
                }
            }
        }
    }

    pending?.takeIf { enabled }?.let { confirmation ->
        val query = confirmation.value
        MuseDialog(
            title = stringResource(R.string.bot_live_work_search_confirm),
            onDismissRequest = { pending = null },
            content = {
                BotLiveWorkText(stringResource(R.string.bot_live_work_search_disclosure, query.provider.host))
                BotLiveWorkText(query.scopedQuery)
            },
            confirmText = stringResource(R.string.bot_live_work_run_search),
            confirmModifier = Modifier.testTag("bot_live_work_confirm_search"),
            onConfirm = confirm@{
                if (pending !== confirmation) return@confirm
                pending = null
                result = null
                draft = null
                notes = ""
                notice = R.string.bot_live_work_search_wait
                worker = scope.launch {
                    notice = botLiveWorkAttempt({ R.string.bot_live_work_search_failed }) {
                        var outcome: Int? = R.string.bot_live_work_locked
                        gate.useClick(confirmation) { approved ->
                            val latest = settings.webSearchConfigFlow.first()
                            if (!searchAllowed() || !gate.current()) return@useClick
                            if (latest.botLiveWorkProvider() != approved.provider) {
                                outcome = R.string.bot_live_work_connect
                                return@useClick
                            }
                            val evidence = search.search(approved, latest, ::searchAllowed)
                            if (!gate.current() || !searchAllowed()) return@useClick
                            result = evidence?.takeIf { it.sources.isNotEmpty() }
                            outcome = when {
                                evidence == null -> R.string.bot_live_work_search_failed
                                evidence.sources.isEmpty() -> R.string.bot_live_work_no_sources
                                else -> null
                            }
                        }
                        outcome
                    }
                }
            },
        )
    }
}
