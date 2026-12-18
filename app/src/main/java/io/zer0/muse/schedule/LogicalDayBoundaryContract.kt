package io.zer0.muse.schedule

import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter

/** Subsystems that share the unified logical-day boundary rule. */
enum class DayBoundaryConsumer {
    DAILY_BRIEFING,
    MEMORY_GROUPING,
    DAILY_FEED,
}

/**
 * Unified logical-day boundary policy shared across daily briefings, memory grouping, and daily feed.
 *
 * When [endOfDayHour]:[endOfDayMinute] is non-zero (for example `04:00`), timestamps occurring after
 * midnight but strictly before the cutoff belong to the previous calendar date so late-night work
 * stays grouped with the same logical day.
 */
data class DayBoundaryPolicy(
    val endOfDayHour: Int = 0,
    val endOfDayMinute: Int = 0,
) {
    init {
        require(endOfDayHour in 0..23) { "endOfDayHour must be in 0..23" }
        require(endOfDayMinute in 0..59) { "endOfDayMinute must be in 0..59" }
    }

    val cutoffTime: LocalTime
        get() = LocalTime.of(endOfDayHour, endOfDayMinute)

    /** Resolves the logical [LocalDate] for [epochMs] in [zoneId]. */
    fun logicalDateFor(epochMs: Long, zoneId: ZoneId): LocalDate {
        val localDateTime = Instant.ofEpochMilli(epochMs).atZone(zoneId)
        val date = localDateTime.toLocalDate()
        return if (localDateTime.toLocalTime().isBefore(cutoffTime)) {
            date.minusDays(1)
        } else {
            date
        }
    }

    /** Stable ISO logical-day key (`YYYY-MM-DD`) shared across briefing, memory, and daily feed. */
    fun logicalDayKey(epochMs: Long, zoneId: ZoneId): String =
        logicalDateFor(epochMs, zoneId).toString()

    /**
     * Groups arbitrary timestamped records by logical day using this boundary policy so all
     * consumers observe identical day buckets.
     */
    fun <T> groupByLogicalDay(
        items: List<T>,
        zoneId: ZoneId,
        epochMsSelector: (T) -> Long,
    ): Map<LocalDate, List<T>> = items.groupBy { item ->
        logicalDateFor(epochMsSelector(item), zoneId)
    }

    /**
     * Builds a concrete preview showing how timestamps around the configured cutoff are assigned
     * to logical days across all affected consumers.
     */
    fun buildGroupingPreview(
        referenceDate: LocalDate,
        zoneId: ZoneId,
    ): DayBoundaryPreview {
        val nextDay = referenceDate.plusDays(1)
        val samples = ArrayList<BoundaryPreviewSample>()

        val lateEvening = ZonedDateTime.of(referenceDate, LocalTime.of(23, 30), zoneId)
        samples.add(previewSample("深夜（午夜前）", lateEvening, zoneId))

        if (cutoffTime.isAfter(LocalTime.MIDNIGHT)) {
            val beforeCutoffTime = cutoffTime.minusMinutes(1)
            val nightShift = ZonedDateTime.of(nextDay, beforeCutoffTime, zoneId)
            samples.add(previewSample("跨午夜（截止前 1 分钟）", nightShift, zoneId))
        }

        val exactCutoff = ZonedDateTime.of(nextDay, cutoffTime, zoneId)
        samples.add(previewSample("新一天起点", exactCutoff, zoneId))

        val morning = ZonedDateTime.of(nextDay, LocalTime.of(9, 0), zoneId)
        if (morning.isAfter(exactCutoff)) {
            samples.add(previewSample("次日上午", morning, zoneId))
        }

        return DayBoundaryPreview(
            policy = this,
            referenceDate = referenceDate,
            zoneId = zoneId,
            affectedConsumers = DayBoundaryConsumer.entries.toSet(),
            samples = samples,
        )
    }

    private fun previewSample(
        label: String,
        zonedDateTime: ZonedDateTime,
        zoneId: ZoneId,
    ): BoundaryPreviewSample {
        val assigned = logicalDateFor(zonedDateTime.toInstant().toEpochMilli(), zoneId)
        return BoundaryPreviewSample(
            label = label,
            localDateTimeText = zonedDateTime.format(PREVIEW_FORMATTER),
            assignedLogicalDate = assigned,
            isBeforeCutoff = zonedDateTime.toLocalTime().isBefore(cutoffTime),
        )
    }

    companion object {
        private val PREVIEW_FORMATTER: DateTimeFormatter =
            DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm")
    }
}

