package io.zer0.muse.data.assistant

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.DayOfWeek
import java.time.LocalTime

class AssistantStyleAndPreferenceContractTest {

    private val sampleLayers = AssistantPersonaLayers(
        assistantId = "asst-1",
        publicProfileInstruction = "公开简介：负责项目协同与进度汇总。",
        sharedInstruction = "共享规范：先给结论再列要点。",
        privateInstruction = "私人指令：提醒我每天吃维生素。",
        privateNotes = listOf("私人备注：家门备用钥匙密码 9921", "私人备注：周四下午体检"),
        userAuthoredOverrides = "用户自写覆盖：称呼我为阿明。",
    )

    @Test
    fun `main private chat includes private and shared layers while group and external receive public only`() {
        val privateResult = AssistantStyleAndPreferenceContract.resolveEffectivePersona(
            layers = sampleLayers,
            audience = ConversationAudience.MAIN_PRIVATE_CHAT,
        )
        assertTrue(privateResult.effectiveInstruction.contains("公开简介"))
        assertTrue(privateResult.effectiveInstruction.contains("共享规范"))
        assertTrue(privateResult.effectiveInstruction.contains("私人指令"))
        assertTrue(privateResult.effectiveInstruction.contains("9921"))
        assertTrue(privateResult.effectiveInstruction.contains("称呼我为阿明"))
        assertEquals(0, privateResult.excludedPrivateCount)

        listOf(ConversationAudience.GROUP_CHAT, ConversationAudience.EXTERNAL_CHANNEL).forEach { audience ->
            val publicOnly = AssistantStyleAndPreferenceContract.resolveEffectivePersona(
                layers = sampleLayers,
                audience = audience,
            )
            assertEquals("公开简介：负责项目协同与进度汇总。", publicOnly.effectiveInstruction)
            assertEquals(setOf(PersonaLayerKind.PUBLIC_PROFILE), publicOnly.includedLayers)
            assertFalse(publicOnly.effectiveInstruction.contains("私人指令"))
            assertFalse(publicOnly.effectiveInstruction.contains("9921"))
            assertFalse(publicOnly.effectiveInstruction.contains("体检"))
            assertFalse(publicOnly.effectiveInstruction.contains("共享规范"))
            assertFalse(publicOnly.effectiveInstruction.contains("称呼我为阿明"))
            assertEquals(5, publicOnly.excludedPrivateCount)
        }
    }

    @Test
    fun `group or external channel with blank public profile returns empty instead of leaking private text`() {
        val privateOnlyLayers = sampleLayers.copy(publicProfileInstruction = "   ")
        val groupResult = AssistantStyleAndPreferenceContract.resolveEffectivePersona(
            layers = privateOnlyLayers,
            audience = ConversationAudience.GROUP_CHAT,
        )
        assertEquals("", groupResult.effectiveInstruction)
        assertTrue(groupResult.includedLayers.isEmpty())
    }

