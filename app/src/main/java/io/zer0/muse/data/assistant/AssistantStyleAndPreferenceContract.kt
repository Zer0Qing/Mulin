package io.zer0.muse.data.assistant

import java.security.MessageDigest
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.temporal.TemporalAdjusters

/** Audience scope used to separate private one-on-one instructions from public profiles. */
enum class ConversationAudience {
    MAIN_PRIVATE_CHAT,
    GROUP_CHAT,
    EXTERNAL_CHANNEL,
}

/** Identifies which persona instruction layer contributed to an effective prompt. */
enum class PersonaLayerKind {
    PUBLIC_PROFILE,
    SHARED,
    PRIVATE_INSTRUCTION,
    PRIVATE_NOTES,
    USER_AUTHORED_OVERRIDES,
}

/**
 * Separated persona layers for an assistant.
 *
 * Group chats and external channels only ever read [publicProfileInstruction]; private notes,
 * private instructions, and personal overrides stay restricted to [ConversationAudience.MAIN_PRIVATE_CHAT].
 */
data class AssistantPersonaLayers(
    val assistantId: String,
    val publicProfileInstruction: String,
    val sharedInstruction: String = "",
    val privateInstruction: String = "",
    val privateNotes: List<String> = emptyList(),
    val userAuthoredOverrides: String = "",
) {
    init {
        require(assistantId.isNotBlank()) { "assistantId must not be blank" }
    }
}

/** Resolved effective persona text together with an auditable breakdown of included layers. */
data class EffectivePersonaResolution(
    val audience: ConversationAudience,
    val effectiveInstruction: String,
    val includedLayers: Set<PersonaLayerKind>,
    val excludedPrivateCount: Int,
    val scopeSummary: String,
)

/** Preset speaking styles previewable offline without touching saved settings or tool rights. */
enum class SpeakingStylePreset {
    BALANCED,
    CONCISE_DIRECT,
    WARM_COMPANION,
    STRUCTURED_ANALYST,
}

/**
 * Assistant working reply language policy, kept strictly independent of the application UI locale
 * when [Fixed] is selected.
 */
sealed interface AssistantWorkingLanguage {
    data object FollowUserMessage : AssistantWorkingLanguage
    data object FollowAppUiLocale : AssistantWorkingLanguage
    data class Fixed(val languageTag: String) : AssistantWorkingLanguage {
        init {
            require(languageTag.isNotBlank()) { "Fixed languageTag must not be blank" }
        }
    }
}

/** Snapshot of an assistant's tool execution and approval permissions. */
data class ToolPermissionSnapshot(
    val allowedTools: Set<String> = emptySet(),
    val requireApprovalTools: Set<String> = emptySet(),
)

/**
 * Assistant speaking-style and working-language configuration.
 *
 * Switching [stylePreset] or [workingLanguage] preserves [userAuthoredProfileOverride] and
 * [toolPermissions] untouched.
 */
data class AssistantReplyStyleConfig(
    val assistantId: String,
    val stylePreset: SpeakingStylePreset = SpeakingStylePreset.BALANCED,
    val workingLanguage: AssistantWorkingLanguage = AssistantWorkingLanguage.FollowUserMessage,
    val userAuthoredProfileOverride: String = "",
    val toolPermissions: ToolPermissionSnapshot = ToolPermissionSnapshot(),
) {
    init {
        require(assistantId.isNotBlank()) { "assistantId must not be blank" }
    }
}

/** Offline static preview output that leaves persisted assistant configuration unchanged. */
data class StylePreviewResult(
    val candidatePreset: SpeakingStylePreset,
    val resolvedWorkingLanguageTag: String,
    val appUiLocale: String,
    val sampleUserPrompt: String,
    val sampleAssistantReply: String,
    val persistedConfig: AssistantReplyStyleConfig,
    val isOfflineStaticSample: Boolean = true,
)

/** Origin of a chat preference rule for auditability in preference lists. */
enum class PreferenceRuleSource {
    USER_EXPLICIT,
    ASSISTANT_SUGGESTED,
}

/** Scoped chat preference rule owned by a specific assistant. */
data class ChatPreferenceRule(
    val ruleId: String,
    val assistantId: String,
    val text: String,
    val source: PreferenceRuleSource,
    val enabled: Boolean,
    val persisted: Boolean,
)

/** Recurrence pattern for reminders promoted from explicit preference text. */
enum class ReminderRecurrence {
    ONCE,
    DAILY,
    WEEKLY,
}