/** Single preview entry explaining how a concrete local timestamp maps to a logical day. */
data class BoundaryPreviewSample(
    val label: String,
    val localDateTimeText: String,
    val assignedLogicalDate: LocalDate,
    val isBeforeCutoff: Boolean,
)

/** Preview summary of a [DayBoundaryPolicy] and the subsystems that adopt it together. */
data class DayBoundaryPreview(
    val policy: DayBoundaryPolicy,
    val referenceDate: LocalDate,
    val zoneId: ZoneId,
    val affectedConsumers: Set<DayBoundaryConsumer>,
    val samples: List<BoundaryPreviewSample>,
)

/**
 * Historical daily report retaining its original [generatedZoneId] so timezone switches or DST
 * transitions never alter its historical attribution or generate duplicate reports.
 */
data class HistoricalDailyReport(
    val reportId: String,
    val logicalDate: LocalDate,
    val generatedZoneId: String,
    val generatedAtMs: Long,
    val boundaryPolicy: DayBoundaryPolicy,
    val title: String,
) {
    init {
        require(reportId.isNotBlank()) { "reportId must not be blank" }
        require(generatedZoneId.isNotBlank()) { "generatedZoneId must not be blank" }
    }
}

/** Why an existing historical daily report is reused rather than regenerated. */
enum class ReportReuseReason {
    SAME_LOGICAL_DAY_ALREADY_EXISTS,
    PRESERVED_FROM_ORIGINAL_TIMEZONE,
}

/** Decision returned before generating a daily report for a target instant. */
sealed interface ReportGenerationDecision {
    data class ReuseExisting(
        val existing: HistoricalDailyReport,
        val reason: ReportReuseReason,
    ) : ReportGenerationDecision

    data class GenerateNew(
        val logicalDate: LocalDate,
        val zoneId: String,
    ) : ReportGenerationDecision
}

/** Quiet-hours interval supporting both daytime and midnight-wrapping spans (e.g. 22:00–08:00). */
data class QuietHoursWindow(
    val enabled: Boolean,
    val startHour: Int,
    val startMinute: Int = 0,
    val endHour: Int,
    val endMinute: Int = 0,
) {
    init {
        require(startHour in 0..23) { "startHour must be in 0..23" }
        require(startMinute in 0..59) { "startMinute must be in 0..59" }
        require(endHour in 0..23) { "endHour must be in 0..23" }
        require(endMinute in 0..59) { "endMinute must be in 0..59" }
    }

    val startTime: LocalTime
        get() = LocalTime.of(startHour, startMinute)

    val endTime: LocalTime
        get() = LocalTime.of(endHour, endMinute)

    /** Returns true when [time] falls within the quiet-hours interval. */
    fun contains(time: LocalTime): Boolean {
        if (!enabled || startTime == endTime) return false
        return if (startTime.isBefore(endTime)) {
            !time.isBefore(startTime) && time.isBefore(endTime)
        } else {
            !time.isBefore(startTime) || time.isBefore(endTime)
        }
    }

    /** Computes the next wall-clock instant when quiet hours end for a candidate time inside them. */
    fun nextEndAfter(candidate: ZonedDateTime): ZonedDateTime {
        val date = candidate.toLocalDate()
        val endToday = ZonedDateTime.of(date, endTime, candidate.zone)
        return if (endToday.isAfter(candidate)) {
            endToday
        } else {
            ZonedDateTime.of(date.plusDays(1), endTime, candidate.zone)
        }
    }
}