    @Test
    fun `offline speaking style preview never mutates config or tool permissions and decouples working language`() {
        val initialPermissions = ToolPermissionSnapshot(
            allowedTools = setOf("search_notes"),
            requireApprovalTools = setOf("send_email"),
        )
        val originalConfig = AssistantReplyStyleConfig(
            assistantId = "asst-1",
            stylePreset = SpeakingStylePreset.BALANCED,
            workingLanguage = AssistantWorkingLanguage.Fixed("en-US"),
            userAuthoredProfileOverride = "Keep replies grounded in project milestones.",
            toolPermissions = initialPermissions,
        )

        val preview = AssistantStyleAndPreferenceContract.previewSpeakingStyle(
            currentConfig = originalConfig,
            candidatePreset = SpeakingStylePreset.CONCISE_DIRECT,
            appUiLocale = "zh-CN",
        )

        assertTrue(preview.isOfflineStaticSample)
        assertEquals("en-us", preview.resolvedWorkingLanguageTag)
        assertEquals("zh-cn", preview.appUiLocale)
        assertTrue(preview.sampleAssistantReply.contains("Finish release checklist"))
        // Original persisted config remains completely untouched by previewing
        assertEquals(SpeakingStylePreset.BALANCED, preview.persistedConfig.stylePreset)
        assertEquals(initialPermissions, preview.persistedConfig.toolPermissions)
        assertEquals(originalConfig.userAuthoredProfileOverride, preview.persistedConfig.userAuthoredProfileOverride)

        // Switching style preserves user-authored profile overrides and tool permissions
        val switched = AssistantStyleAndPreferenceContract.applySpeakingStyleSwitch(
            currentConfig = originalConfig,
            newPreset = SpeakingStylePreset.STRUCTURED_ANALYST,
            newWorkingLanguage = AssistantWorkingLanguage.FollowUserMessage,
        )
        assertEquals(SpeakingStylePreset.STRUCTURED_ANALYST, switched.stylePreset)
        assertEquals(originalConfig.userAuthoredProfileOverride, switched.userAuthoredProfileOverride)
        assertEquals(initialPermissions, switched.toolPermissions)

        // Working language policy checks
        assertEquals(
            "ja-jp",
            AssistantStyleAndPreferenceContract.resolveWorkingLanguageTag(
                workingLanguage = AssistantWorkingLanguage.Fixed("ja_JP"),
                appUiLocale = "zh-CN",
                detectedUserMessageLanguage = "zh-CN",
            ),
        )
        assertEquals(
            "en",
            AssistantStyleAndPreferenceContract.resolveWorkingLanguageTag(
                workingLanguage = AssistantWorkingLanguage.FollowUserMessage,
                appUiLocale = "zh-CN",
                detectedUserMessageLanguage = "en",
            ),
        )
        assertEquals(
            "zh-cn",
            AssistantStyleAndPreferenceContract.resolveWorkingLanguageTag(
                workingLanguage = AssistantWorkingLanguage.FollowAppUiLocale,
                appUiLocale = "zh-CN",
                detectedUserMessageLanguage = "en",
            ),
        )
    }

    @Test
    fun `active preference list filters out unsaved disabled and other assistants rules`() {
        val rules = listOf(
            ChatPreferenceRule("r1", "asst-1", "先给结论", PreferenceRuleSource.USER_EXPLICIT, enabled = true, persisted = true),
            ChatPreferenceRule("r2", "asst-1", "未保存草稿", PreferenceRuleSource.ASSISTANT_SUGGESTED, enabled = true, persisted = false),
            ChatPreferenceRule("r3", "asst-1", "已停用偏好", PreferenceRuleSource.USER_EXPLICIT, enabled = false, persisted = true),
            ChatPreferenceRule("r4", "asst-2", "别的助手偏好", PreferenceRuleSource.USER_EXPLICIT, enabled = true, persisted = true),
        )

        val active = AssistantStyleAndPreferenceContract.activePersistedPreferences(rules, "asst-1")
        assertEquals(listOf("r1"), active.map { it.ruleId })
    }

    @Test
    fun `explicit recurring Friday preference promotes into deterministic draft with distinct identity`() {
        val draft = PreferenceReminderPromotion.createDraftFromPreference(
            sourcePreferenceId = "pref-friday-1",
            assistantId = "asst-1",
            preferenceText = "每周五 17:30 提醒我写周报",
            zoneId = "Asia/Shanghai",
        )
        assertNotNull(draft)
        val nonNullDraft = draft ?: error("expected non-null draft")
        assertEquals(ReminderRecurrence.WEEKLY, nonNullDraft.recurrence)
        assertEquals(DayOfWeek.FRIDAY, nonNullDraft.dayOfWeek)
        assertEquals(LocalTime.of(17, 30), nonNullDraft.triggerTime)
        assertFalse(nonNullDraft.needsTimeConfirmation)
        assertNotEquals(nonNullDraft.sourcePreferenceId, nonNullDraft.draftId)

        // Cross-timezone duplicate proposal produces the exact same deterministic dedupeKey
        val crossTzDraft = PreferenceReminderPromotion.createDraftFromPreference(
            sourcePreferenceId = "pref-friday-1",
            assistantId = "asst-1",
            preferenceText = "每周五 17:30 提醒我写周报",
            zoneId = "America/Los_Angeles",
        )
        assertNotNull(crossTzDraft)
        assertEquals(nonNullDraft.dedupeKey, crossTzDraft?.dedupeKey)

        // Ordinary non-scheduling preference is not promoted
        val ordinary = PreferenceReminderPromotion.createDraftFromPreference(
            sourcePreferenceId = "pref-tone",
            assistantId = "asst-1",
            preferenceText = "回答尽量简洁，不要使用太多表情符号",
            zoneId = "Asia/Shanghai",
        )
        assertNull(ordinary)
    }