/**
 * Reviewable reminder draft derived from an explicit preference rule.
 *
 * [draftId] and the eventual committed reminder ID are always distinct from [sourcePreferenceId]
 * so the schedule and the preference rule can be inspected, paused, or removed independently.
 */
data class PreferenceReminderDraft(
    val draftId: String,
    val sourcePreferenceId: String,
    val assistantId: String,
    val preferenceText: String,
    val reminderAction: String,
    val recurrence: ReminderRecurrence,
    val dayOfWeek: DayOfWeek?,
    val triggerTime: LocalTime,
    val zoneId: String,
    val dedupeKey: String,
    val needsTimeConfirmation: Boolean,
)

/** Whether the source preference rule stays active or is archived after scheduling succeeds. */
enum class SourcePreferencePostAction {
    KEEP_PREFERENCE,
    ARCHIVE_PREFERENCE,
}

/** Persisted reminder created from a promoted preference draft. */
data class CommittedReminderRecord(
    val reminderId: String,
    val dedupeKey: String,
    val sourcePreferenceId: String,
    val assistantId: String,
    val draft: PreferenceReminderDraft,
    val preferenceCleanupCompleted: Boolean,
)

/** Result of confirming or declining a preference-to-reminder promotion. */
sealed interface PromotionCommitResult {
    data class Created(val record: CommittedReminderRecord) : PromotionCommitResult
    data class AlreadyCommitted(
        val record: CommittedReminderRecord,
        val cleanupRetried: Boolean,
    ) : PromotionCommitResult
    data class Declined(val preservedPreferenceId: String) : PromotionCommitResult
    data class Failed(
        val reason: String,
        val partialRecord: CommittedReminderRecord?,
    ) : PromotionCommitResult
}

/** Storage boundary enabling atomic idempotency checks and partial-failure recovery testing. */
interface ReminderPromotionStore {
    fun findByDedupeKey(dedupeKey: String): CommittedReminderRecord?
    fun insertReminder(record: CommittedReminderRecord): Boolean
    fun archivePreference(preferenceId: String): Boolean
    fun markCleanupCompleted(dedupeKey: String, completed: Boolean)
    fun isPreferenceActive(preferenceId: String): Boolean
    fun listCommittedReminders(): List<CommittedReminderRecord>
}

/** Deterministic in-memory store for preference-to-reminder promotion workflows and unit tests. */
class InMemoryReminderPromotionStore(
    initialActivePreferenceIds: Set<String> = emptySet(),
    private var failArchiveAttemptsRemaining: Int = 0,
) : ReminderPromotionStore {

    private val activePreferences = LinkedHashSet<String>(initialActivePreferenceIds)
    private val remindersByDedupeKey = LinkedHashMap<String, CommittedReminderRecord>()

    fun registerPreference(preferenceId: String) {
        activePreferences.add(preferenceId)
    }

    override fun findByDedupeKey(dedupeKey: String): CommittedReminderRecord? =
        remindersByDedupeKey[dedupeKey]

    override fun insertReminder(record: CommittedReminderRecord): Boolean {
        if (record.dedupeKey in remindersByDedupeKey) return false
        remindersByDedupeKey[record.dedupeKey] = record
        return true
    }

    override fun archivePreference(preferenceId: String): Boolean {
        if (failArchiveAttemptsRemaining > 0) {
            failArchiveAttemptsRemaining -= 1
            return false
        }
        activePreferences.remove(preferenceId)
        return true
    }

    override fun markCleanupCompleted(dedupeKey: String, completed: Boolean) {
        val existing = remindersByDedupeKey[dedupeKey] ?: return
        remindersByDedupeKey[dedupeKey] = existing.copy(preferenceCleanupCompleted = completed)
    }

    override fun isPreferenceActive(preferenceId: String): Boolean =
        preferenceId in activePreferences

    override fun listCommittedReminders(): List<CommittedReminderRecord> =
        remindersByDedupeKey.values.toList()
}

/**
 * Pure domain contract covering audience-scoped persona resolution, offline speaking-style
 * previews, independent assistant working-language selection, and preference-to-reminder promotion.
 */
object AssistantStyleAndPreferenceContract {