/**
 * Independent controls separating silent home-feed updates from intrusive system notifications.
 */
data class DailyFeedDeliveryConfig(
    val scheduleEnabled: Boolean,
    val updateHomeFeed: Boolean,
    val sendSystemNotification: Boolean,
    val scheduledTime: LocalTime,
    val quietHours: QuietHoursWindow? = null,
)

/** Explains why a scheduled daily delivery or notification is deferred or disabled. */
enum class DeliveryDeferredReason {
    SCHEDULE_DISABLED,
    ALL_OUTPUTS_DISABLED,
    HOME_FEED_ONLY_NO_NOTIFICATION,
    QUIET_HOURS_ACTIVE,
}

/** Planned outcome of the next daily feed / notification cycle. */
data class DailyDeliveryPlan(
    val willUpdateHomeFeed: Boolean,
    val willSendSystemNotification: Boolean,
    val nextRunAtMs: Long?,
    val notificationDeferredUntilMs: Long?,
    val nextRunLogicalDate: LocalDate?,
    val deferredReason: DeliveryDeferredReason?,
    val explanation: String,
    val historicalReportsPreserved: Boolean = true,
)

/**
 * Contract helpers for historical daily report timezone preservation and separated home-feed vs
 * system-notification scheduling.
 */
object LogicalDayBoundaryContract {

    /**
     * Checks whether a daily report already covers the target logical day, preserving original
     * [HistoricalDailyReport.generatedZoneId] across timezone switches and DST transitions.
     */
    fun resolveReportGeneration(
        targetEpochMs: Long,
        currentZoneId: ZoneId,
        policy: DayBoundaryPolicy,
        existingReports: List<HistoricalDailyReport>,
    ): ReportGenerationDecision {
        val targetLogicalDate = policy.logicalDateFor(targetEpochMs, currentZoneId)
        val sameLogicalDay = existingReports
            .filter { it.logicalDate == targetLogicalDate }
            .minByOrNull { it.generatedAtMs }

        if (sameLogicalDay != null) {
            val reason = if (sameLogicalDay.generatedZoneId == currentZoneId.id) {
                ReportReuseReason.SAME_LOGICAL_DAY_ALREADY_EXISTS
            } else {
                ReportReuseReason.PRESERVED_FROM_ORIGINAL_TIMEZONE
            }
            return ReportGenerationDecision.ReuseExisting(
                existing = sameLogicalDay,
                reason = reason,
            )
        }

        return ReportGenerationDecision.GenerateNew(
            logicalDate = targetLogicalDate,
            zoneId = currentZoneId.id,
        )
    }

    /**
     * Deduplicates historical reports by logical date, keeping the earliest generated record and
     * its original [HistoricalDailyReport.generatedZoneId].
     */
    fun deduplicateHistoricalReports(
        reports: List<HistoricalDailyReport>,
    ): List<HistoricalDailyReport> = reports
        .groupBy { it.logicalDate }
        .values
        .mapNotNull { bucket -> bucket.minByOrNull { it.generatedAtMs } }
        .sortedBy { it.logicalDate }