    @Test
    fun `ambiguous preference time flags confirmation and updates dedupe key after user edits`() {
        val initial = PreferenceReminderPromotion.createDraftFromPreference(
            sourcePreferenceId = "pref-friday-ambiguous",
            assistantId = "asst-1",
            preferenceText = "Every Friday remind me to review expenses",
            zoneId = "UTC",
        )
        assertNotNull(initial)
        val draft = initial ?: error("expected draft")
        assertTrue(draft.needsTimeConfirmation)
        assertEquals(DayOfWeek.FRIDAY, draft.dayOfWeek)

        val edited = PreferenceReminderPromotion.updateDraftSchedule(
            draft = draft,
            triggerTime = LocalTime.of(18, 0),
        )
        assertFalse(edited.needsTimeConfirmation)
        assertEquals(LocalTime.of(18, 0), edited.triggerTime)
        assertNotEquals(draft.dedupeKey, edited.dedupeKey)
    }

    @Test
    fun `declining scheduling preserves ordinary preference without creating any reminder`() {
        val store = InMemoryReminderPromotionStore(initialActivePreferenceIds = setOf("pref-1"))
        val draft = PreferenceReminderPromotion.createDraftFromPreference(
            sourcePreferenceId = "pref-1",
            assistantId = "asst-1",
            preferenceText = "每周五 18:00 提醒我核对账单",
            zoneId = "Asia/Shanghai",
        ) ?: error("expected draft")

        val result = PreferenceReminderPromotion.commitDraft(
            draft = draft,
            userApproved = false,
            postAction = SourcePreferencePostAction.ARCHIVE_PREFERENCE,
            store = store,
        )

        assertEquals(PromotionCommitResult.Declined("pref-1"), result)
        assertTrue(store.isPreferenceActive("pref-1"))
        assertTrue(store.listCommittedReminders().isEmpty())
    }

    @Test
    fun `retrying after partial archive failure is idempotent and never creates duplicate schedules`() {
        val store = InMemoryReminderPromotionStore(
            initialActivePreferenceIds = setOf("pref-1"),
            failArchiveAttemptsRemaining = 1,
        )
        val draft = PreferenceReminderPromotion.createDraftFromPreference(
            sourcePreferenceId = "pref-1",
            assistantId = "asst-1",
            preferenceText = "每周五 18:00 提醒我提交周报",
            zoneId = "Asia/Shanghai",
        ) ?: error("expected draft")

        val firstAttempt = PreferenceReminderPromotion.commitDraft(
            draft = draft,
            userApproved = true,
            postAction = SourcePreferencePostAction.ARCHIVE_PREFERENCE,
            store = store,
        )
        check(firstAttempt is PromotionCommitResult.Failed)
        val partial = firstAttempt.partialRecord
        assertNotNull(partial)
        assertNotEquals("pref-1", partial?.reminderId)
        assertEquals(1, store.listCommittedReminders().size)
        assertTrue(store.isPreferenceActive("pref-1"))

        val secondAttempt = PreferenceReminderPromotion.commitDraft(
            draft = draft,
            userApproved = true,
            postAction = SourcePreferencePostAction.ARCHIVE_PREFERENCE,
            store = store,
        )
        check(secondAttempt is PromotionCommitResult.AlreadyCommitted)
        assertTrue(secondAttempt.cleanupRetried)
        assertTrue(secondAttempt.record.preferenceCleanupCompleted)
        assertEquals(1, store.listCommittedReminders().size)
        assertFalse(store.isPreferenceActive("pref-1"))

        // Third commit remains a clean no-op
        val thirdAttempt = PreferenceReminderPromotion.commitDraft(
            draft = draft,
            userApproved = true,
            postAction = SourcePreferencePostAction.ARCHIVE_PREFERENCE,
            store = store,
        )
        check(thirdAttempt is PromotionCommitResult.AlreadyCommitted)
        assertFalse(thirdAttempt.cleanupRetried)
        assertEquals(1, store.listCommittedReminders().size)
    }
}