    /**
     * Resolves effective persona instructions for [audience].
     *
     * Main private chat combines public, shared, private instructions, private notes, and user
     * overrides. Group chats and external channels receive ONLY [AssistantPersonaLayers.publicProfileInstruction]
     * so private instructions and notes never leak outside 1-on-1 chat.
     */
    fun resolveEffectivePersona(
        layers: AssistantPersonaLayers,
        audience: ConversationAudience,
    ): EffectivePersonaResolution = when (audience) {
        ConversationAudience.MAIN_PRIVATE_CHAT -> {
            val included = LinkedHashSet<PersonaLayerKind>()
            val blocks = ArrayList<String>()

            layers.publicProfileInstruction.trim().takeIf { it.isNotEmpty() }?.let {
                included.add(PersonaLayerKind.PUBLIC_PROFILE)
                blocks.add(it)
            }
            layers.sharedInstruction.trim().takeIf { it.isNotEmpty() }?.let {
                included.add(PersonaLayerKind.SHARED)
                blocks.add(it)
            }
            layers.privateInstruction.trim().takeIf { it.isNotEmpty() }?.let {
                included.add(PersonaLayerKind.PRIVATE_INSTRUCTION)
                blocks.add(it)
            }
            val cleanedNotes = layers.privateNotes.map { it.trim() }.filter { it.isNotEmpty() }
            if (cleanedNotes.isNotEmpty()) {
                included.add(PersonaLayerKind.PRIVATE_NOTES)
                blocks.add(cleanedNotes.joinToString("\n"))
            }
            layers.userAuthoredOverrides.trim().takeIf { it.isNotEmpty() }?.let {
                included.add(PersonaLayerKind.USER_AUTHORED_OVERRIDES)
                blocks.add(it)
            }

            EffectivePersonaResolution(
                audience = audience,
                effectiveInstruction = blocks.joinToString("\n\n"),
                includedLayers = included,
                excludedPrivateCount = 0,
                scopeSummary = "主私聊：包含公开简介、共享设定与私人指令",
            )
        }

        ConversationAudience.GROUP_CHAT,
        ConversationAudience.EXTERNAL_CHANNEL,
        -> {
            val publicOnly = layers.publicProfileInstruction.trim()
            val included = if (publicOnly.isNotEmpty()) {
                setOf(PersonaLayerKind.PUBLIC_PROFILE)
            } else {
                emptySet()
            }
            var excluded = 0
            if (layers.sharedInstruction.isNotBlank()) excluded += 1
            if (layers.privateInstruction.isNotBlank()) excluded += 1
            excluded += layers.privateNotes.count { it.isNotBlank() }
            if (layers.userAuthoredOverrides.isNotBlank()) excluded += 1

            val scopeLabel = when (audience) {
                ConversationAudience.GROUP_CHAT -> "群聊：仅使用公开简介，已隔离私人指令与备注"
                ConversationAudience.EXTERNAL_CHANNEL -> "外部渠道：仅使用公开简介，已隔离私人指令与备注"
                ConversationAudience.MAIN_PRIVATE_CHAT -> "主私聊"
            }

            EffectivePersonaResolution(
                audience = audience,
                effectiveInstruction = publicOnly,
                includedLayers = included,
                excludedPrivateCount = excluded,
                scopeSummary = scopeLabel,
            )
        }
    }

    /**
     * Resolves the effective reply language tag independently of [appUiLocale] when the assistant
     * is configured with [AssistantWorkingLanguage.Fixed].
     */
    fun resolveWorkingLanguageTag(
        workingLanguage: AssistantWorkingLanguage,
        appUiLocale: String,
        detectedUserMessageLanguage: String? = null,
    ): String = when (workingLanguage) {
        is AssistantWorkingLanguage.Fixed -> normalizeLanguageTag(workingLanguage.languageTag)
        AssistantWorkingLanguage.FollowAppUiLocale -> normalizeLanguageTag(appUiLocale).ifEmpty { "zh-cn" }
        AssistantWorkingLanguage.FollowUserMessage -> {
            val detected = detectedUserMessageLanguage?.let(::normalizeLanguageTag).orEmpty()
            detected.ifEmpty { normalizeLanguageTag(appUiLocale).ifEmpty { "zh-cn" } }
        }
    }

