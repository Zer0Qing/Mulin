package io.zer0.muse.schedule

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.ZonedDateTime

class LogicalDayBoundaryContractTest {

    private fun epochMs(
        year: Int,
        month: Int,
        day: Int,
        hour: Int,
        minute: Int,
        zoneId: ZoneId,
    ): Long = ZonedDateTime.of(LocalDateTime.of(year, month, day, hour, minute), zoneId)
        .toInstant()
        .toEpochMilli()

    @Test
    fun `night shift entries after midnight before cutoff stay in previous logical day across all consumers`() {
        val zone = ZoneId.of("Asia/Shanghai")
        val policy = DayBoundaryPolicy(endOfDayHour = 4, endOfDayMinute = 0)

        val lateNight = epochMs(2026, 8, 8, 23, 30, zone)
        val afterMidnight = epochMs(2026, 8, 9, 1, 45, zone)
        val oneMinuteBeforeCutoff = epochMs(2026, 8, 9, 3, 59, zone)
        val exactCutoff = epochMs(2026, 8, 9, 4, 0, zone)

        assertEquals(LocalDate.of(2026, 8, 8), policy.logicalDateFor(lateNight, zone))
        assertEquals(LocalDate.of(2026, 8, 8), policy.logicalDateFor(afterMidnight, zone))
        assertEquals(LocalDate.of(2026, 8, 8), policy.logicalDateFor(oneMinuteBeforeCutoff, zone))
        assertEquals(LocalDate.of(2026, 8, 9), policy.logicalDateFor(exactCutoff, zone))

        val events = listOf(
            "briefing-late" to lateNight,
            "memory-night" to afterMidnight,
            "feed-next-day" to exactCutoff,
        )
        val grouped = policy.groupByLogicalDay(events, zone) { it.second }
        assertEquals(listOf("briefing-late", "memory-night"), grouped[LocalDate.of(2026, 8, 8)]?.map { it.first })
        assertEquals(listOf("feed-next-day"), grouped[LocalDate.of(2026, 8, 9)]?.map { it.first })

        val preview = policy.buildGroupingPreview(LocalDate.of(2026, 8, 8), zone)
        assertEquals(
            setOf(
                DayBoundaryConsumer.DAILY_BRIEFING,
                DayBoundaryConsumer.MEMORY_GROUPING,
                DayBoundaryConsumer.DAILY_FEED,
            ),
            preview.affectedConsumers,
        )
        assertTrue(preview.samples.any { it.isBeforeCutoff && it.assignedLogicalDate == LocalDate.of(2026, 8, 8) })
        assertTrue(preview.samples.any { !it.isBeforeCutoff && it.assignedLogicalDate == LocalDate.of(2026, 8, 9) })
    }

    @Test
    fun `dst spring forward and fall back transitions assign consistent logical dates without duplicates`() {
        val nyZone = ZoneId.of("America/New_York")
        val policy = DayBoundaryPolicy(endOfDayHour = 4, endOfDayMinute = 0)

        // Spring forward: 2026-03-08 skips 02:00..02:59
        val beforeJump = epochMs(2026, 3, 8, 1, 30, nyZone)
        val afterJump = epochMs(2026, 3, 8, 3, 30, nyZone)
        val newDayStart = epochMs(2026, 3, 8, 4, 0, nyZone)
        assertEquals(LocalDate.of(2026, 3, 7), policy.logicalDateFor(beforeJump, nyZone))
        assertEquals(LocalDate.of(2026, 3, 7), policy.logicalDateFor(afterJump, nyZone))
        assertEquals(LocalDate.of(2026, 3, 8), policy.logicalDateFor(newDayStart, nyZone))

        // Fall back: 2026-11-01 repeats 01:00..01:59 (EDT -04:00 then EST -05:00)
        val first130Edt = ZonedDateTime.ofLocal(
            LocalDateTime.of(2026, 11, 1, 1, 30),
            nyZone,
            ZoneOffset.ofHours(-4),
        ).toInstant().toEpochMilli()
        val second130Est = ZonedDateTime.ofLocal(
            LocalDateTime.of(2026, 11, 1, 1, 30),
            nyZone,
            ZoneOffset.ofHours(-5),
        ).toInstant().toEpochMilli()

        assertEquals(LocalDate.of(2026, 10, 31), policy.logicalDateFor(first130Edt, nyZone))
        assertEquals(LocalDate.of(2026, 10, 31), policy.logicalDateFor(second130Est, nyZone))

        val existing = HistoricalDailyReport(
            reportId = "rep-oct31",
            logicalDate = LocalDate.of(2026, 10, 31),
            generatedZoneId = nyZone.id,
            generatedAtMs = first130Edt,
            boundaryPolicy = policy,
            title = "Oct 31 Daily Report",
        )
        val decision = LogicalDayBoundaryContract.resolveReportGeneration(
            targetEpochMs = second130Est,
            currentZoneId = nyZone,
            policy = policy,
            existingReports = listOf(existing),
        )
        check(decision is ReportGenerationDecision.ReuseExisting)
        assertEquals(
            ReportReuseReason.SAME_LOGICAL_DAY_ALREADY_EXISTS,
            decision.reason,
        )
    }

