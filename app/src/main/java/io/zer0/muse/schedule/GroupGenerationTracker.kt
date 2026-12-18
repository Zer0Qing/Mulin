package io.zer0.muse.schedule

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update

enum class GroupRoundPhase { RUNNING, PAUSE_REQUESTED, PAUSED, SKIP_REQUESTED }

enum class GroupMeetingAction { VOTE, SUMMARY }

internal enum class GroupMeetingIssue {
    BUSY,
    UNAVAILABLE,
    RESTORING,
    NO_MEMBERS,
    NO_PUBLIC_MESSAGES,
    VOTE_FAILED,
    SUMMARY_FAILED,
}

internal data class GroupGenerationProgress(
    val chatId: String,
    val sessionId: String,
    val currentSpeakerId: String? = null,
    val upcomingSpeakerNames: List<String> = emptyList(),
    val roundPhase: GroupRoundPhase? = null,
    val stopping: Boolean = false,
    val meetingAction: GroupMeetingAction? = null,
    val whisper: Boolean = false,
)

internal class GroupGenerationTracker {
    private val mutableRuns = MutableStateFlow<Map<String, GroupGenerationProgress>>(emptyMap())
    val runs = mutableRuns.asStateFlow()

    fun start(id: String, chatId: String, sessionId: String, meetingAction: GroupMeetingAction? = null, whisper: Boolean = false) {
        val progress = GroupGenerationProgress(chatId, sessionId, meetingAction = meetingAction, whisper = whisper)
        mutableRuns.update { it + (id to progress) }
    }

    fun finish(id: String) {
        mutableRuns.update { it - id }
    }

    fun speaker(id: String, assistantId: String) = update(id) { it.copy(currentSpeakerId = assistantId) }

    fun prepareRound(id: String, names: List<String>) = update(id) {
        it.copy(upcomingSpeakerNames = names, roundPhase = GroupRoundPhase.RUNNING)
    }

    fun pause(id: String) = update(id) {
        if (it.roundPhase == GroupRoundPhase.RUNNING && it.upcomingSpeakerNames.isNotEmpty()) {
            it.copy(roundPhase = GroupRoundPhase.PAUSE_REQUESTED)
        } else {
            it
        }
    }

    fun resume(id: String) = update(id) {
        if (it.roundPhase == GroupRoundPhase.PAUSED || it.roundPhase == GroupRoundPhase.PAUSE_REQUESTED) {
            it.copy(roundPhase = GroupRoundPhase.RUNNING)
        } else {
            it
        }
    }

    fun skip(id: String) = update(id) {
        if (it.roundPhase != null && it.upcomingSpeakerNames.isNotEmpty()) {
            it.copy(roundPhase = GroupRoundPhase.SKIP_REQUESTED)
        } else {
            it
        }
    }

    fun stop(id: String) {
        mutableRuns.update { runs ->
            val run = runs[id] ?: return@update runs
            runs + (id to run.copy(stopping = true))
        }
    }

    suspend fun beginMember(id: String, assistantId: String, remainingNames: List<String>): Boolean {
        while (true) {
            val snapshot = mutableRuns.value
            val run = snapshot[id] ?: return false
            if (run.stopping || run.roundPhase == GroupRoundPhase.SKIP_REQUESTED) return false
            if (run.roundPhase == GroupRoundPhase.PAUSE_REQUESTED || run.roundPhase == GroupRoundPhase.PAUSED) {
                val paused = run.copy(roundPhase = GroupRoundPhase.PAUSED, currentSpeakerId = null)
                if (mutableRuns.compareAndSet(snapshot, snapshot + (id to paused))) {
                    mutableRuns.first { it[id]?.takeUnless(GroupGenerationProgress::stopping)?.roundPhase != GroupRoundPhase.PAUSED }
                }
            } else {
                val next = run.copy(currentSpeakerId = assistantId, upcomingSpeakerNames = remainingNames)
                if (mutableRuns.compareAndSet(snapshot, snapshot + (id to next))) return true
            }
        }
    }

    private fun update(id: String, change: (GroupGenerationProgress) -> GroupGenerationProgress) {
        mutableRuns.update mutate@{ runs ->
            val run = runs[id]?.takeUnless(GroupGenerationProgress::stopping) ?: return@mutate runs
            runs + (id to change(run))
        }
    }
}