    /**
     * Produces an offline static speaking-style preview without mutating or persisting
     * [currentConfig] or altering tool permissions.
     */
    fun previewSpeakingStyle(
        currentConfig: AssistantReplyStyleConfig,
        candidatePreset: SpeakingStylePreset,
        appUiLocale: String,
        candidateWorkingLanguage: AssistantWorkingLanguage = currentConfig.workingLanguage,
    ): StylePreviewResult {
        val resolvedLang = resolveWorkingLanguageTag(
            workingLanguage = candidateWorkingLanguage,
            appUiLocale = appUiLocale,
        )
        val useEnglish = resolvedLang.startsWith("en")
        val prompt = if (useEnglish) {
            "Can you summarize what I should focus on before Friday?"
        } else {
            "帮我理一下周五之前最该先处理哪几件事？"
        }
        val reply = sampleReplyFor(candidatePreset, useEnglish)
        return StylePreviewResult(
            candidatePreset = candidatePreset,
            resolvedWorkingLanguageTag = resolvedLang,
            appUiLocale = normalizeLanguageTag(appUiLocale).ifEmpty { "zh-cn" },
            sampleUserPrompt = prompt,
            sampleAssistantReply = reply,
            persistedConfig = currentConfig,
            isOfflineStaticSample = true,
        )
    }

    /**
     * Applies a speaking-style or working-language change while keeping
     * [AssistantReplyStyleConfig.userAuthoredProfileOverride] and
     * [AssistantReplyStyleConfig.toolPermissions] strictly intact.
     */
    fun applySpeakingStyleSwitch(
        currentConfig: AssistantReplyStyleConfig,
        newPreset: SpeakingStylePreset,
        newWorkingLanguage: AssistantWorkingLanguage = currentConfig.workingLanguage,
    ): AssistantReplyStyleConfig = currentConfig.copy(
        stylePreset = newPreset,
        workingLanguage = newWorkingLanguage,
        userAuthoredProfileOverride = currentConfig.userAuthoredProfileOverride,
        toolPermissions = currentConfig.toolPermissions,
    )

    /**
     * Returns only persisted and enabled preference rules belonging to [assistantId].
     * Unsaved drafts and disabled items are never treated as active instructions.
     */
    fun activePersistedPreferences(
        rules: List<ChatPreferenceRule>,
        assistantId: String,
    ): List<ChatPreferenceRule> = rules.filter { rule ->
        rule.assistantId == assistantId && rule.persisted && rule.enabled && rule.text.isNotBlank()
    }

    private fun sampleReplyFor(
        preset: SpeakingStylePreset,
        useEnglish: Boolean,
    ): String = when (preset) {
        SpeakingStylePreset.BALANCED -> if (useEnglish) {
            "Start with the release checklist today, confirm the design review tomorrow morning, and leave routine cleanup for Thursday afternoon."
        } else {
            "先完成今天的发布核对，明早确认设计评审，常规清理留到周四下午处理即可。"
        }

        SpeakingStylePreset.CONCISE_DIRECT -> if (useEnglish) {
            "1. Finish release checklist.\n2. Confirm design review.\n3. Clean up backlog Thursday."
        } else {
            "1. 完成发布核对\n2. 确认设计评审\n3. 周四收尾杂项"
        }

        SpeakingStylePreset.WARM_COMPANION -> if (useEnglish) {
            "Take it one step at a time—let's knock out the release checklist first so the rest of the week feels much lighter."
        } else {
            "别着急，我们先一起把发布核对搞定，后面几天的安排就会轻松很多。"
        }

        SpeakingStylePreset.STRUCTURED_ANALYST -> if (useEnglish) {
            "Priority breakdown:\n- P0: Release checklist (blocks shipping)\n- P1: Design review sign-off\n- P2: Backlog cleanup"
        } else {
            "优先级拆解：\n- P0：发布核对（阻塞发版）\n- P1：设计评审确认\n- P2：常规清理事项"
        }
    }

    private fun normalizeLanguageTag(raw: String): String =
        raw.trim().replace('_', '-').lowercase()
}

/**
 * Promotes explicit scheduling-oriented preference text into a reviewable reminder draft and
 * commits it with an idempotent single-commit guard.
 */
object PreferenceReminderPromotion {

    private val explicitClockRegex = Regex("""(?<!\d)([01]?\d|2[0-3])[:：]([0-5]\d)(?!\d)""")
    private val chineseHourRegex = Regex("""(早上|上午|中午|下午|晚上)?([01]?\d|2[0-3])点(半|([0-5]?\d)分?)?""")
    private val timeFormatter: DateTimeFormatter = DateTimeFormatter.ofPattern("HH:mm")