    @Test
    fun `switching timezone preserves original generatedZoneId and never regenerates duplicate report`() {
        val shanghai = ZoneId.of("Asia/Shanghai")
        val losAngeles = ZoneId.of("America/Los_Angeles")
        val policy = DayBoundaryPolicy(endOfDayHour = 3, endOfDayMinute = 0)

        val generatedInShanghaiMs = epochMs(2026, 8, 8, 22, 0, shanghai)
        val existingReport = HistoricalDailyReport(
            reportId = "rep-2026-08-08",
            logicalDate = LocalDate.of(2026, 8, 8),
            generatedZoneId = shanghai.id,
            generatedAtMs = generatedInShanghaiMs,
            boundaryPolicy = policy,
            title = "2026-08-08 日报",
        )

        val laterInLosAngelesMs = epochMs(2026, 8, 8, 21, 0, losAngeles)
        val decision = LogicalDayBoundaryContract.resolveReportGeneration(
            targetEpochMs = laterInLosAngelesMs,
            currentZoneId = losAngeles,
            policy = policy,
            existingReports = listOf(existingReport),
        )

        check(decision is ReportGenerationDecision.ReuseExisting)
        assertEquals(ReportReuseReason.PRESERVED_FROM_ORIGINAL_TIMEZONE, decision.reason)
        assertEquals("Asia/Shanghai", decision.existing.generatedZoneId)

        val nextDayInLaMs = epochMs(2026, 8, 9, 21, 0, losAngeles)
        val nextDayDecision = LogicalDayBoundaryContract.resolveReportGeneration(
            targetEpochMs = nextDayInLaMs,
            currentZoneId = losAngeles,
            policy = policy,
            existingReports = listOf(existingReport),
        )
        assertEquals(
            ReportGenerationDecision.GenerateNew(LocalDate.of(2026, 8, 9), "America/Los_Angeles"),
            nextDayDecision,
        )

        val duplicate = existingReport.copy(
            reportId = "rep-dup",
            generatedZoneId = losAngeles.id,
            generatedAtMs = generatedInShanghaiMs + 60_000L,
        )
        val deduplicated = LogicalDayBoundaryContract.deduplicateHistoricalReports(listOf(duplicate, existingReport))
        assertEquals(1, deduplicated.size)
        assertEquals("Asia/Shanghai", deduplicated.first().generatedZoneId)
    }

    @Test
    fun `home feed update and system notification controls are decoupled and explain quiet hours or disablement`() {
        val zone = ZoneId.of("Asia/Shanghai")
        val policy = DayBoundaryPolicy(endOfDayHour = 4, endOfDayMinute = 0)
        val nowMs = epochMs(2026, 8, 8, 21, 0, zone)

        // 1. Update home feed only, no system notification
        val feedOnlyPlan = LogicalDayBoundaryContract.planNextDailyDelivery(
            nowEpochMs = nowMs,
            zoneId = zone,
            config = DailyFeedDeliveryConfig(
                scheduleEnabled = true,
                updateHomeFeed = true,
                sendSystemNotification = false,
                scheduledTime = LocalTime.of(21, 30),
            ),
            policy = policy,
        )
        assertTrue(feedOnlyPlan.willUpdateHomeFeed)
        assertFalse(feedOnlyPlan.willSendSystemNotification)
        assertEquals(DeliveryDeferredReason.HOME_FEED_ONLY_NO_NOTIFICATION, feedOnlyPlan.deferredReason)
        assertEquals(epochMs(2026, 8, 8, 21, 30, zone), feedOnlyPlan.nextRunAtMs)
        assertNull(feedOnlyPlan.notificationDeferredUntilMs)

        // 2. Both enabled, but scheduled time falls inside overnight quiet hours (22:00 - 08:00)
        val quietPlan = LogicalDayBoundaryContract.planNextDailyDelivery(
            nowEpochMs = nowMs,
            zoneId = zone,
            config = DailyFeedDeliveryConfig(
                scheduleEnabled = true,
                updateHomeFeed = true,
                sendSystemNotification = true,
                scheduledTime = LocalTime.of(23, 0),
                quietHours = QuietHoursWindow(enabled = true, startHour = 22, endHour = 8),
            ),
            policy = policy,
        )
        assertTrue(quietPlan.willUpdateHomeFeed)
        assertFalse(quietPlan.willSendSystemNotification)
        assertEquals(DeliveryDeferredReason.QUIET_HOURS_ACTIVE, quietPlan.deferredReason)
        assertEquals(epochMs(2026, 8, 8, 23, 0, zone), quietPlan.nextRunAtMs)
        assertEquals(epochMs(2026, 8, 9, 8, 0, zone), quietPlan.notificationDeferredUntilMs)
        assertTrue(quietPlan.explanation.contains("免打扰"))

        // 3. Schedule disabled preserves historical reports and explains why nothing is scheduled
        val disabledPlan = LogicalDayBoundaryContract.planNextDailyDelivery(
            nowEpochMs = nowMs,
            zoneId = zone,
            config = DailyFeedDeliveryConfig(
                scheduleEnabled = false,
                updateHomeFeed = true,
                sendSystemNotification = true,
                scheduledTime = LocalTime.of(21, 30),
            ),
            policy = policy,
        )
        assertFalse(disabledPlan.willUpdateHomeFeed)
        assertFalse(disabledPlan.willSendSystemNotification)
        assertNull(disabledPlan.nextRunAtMs)
        assertEquals(DeliveryDeferredReason.SCHEDULE_DISABLED, disabledPlan.deferredReason)
        assertTrue(disabledPlan.historicalReportsPreserved)
    }