    /**
     * Computes the next daily delivery plan while keeping [DailyFeedDeliveryConfig.updateHomeFeed]
     * and [DailyFeedDeliveryConfig.sendSystemNotification] cleanly decoupled.
     */
    fun planNextDailyDelivery(
        nowEpochMs: Long,
        zoneId: ZoneId,
        config: DailyFeedDeliveryConfig,
        policy: DayBoundaryPolicy,
    ): DailyDeliveryPlan {
        if (!config.scheduleEnabled) {
            return DailyDeliveryPlan(
                willUpdateHomeFeed = false,
                willSendSystemNotification = false,
                nextRunAtMs = null,
                notificationDeferredUntilMs = null,
                nextRunLogicalDate = null,
                deferredReason = DeliveryDeferredReason.SCHEDULE_DISABLED,
                explanation = "自动整理已停用，不再安排下次运行；历史日报仍可正常查看。",
                historicalReportsPreserved = true,
            )
        }

        if (!config.updateHomeFeed && !config.sendSystemNotification) {
            return DailyDeliveryPlan(
                willUpdateHomeFeed = false,
                willSendSystemNotification = false,
                nextRunAtMs = null,
                notificationDeferredUntilMs = null,
                nextRunLogicalDate = null,
                deferredReason = DeliveryDeferredReason.ALL_OUTPUTS_DISABLED,
                explanation = "首页更新与系统通知均已关闭，本次不安排运行；历史日报仍保留。",
                historicalReportsPreserved = true,
            )
        }

        val nowZdt = Instant.ofEpochMilli(nowEpochMs).atZone(zoneId)
        val candidateToday = ZonedDateTime.of(nowZdt.toLocalDate(), config.scheduledTime, zoneId)
        val candidateRun = if (candidateToday.isAfter(nowZdt)) {
            candidateToday
        } else {
            ZonedDateTime.of(nowZdt.toLocalDate().plusDays(1), config.scheduledTime, zoneId)
        }
        val candidateMs = candidateRun.toInstant().toEpochMilli()
        val logicalDate = policy.logicalDateFor(candidateMs, zoneId)
        val inQuietHours = config.quietHours?.contains(candidateRun.toLocalTime()) == true

        if (!config.sendSystemNotification) {
            return DailyDeliveryPlan(
                willUpdateHomeFeed = true,
                willSendSystemNotification = false,
                nextRunAtMs = candidateMs,
                notificationDeferredUntilMs = null,
                nextRunLogicalDate = logicalDate,
                deferredReason = DeliveryDeferredReason.HOME_FEED_ONLY_NO_NOTIFICATION,
                explanation = "下次将在 ${candidateRun.toLocalTime()} 仅静默更新首页信息流，不发送系统通知。",
                historicalReportsPreserved = true,
            )
        }

        if (inQuietHours) {
            val quietWindow = config.quietHours
            val deferredUntil = quietWindow?.nextEndAfter(candidateRun) ?: candidateRun
            val deferredMs = deferredUntil.toInstant().toEpochMilli()
            val explanation = if (config.updateHomeFeed) {
                "处于免打扰时段：首页信息流按时更新，系统通知推迟至 ${deferredUntil.toLocalTime()} 发送。"
            } else {
                "处于免打扰时段：系统通知已推迟至 ${deferredUntil.toLocalTime()} 发送。"
            }
            return DailyDeliveryPlan(
                willUpdateHomeFeed = config.updateHomeFeed,
                willSendSystemNotification = false,
                nextRunAtMs = if (config.updateHomeFeed) candidateMs else deferredMs,
                notificationDeferredUntilMs = deferredMs,
                nextRunLogicalDate = logicalDate,
                deferredReason = DeliveryDeferredReason.QUIET_HOURS_ACTIVE,
                explanation = explanation,
                historicalReportsPreserved = true,
            )
        }

        val explanation = if (config.updateHomeFeed) {
            "下次将在 ${candidateRun.toLocalTime()} 更新首页信息流并发送系统通知。"
        } else {
            "下次将在 ${candidateRun.toLocalTime()} 仅发送系统通知，不改动首页信息流。"
        }
        return DailyDeliveryPlan(
            willUpdateHomeFeed = config.updateHomeFeed,
            willSendSystemNotification = true,
            nextRunAtMs = candidateMs,
            notificationDeferredUntilMs = null,
            nextRunLogicalDate = logicalDate,
            deferredReason = null,
            explanation = explanation,
            historicalReportsPreserved = true,
        )
    }
}

/** Kind of resource linked to a cross-session goal. */
enum class GoalResourceKind {
    SESSION,
    MATERIAL,
}

/** Per-item authorization status governing whether a linked resource can be read by a goal. */
enum class ResourceAuthorizationStatus {
    AUTHORIZED,
    PENDING,
    REVOKED,
}