    /**
     * Parses explicit preference text into a reviewable [PreferenceReminderDraft].
     *
     * Returns `null` when [preferenceText] expresses an ordinary preference without reminder or
     * recurring-schedule intent.
     */
    fun createDraftFromPreference(
        sourcePreferenceId: String,
        assistantId: String,
        preferenceText: String,
        zoneId: String,
        defaultTriggerTime: LocalTime = LocalTime.of(9, 0),
    ): PreferenceReminderDraft? {
        require(sourcePreferenceId.isNotBlank()) { "sourcePreferenceId must not be blank" }
        require(assistantId.isNotBlank()) { "assistantId must not be blank" }
        require(zoneId.isNotBlank()) { "zoneId must not be blank" }

        val cleaned = preferenceText.trim()
        if (cleaned.isEmpty()) return null

        val lowered = cleaned.lowercase()
        val hasReminderCue = listOf("提醒", "闹钟", "定时", "叫我", "remind", "reminder", "notify", "schedule")
            .any { cue -> lowered.contains(cue) }
        val dayOfWeek = parseDayOfWeek(lowered)
        val hasDailyCue = lowered.contains("每天") || lowered.contains("每日") || lowered.contains("every day") || lowered.contains("daily")
        val hasWeeklyCue = dayOfWeek != null && (
            lowered.contains("每周") || lowered.contains("每逢") || lowered.contains("every ") || hasReminderCue
            )

        if (!hasReminderCue && !hasDailyCue && !hasWeeklyCue) {
            return null
        }

        val recurrence = when {
            dayOfWeek != null && (lowered.contains("每周") || lowered.contains("every ") || lowered.contains("weekly")) ->
                ReminderRecurrence.WEEKLY
            hasDailyCue -> ReminderRecurrence.DAILY
            dayOfWeek != null -> ReminderRecurrence.WEEKLY
            else -> ReminderRecurrence.ONCE
        }

        val parsedTime = parseTriggerTime(cleaned)
        val effectiveTime = parsedTime ?: defaultTriggerTime
        val needsConfirmation = parsedTime == null
        val normalizedAction = cleaned.replace(Regex("""\s+"""), " ")
        val dedupeKey = computeDedupeKey(
            assistantId = assistantId,
            sourcePreferenceId = sourcePreferenceId,
            recurrence = recurrence,
            dayOfWeek = if (recurrence == ReminderRecurrence.WEEKLY) dayOfWeek else null,
            triggerTime = effectiveTime,
            reminderAction = normalizedAction,
        )

        return PreferenceReminderDraft(
            draftId = "draft_${dedupeKey.take(16)}",
            sourcePreferenceId = sourcePreferenceId,
            assistantId = assistantId,
            preferenceText = cleaned,
            reminderAction = normalizedAction,
            recurrence = recurrence,
            dayOfWeek = if (recurrence == ReminderRecurrence.WEEKLY) dayOfWeek else null,
            triggerTime = effectiveTime,
            zoneId = zoneId.trim(),
            dedupeKey = dedupeKey,
            needsTimeConfirmation = needsConfirmation,
        )
    }

    /** Updates draft timing after user review and recomputes the deterministic [PreferenceReminderDraft.dedupeKey]. */
    fun updateDraftSchedule(
        draft: PreferenceReminderDraft,
        recurrence: ReminderRecurrence = draft.recurrence,
        dayOfWeek: DayOfWeek? = draft.dayOfWeek,
        triggerTime: LocalTime = draft.triggerTime,
        zoneId: String = draft.zoneId,
    ): PreferenceReminderDraft {
        val effectiveDay = if (recurrence == ReminderRecurrence.WEEKLY) dayOfWeek else null
        val dedupeKey = computeDedupeKey(
            assistantId = draft.assistantId,
            sourcePreferenceId = draft.sourcePreferenceId,
            recurrence = recurrence,
            dayOfWeek = effectiveDay,
            triggerTime = triggerTime,
            reminderAction = draft.reminderAction,
        )
        return draft.copy(
            draftId = "draft_${dedupeKey.take(16)}",
            recurrence = recurrence,
            dayOfWeek = effectiveDay,
            triggerTime = triggerTime,
            zoneId = zoneId.trim(),
            dedupeKey = dedupeKey,
            needsTimeConfirmation = false,
        )
    }