    @Test
    fun `goal resource links enforce per-item authorization and never delete original sessions on unbind or goal deletion`() {
        val aggregator = GoalResourceLinks()
        aggregator.registerOriginalSession(OriginalSessionRef("s1", "架构讨论"))
        aggregator.registerOriginalSession(OriginalSessionRef("s2", "接口联调"))
        aggregator.registerOriginalSession(OriginalSessionRef("s3", "灰度复盘"))
        aggregator.registerOriginalMaterial(OriginalMaterialRef("mat1", "需求文档.md", "/docs/prd.md"))
        aggregator.registerOriginalMaterial(OriginalMaterialRef("mat2", "测试数据.csv", "/docs/data.csv"))

        aggregator.createGoal("goal-release", "准备下周发版")
        aggregator.linkResource("goal-release", "s1", GoalResourceKind.SESSION, "架构讨论")
        aggregator.linkResource("goal-release", "s2", GoalResourceKind.SESSION, "接口联调")
        aggregator.linkResource("goal-release", "s3", GoalResourceKind.SESSION, "灰度复盘")
        aggregator.linkResource("goal-release", "mat1", GoalResourceKind.MATERIAL, "需求文档.md")
        aggregator.linkResource("goal-release", "mat2", GoalResourceKind.MATERIAL, "测试数据.csv")

        // Renaming goal preserves all 5 links intact
        val renamed = aggregator.renameGoal("goal-release", "准备 2.8 发版")
        assertNotNull(renamed)
        assertEquals("准备 2.8 发版", renamed?.title)
        assertEquals(5, renamed?.links?.size)

        // Revoking one material excludes only that material
        assertTrue(
            aggregator.updateAuthorization(
                goalId = "goal-release",
                resourceId = "mat2",
                kind = GoalResourceKind.MATERIAL,
                authorization = ResourceAuthorizationStatus.REVOKED,
            ),
        )
        val afterRevoke = aggregator.accessibleResources("goal-release")
        assertEquals(listOf("s1", "s2", "s3"), afterRevoke.authorizedSessions.map { it.resourceId })
        assertEquals(listOf("mat1"), afterRevoke.authorizedMaterials.map { it.resourceId })
        assertEquals(listOf("mat2"), afterRevoke.excludedLinks.map { it.resourceId })

        // Unbinding one session removes only the edge, never the original session
        assertTrue(aggregator.unbindResource("goal-release", "s2", GoalResourceKind.SESSION))
        assertTrue(aggregator.isOriginalSessionPresent("s2"))
        assertEquals(listOf("s1", "s3"), aggregator.accessibleResources("goal-release").authorizedSessions.map { it.resourceId })

        // Deleting the goal removes all remaining edges while preserving every original session and material
        val outcome = aggregator.deleteGoal("goal-release")
        assertNotNull(outcome)
        assertEquals(4, outcome?.removedLinkCount)
        assertEquals(setOf("s1", "s3"), outcome?.preservedSessionIds)
        assertEquals(setOf("mat1", "mat2"), outcome?.preservedMaterialIds)
        assertNull(aggregator.getGoal("goal-release"))
        assertTrue(aggregator.isOriginalSessionPresent("s1"))
        assertTrue(aggregator.isOriginalSessionPresent("s2"))
        assertTrue(aggregator.isOriginalSessionPresent("s3"))
        assertTrue(aggregator.isOriginalMaterialPresent("mat1"))
        assertTrue(aggregator.isOriginalMaterialPresent("mat2"))
    }
}