/** A single authorized or restricted edge binding a session or material to a goal. */
data class GoalResourceLink(
    val linkId: String,
    val goalId: String,
    val resourceId: String,
    val kind: GoalResourceKind,
    val displayTitle: String,
    val authorization: ResourceAuthorizationStatus,
    val linkedAtMs: Long,
)

/** Goal metadata paired with its linked sessions and materials. */
data class LinkedGoalRecord(
    val goalId: String,
    val title: String,
    val links: List<GoalResourceLink>,
)

/** Reference to an underlying conversation session stored independently of goals. */
data class OriginalSessionRef(
    val sessionId: String,
    val title: String,
)

/** Reference to an underlying material/attachment stored independently of goals. */
data class OriginalMaterialRef(
    val materialId: String,
    val title: String,
    val path: String,
)

/** Accessible vs excluded links for a goal after enforcing per-item authorization. */
data class GoalAccessibleResources(
    val goalId: String,
    val authorizedSessions: List<GoalResourceLink>,
    val authorizedMaterials: List<GoalResourceLink>,
    val excludedLinks: List<GoalResourceLink>,
)

/** Auditable summary returned when deleting a goal, confirming underlying sessions survive intact. */
data class GoalDeletionOutcome(
    val deletedGoalId: String,
    val removedLinkCount: Int,
    val preservedSessionIds: Set<String>,
    val preservedMaterialIds: Set<String>,
)

/**
 * Cross-session goal and material link aggregator.
 *
 * Links are lightweight edges with per-item authorization; renaming, unbinding, revoking, or
 * deleting a goal never deletes the underlying original sessions or materials.
 */
class GoalResourceLinks {

    private data class LinkKey(
        val goalId: String,
        val resourceId: String,
        val kind: GoalResourceKind,
    )

    private val originalSessions = LinkedHashMap<String, OriginalSessionRef>()
    private val originalMaterials = LinkedHashMap<String, OriginalMaterialRef>()
    private val goalTitles = LinkedHashMap<String, String>()
    private val linksByKey = LinkedHashMap<LinkKey, GoalResourceLink>()

    fun registerOriginalSession(session: OriginalSessionRef) {
        require(session.sessionId.isNotBlank()) { "sessionId must not be blank" }
        originalSessions[session.sessionId] = session
    }

    fun registerOriginalMaterial(material: OriginalMaterialRef) {
        require(material.materialId.isNotBlank()) { "materialId must not be blank" }
        originalMaterials[material.materialId] = material
    }

    fun createGoal(goalId: String, title: String): LinkedGoalRecord {
        require(goalId.isNotBlank()) { "goalId must not be blank" }
        require(title.isNotBlank()) { "title must not be blank" }
        goalTitles[goalId] = title.trim()
        return LinkedGoalRecord(
            goalId = goalId,
            title = title.trim(),
            links = linksForGoal(goalId),
        )
    }

    /** Renames a goal while preserving all linked session and material references unchanged. */
    fun renameGoal(goalId: String, newTitle: String): LinkedGoalRecord? {
        require(newTitle.isNotBlank()) { "newTitle must not be blank" }
        if (goalId !in goalTitles) return null
        goalTitles[goalId] = newTitle.trim()
        return getGoal(goalId)
    }

    /** Links a session or material to [goalId] with explicit per-item authorization. */
    fun linkResource(
        goalId: String,
        resourceId: String,
        kind: GoalResourceKind,
        displayTitle: String,
        authorization: ResourceAuthorizationStatus = ResourceAuthorizationStatus.AUTHORIZED,
        linkedAtMs: Long = 0L,
    ): GoalResourceLink {
        require(goalId in goalTitles) { "Goal does not exist: $goalId" }
        require(resourceId.isNotBlank()) { "resourceId must not be blank" }
        val key = LinkKey(goalId = goalId, resourceId = resourceId, kind = kind)
        val link = GoalResourceLink(
            linkId = "${goalId}:${kind.name.lowercase()}:$resourceId",
            goalId = goalId,
            resourceId = resourceId,
            kind = kind,
            displayTitle = displayTitle.trim().ifEmpty { resourceId },
            authorization = authorization,
            linkedAtMs = linkedAtMs,
        )
        linksByKey[key] = link
        return link
    }