    /**
     * Computes a deterministic deduplication key independent of transient wall-clock time or
     * timezone changes so cross-timezone duplicate proposals and retries converge on one record.
     */
    fun computeDedupeKey(
        assistantId: String,
        sourcePreferenceId: String,
        recurrence: ReminderRecurrence,
        dayOfWeek: DayOfWeek?,
        triggerTime: LocalTime,
        reminderAction: String,
    ): String {
        val canonical = listOf(
            assistantId.trim().lowercase(),
            sourcePreferenceId.trim().lowercase(),
            recurrence.name,
            dayOfWeek?.name ?: "NONE",
            triggerTime.format(timeFormatter),
            reminderAction.trim().lowercase().replace(Regex("""\s+"""), " "),
        ).joinToString("|")
        return sha256Hex(canonical)
    }

    /**
     * 下一次具体触发时间（epoch millis），按 [displayZoneId] 重新计算：
     * 设备跨时区后以当前显示时区的本地钟面时间重显下一次，而不是沿用旧时区的绝对时刻。
     */
    fun nextOccurrenceMillis(
        draft: PreferenceReminderDraft,
        afterMillis: Long,
        displayZoneId: String = draft.zoneId,
    ): Long? {
        val zone = runCatching { ZoneId.of(displayZoneId) }.getOrElse { ZoneId.systemDefault() }
        val after = Instant.ofEpochMilli(afterMillis).atZone(zone)
        val candidate = when (draft.recurrence) {
            ReminderRecurrence.ONCE, ReminderRecurrence.DAILY -> {
                var at = after.toLocalDate().atTime(draft.triggerTime).atZone(zone)
                if (!at.toInstant().isAfter(after.toInstant())) at = at.plusDays(1)
                at
            }
            ReminderRecurrence.WEEKLY -> {
                val day = draft.dayOfWeek ?: after.dayOfWeek
                var at = after.toLocalDate().with(TemporalAdjusters.nextOrSame(day))
                    .atTime(draft.triggerTime).atZone(zone)
                if (!at.toInstant().isAfter(after.toInstant())) at = at.plusWeeks(1)
                at
            }
        }
        return candidate.toInstant().toEpochMilli()
    }

    /** 原偏好去留的提示文案：保留原偏好 / 转为提醒后归档。 */
    fun sourcePreferencePostActionOf(keepOriginal: Boolean): SourcePreferencePostAction =
        if (keepOriginal) SourcePreferencePostAction.KEEP_PREFERENCE else SourcePreferencePostAction.ARCHIVE_PREFERENCE

    /**
     * Commits a reviewed draft under an idempotent single-commit guard.
     *
     * - When [userApproved] is false, no schedule is created and the ordinary preference remains intact.
     * - When a previous attempt inserted the reminder but failed during optional preference cleanup,
     *   retrying reuses the existing reminder by [PreferenceReminderDraft.dedupeKey] and never creates
     *   a duplicate schedule.
     */
    fun commitDraft(
        draft: PreferenceReminderDraft,
        userApproved: Boolean,
        postAction: SourcePreferencePostAction = SourcePreferencePostAction.KEEP_PREFERENCE,
        store: ReminderPromotionStore,
    ): PromotionCommitResult {
        if (!userApproved) {
            return PromotionCommitResult.Declined(preservedPreferenceId = draft.sourcePreferenceId)
        }
        if (draft.needsTimeConfirmation) {
            return PromotionCommitResult.Failed(
                reason = "时间尚未确认，未创建提醒（例如“周五早点叫我”需先写明具体时间）",
                partialRecord = null,
            )
        }

        val existing = store.findByDedupeKey(draft.dedupeKey)
        if (existing != null) {
            if (postAction == SourcePreferencePostAction.ARCHIVE_PREFERENCE && !existing.preferenceCleanupCompleted) {
                val archived = store.archivePreference(draft.sourcePreferenceId)
                return if (archived) {
                    store.markCleanupCompleted(draft.dedupeKey, completed = true)
                    val updated = existing.copy(preferenceCleanupCompleted = true)
                    PromotionCommitResult.AlreadyCommitted(record = updated, cleanupRetried = true)
                } else {
                    PromotionCommitResult.Failed(
                        reason = "原偏好归档失败，已保留唯一提醒避免重复创建",
                        partialRecord = existing,
                    )
                }
            }
            return PromotionCommitResult.AlreadyCommitted(record = existing, cleanupRetried = false)
        }

        val reminderId = "rem_${draft.dedupeKey.take(16)}"
        val initialCleanupDone = postAction == SourcePreferencePostAction.KEEP_PREFERENCE
        val candidate = CommittedReminderRecord(
            reminderId = reminderId,
            dedupeKey = draft.dedupeKey,
            sourcePreferenceId = draft.sourcePreferenceId,
            assistantId = draft.assistantId,
            draft = draft,
            preferenceCleanupCompleted = initialCleanupDone,
        )

        val inserted = store.insertReminder(candidate)
        if (!inserted) {
            val concurrent = store.findByDedupeKey(draft.dedupeKey)
            return if (concurrent != null) {
                PromotionCommitResult.AlreadyCommitted(record = concurrent, cleanupRetried = false)
            } else {
                PromotionCommitResult.Failed(
                    reason = "无法写入提醒记录",
                    partialRecord = null,
                )
            }
        }

        return when (postAction) {
            SourcePreferencePostAction.KEEP_PREFERENCE ->
                PromotionCommitResult.Created(record = candidate)

            SourcePreferencePostAction.ARCHIVE_PREFERENCE -> {
                val archived = store.archivePreference(draft.sourcePreferenceId)
                if (archived) {
                    store.markCleanupCompleted(draft.dedupeKey, completed = true)
                    PromotionCommitResult.Created(
                        record = candidate.copy(preferenceCleanupCompleted = true),
                    )
                } else {
                    PromotionCommitResult.Failed(
                        reason = "提醒已创建，但原偏好归档失败，可安全重试而不会重复建提醒",
                        partialRecord = candidate,
                    )
                }
            }
        }
    }

    private fun parseDayOfWeek(lowered: String): DayOfWeek? = when {
        lowered.contains("周一") || lowered.contains("星期一") || lowered.contains("monday") -> DayOfWeek.MONDAY
        lowered.contains("周二") || lowered.contains("星期二") || lowered.contains("tuesday") -> DayOfWeek.TUESDAY
        lowered.contains("周三") || lowered.contains("星期三") || lowered.contains("wednesday") -> DayOfWeek.WEDNESDAY
        lowered.contains("周四") || lowered.contains("星期四") || lowered.contains("thursday") -> DayOfWeek.THURSDAY
        lowered.contains("周五") || lowered.contains("星期五") || lowered.contains("friday") -> DayOfWeek.FRIDAY
        lowered.contains("周六") || lowered.contains("星期六") || lowered.contains("saturday") -> DayOfWeek.SATURDAY
        lowered.contains("周日") || lowered.contains("周天") || lowered.contains("星期日") || lowered.contains("星期天") || lowered.contains("sunday") -> DayOfWeek.SUNDAY
        else -> null
    }

    private fun parseTriggerTime(text: String): LocalTime? {
        explicitClockRegex.find(text)?.let { match ->
            val hour = match.groupValues[1].toIntOrNull() ?: return null
            val minute = match.groupValues[2].toIntOrNull() ?: return null
            if (hour in 0..23 && minute in 0..59) {
                return LocalTime.of(hour, minute)
            }
        }
        chineseHourRegex.find(text)?.let { match ->
            val period = match.groupValues[1]
            val rawHour = match.groupValues[2].toIntOrNull() ?: return null
            val minutePart = match.groupValues[3]
            val explicitMinute = match.groupValues[4].toIntOrNull()
            val minute = when {
                minutePart == "半" -> 30
                explicitMinute != null -> explicitMinute
                else -> 0
            }
            val adjustedHour = when (period) {
                "下午", "晚上" -> if (rawHour in 1..11) rawHour + 12 else rawHour
                "中午" -> if (rawHour in 1..11) rawHour + 12 else rawHour
                else -> rawHour
            }
            if (adjustedHour in 0..23 && minute in 0..59) {
                return LocalTime.of(adjustedHour, minute)
            }
        }
        return null
    }

    private fun sha256Hex(input: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(input.toByteArray(Charsets.UTF_8))
        return buildString(digest.size * 2) {
            digest.forEach { byte ->
                val value = byte.toInt() and 0xFF
                append(HEX_CHARS[value ushr 4])
                append(HEX_CHARS[value and 0x0F])
            }
        }
    }

    private val HEX_CHARS = charArrayOf(
        '0', '1', '2', '3', '4', '5', '6', '7',
        '8', '9', 'a', 'b', 'c', 'd', 'e', 'f',
    )
}