    /** Updates authorization for a single linked item without affecting sibling links. */
    fun updateAuthorization(
        goalId: String,
        resourceId: String,
        kind: GoalResourceKind,
        authorization: ResourceAuthorizationStatus,
    ): Boolean {
        val key = LinkKey(goalId = goalId, resourceId = resourceId, kind = kind)
        val existing = linksByKey[key] ?: return false
        linksByKey[key] = existing.copy(authorization = authorization)
        return true
    }

    /** Unbinds a single session or material from [goalId]; original records are never deleted. */
    fun unbindResource(
        goalId: String,
        resourceId: String,
        kind: GoalResourceKind,
    ): Boolean {
        val key = LinkKey(goalId = goalId, resourceId = resourceId, kind = kind)
        return linksByKey.remove(key) != null
    }

    /**
     * Deletes [goalId] and its link edges only. Original sessions and materials remain preserved
     * and accessible in their own stores.
     */
    fun deleteGoal(goalId: String): GoalDeletionOutcome? {
        if (goalTitles.remove(goalId) == null) return null
        val removed = ArrayList<GoalResourceLink>()
        val iterator = linksByKey.entries.iterator()
        while (iterator.hasNext()) {
            val entry = iterator.next()
            if (entry.key.goalId == goalId) {
                removed.add(entry.value)
                iterator.remove()
            }
        }
        val preservedSessions = removed
            .filter { it.kind == GoalResourceKind.SESSION && it.resourceId in originalSessions }
            .mapTo(LinkedHashSet()) { it.resourceId }
        val preservedMaterials = removed
            .filter { it.kind == GoalResourceKind.MATERIAL && it.resourceId in originalMaterials }
            .mapTo(LinkedHashSet()) { it.resourceId }

        return GoalDeletionOutcome(
            deletedGoalId = goalId,
            removedLinkCount = removed.size,
            preservedSessionIds = preservedSessions,
            preservedMaterialIds = preservedMaterials,
        )
    }

    /** Returns only authorized sessions and materials for [goalId], isolating pending/revoked items. */
    fun accessibleResources(goalId: String): GoalAccessibleResources {
        val allLinks = linksForGoal(goalId)
        val authorizedSessions = ArrayList<GoalResourceLink>()
        val authorizedMaterials = ArrayList<GoalResourceLink>()
        val excluded = ArrayList<GoalResourceLink>()

        allLinks.forEach { link ->
            when (link.authorization) {
                ResourceAuthorizationStatus.AUTHORIZED -> when (link.kind) {
                    GoalResourceKind.SESSION -> authorizedSessions.add(link)
                    GoalResourceKind.MATERIAL -> authorizedMaterials.add(link)
                }

                ResourceAuthorizationStatus.PENDING,
                ResourceAuthorizationStatus.REVOKED,
                -> excluded.add(link)
            }
        }

        return GoalAccessibleResources(
            goalId = goalId,
            authorizedSessions = authorizedSessions,
            authorizedMaterials = authorizedMaterials,
            excludedLinks = excluded,
        )
    }

    fun getGoal(goalId: String): LinkedGoalRecord? {
        val title = goalTitles[goalId] ?: return null
        return LinkedGoalRecord(
            goalId = goalId,
            title = title,
            links = linksForGoal(goalId),
        )
    }

    fun isOriginalSessionPresent(sessionId: String): Boolean = sessionId in originalSessions

    fun isOriginalMaterialPresent(materialId: String): Boolean = materialId in originalMaterials

    private fun linksForGoal(goalId: String): List<GoalResourceLink> =
        linksByKey.values.filter { it.goalId == goalId }
}
