package io.zer0.muse.data

import android.app.Application
import android.content.Context
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.test.core.app.ApplicationProvider
import io.mockk.mockk
import io.zer0.ai.core.Model
import io.zer0.ai.core.ModelReference
import io.zer0.ai.core.ProviderConfig
import io.zer0.muse.R
import io.zer0.muse.backup.CloudBackupConfig
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = SettingsRepositoryTestApplication::class)
class SettingsRepositoryTest {

    private val context: Context get() = ApplicationProvider.getApplicationContext()

    private fun newRepository(): SettingsRepository = SettingsRepository(context, mockk(relaxed = true))

    @Test
    fun reminderEditsKeepConcurrentFieldsAndRejectStaleOwnersAndRestoreGenerations() = runBlocking {
        val repo = newRepository()
        val previous = ProactiveMessageConfig(agentId = "sender", enabled = false, intervalMinutes = 120)
        repo.saveProactiveMessageConfig(previous)
        val epoch = io.zer0.common.ProcessWriteGate.generation
        repo.updateReminder("sender", epoch) { it.copy(intervalMinutes = 90) }
        repo.updateReminder("sender", epoch) { it.copy(enabled = true) }
        val expected = previous.copy(intervalMinutes = 90, enabled = true)
        assertEquals(expected, repo.proactiveMessageConfigFlow.first())
        repo.updateReminder("sender", epoch) { it.copy(agentId = "replacement") }
        assertTrue(runCatching { repo.updateReminder("sender", epoch) { it.copy(enabled = false) } }.isFailure)
        assertTrue(runCatching { repo.updateReminder("replacement", epoch - 1) { it.copy(agentId = "stale") } }.isFailure)
        assertEquals(expected.copy(agentId = "replacement"), newRepository().proactiveMessageConfigFlow.first())
    }

    @Test
    fun nicknameIsSharedWithTheProfileAndTemplateRegardlessOfProfileInjection() = runBlocking {
        val repo = newRepository()
        repo.saveUserProfile(UserProfile(userNickName = "Fixture old"))
        assertEquals("Fixture old", repo.accountStateFlow.first().profileName)
        val template = "Hello {{user_name}}"
        for (enabled in listOf(false, true)) {
            repo.updateChatPreferences { it.copy(aboutYouProfileEnabled = enabled) }
            val reopened = newRepository()
            val builder = io.zer0.muse.data.agentbot.AgentCapabilityPromptBuilder(settingsRepository = reopened)
            val prompt = builder.build("Fixture", template, emptyList())
            assertTrue(prompt.startsWith("Hello Fixture old"))
            assertEquals(enabled, reopened.getChatPreferences().aboutYouProfileEnabled)
            assertEquals("Fixture old", reopened.getUserProfile().userNickName)
        }
        repo.updateUserProfile { it.copy(userNickName = "Fixture new") }
        assertEquals("Fixture new", repo.accountStateFlow.first().profileName)
        assertEquals("Fixture new", newRepository().getUserProfile().userNickName)
    }

    @Test
    fun disablingQuickCaptureClearsCrossAppPermissionPreferenceAndIgnoresALateEnable() = runBlocking {
        val repository = newRepository()
        repository.saveQuickCaptureEnabled(true)
        repository.saveQuickCaptureOverlayEnabled(true)
        assertTrue(repository.quickCaptureOverlayEnabledFlow.first())

        repository.saveQuickCaptureEnabled(false)
        repository.saveQuickCaptureOverlayEnabled(true)
        assertFalse(repository.quickCaptureEnabledFlow.first())
        assertFalse(repository.quickCaptureOverlayEnabledFlow.first())

        repository.saveQuickCaptureEnabled(true)
        assertFalse(repository.quickCaptureOverlayEnabledFlow.first())
        repository.saveQuickCaptureOverlayEnabled(true)
        assertTrue(repository.quickCaptureOverlayEnabledFlow.first())
    }

    @Test
    fun forkingKeepsSessionModelOverridesIsolatedAndDoesNotChangeTheGlobalRoute() = runBlocking {
        val repository = newRepository()
        val original = repository.defaultChatBindingFlow.first()
        repository.saveSessionModelPair("origin", "example", "m1")
        repository.copySessionSelectionForFork("origin", "fork")
        repository.saveSessionModelPair("origin", "changed", "m2")
        repository.copySessionSelectionForFork("origin", "fork")
        repository.copySessionSelectionForFork("inherited", "other")
        assertEquals("example", repository.sessionProviderOverridesFlow.first()["fork"])
        assertEquals("m1", repository.sessionModelOverridesFlow.first()["fork"])
        assertNull(repository.sessionModelOverridesFlow.first()["other"])
        assertEquals(original, repository.defaultChatBindingFlow.first())
    }

    @Test
    fun clearingTheNicknameKeepsAccountFallbackOutOfTheProfile() = runBlocking {
        val repository = newRepository()
        repository.saveUserProfile(UserProfile(userNickName = "Lin"))
        repository.updateUserProfile { it.copy(userNickName = null) }
        assertNull(newRepository().getUserProfile().userNickName)
        assertEquals(context.getString(R.string.settings_repo_default_user_name), repository.accountStateFlow.first().userName)
    }

    @Test
    fun lateAvatarMigrationCannotOverwriteNewerProfileOrLeakACopy() = runBlocking {
        val repository = newRepository()
        val old = java.io.File(context.cacheDir, "old.jpg").apply { writeText("old") }
        val replacement = java.io.File(context.cacheDir, "new.jpg").apply { writeText("new") }
        val first = requireNotNull(repository.replaceUserAvatar(old.path))
        val chosen = requireNotNull(repository.replaceUserAvatar(replacement.path))
        assertFalse(java.io.File(first).exists())
        assertTrue(old.exists())
        repository.updateUserProfile { it.copy(userNickName = "new name") }
        val directory = java.io.File(context.filesDir, "avatar")
        val before = directory.list().orEmpty().toSet()
        assertNull(repository.replaceUserAvatar(old.path, expected = old.path))
        assertEquals(before, directory.list().orEmpty().toSet())
        val reopened = newRepository().getUserProfile()
        assertEquals("new name", reopened.userNickName)
        assertEquals(chosen, reopened.avatarUri)
        assertEquals("new", java.io.File(chosen).readText())
    }

    @Test
    fun changingSeparateFieldsPreservesTheLatestValueOfBoth() = runBlocking {
        val repository = newRepository()
        repository.saveShareTemplate(ShareTemplateConfig(includeTimestamp = false, includeMoodBlock = false))
        repository.updateShareTemplate { it.copy(includeTimestamp = true) }
        repository.updateShareTemplate { it.copy(includeMoodBlock = true) }
        assertTrue(repository.shareTemplateFlow.first().let { it.includeTimestamp && it.includeMoodBlock })
        repository.saveExperiments(ExperimentsConfig(debugMode = false, selfReflection = false))
        repository.updateExperiments { it.copy(debugMode = true) }
        repository.updateExperiments { it.copy(selfReflection = true) }
        assertTrue(repository.experimentsFlow.first().let { it.debugMode && it.selfReflection })
    }

    @Test
    fun backupRestoresModelPairsAndBriefingsWithoutScheduleHistory() = runBlocking {
        val repo = newRepository()
        val small = io.zer0.muse.data.routing.UtilityModelBinding("one", "same")
        val large = io.zer0.muse.data.routing.UtilityModelBinding("two", "same")
        repo.saveUtilityModelBinding(small)
        repo.saveUtilityLargeModelBinding(large)
        repo.saveTeamReviewModel(ModelReference("one", "same"))
        repo.saveCurrentSpaceId("work")
        val home = stringPreferencesKey("home_daily_summary_entry_example")
        val continuation = stringPreferencesKey("daily_briefing_conversation_example")
        val entries = androidx.datastore.preferences.core.stringSetPreferencesKey("daily_briefing_entries")
        context.museSettingsDataStore.edit {
            it[home] = "home"
            it[continuation] = "briefing"
            it[entries] = setOf("entry")
        }
        val snapshot = repo.exportSettingsSnapshot()
        repo.saveUtilityModelBinding(null)
        repo.saveUtilityLargeModelBinding(null)
        repo.saveTeamReviewModel(ModelReference("two", "same"))
        context.museSettingsDataStore.edit {
            it.remove(home)
            it.remove(continuation)
            it.remove(entries)
        }
        repo.restoreSettingsSnapshot(snapshot)
        val restored = context.museSettingsDataStore.data.first()
        assertEquals("one", restored[stringPreferencesKey("multi_agent_review_provider")])
        assertEquals(small, repo.utilityModelBindingFlow.first())
        assertEquals(large, repo.utilityLargeModelBindingFlow.first())
        assertEquals("work", snapshot["current_space_id"])
        assertEquals("home", restored[home])
        assertEquals("briefing", restored[continuation])
        assertEquals(setOf("entry"), restored[entries])
        repo.restoreSettingsSnapshot(mapOf("multi_agent_review_model" to "legacy"))
        assertNull(context.museSettingsDataStore.data.first()[stringPreferencesKey("multi_agent_review_provider")])
    }

    @Test
    fun delayedCloudReceiptPreservesScheduleAndCannotStampAnotherDestination() = runBlocking {
        val repo = newRepository()
        val original = CloudBackupConfig(type = "webdav", webdavUsername = "fixture", webdavUrl = "fixture", autoSync = true)
        repo.saveCloudBackupConfig(original)
        repo.updateCloudSchedule(original, enabled = false, hours = 72)
        assertTrue(repo.recordCloudBackupTime(original, 101))
        val saved = repo.cloudBackupConfigFlow.first()
        assertFalse(saved.autoSync)
        assertEquals(72, saved.autoSyncIntervalHours)
        assertEquals(101L, saved.lastSyncAt)
        repo.saveCloudBackupConfig(saved.copy(webdavPath = "/next"))
        assertFalse(repo.recordCloudBackupTime(original, 102))
        val changed = repo.cloudBackupConfigFlow.first()
        assertEquals("/next", changed.webdavPath)
        assertEquals(0L, changed.lastSyncAt)
    }

    @Test
    fun cloudReceiptCannotStampChangedAccountOrEncryptionPolicy() = runBlocking {
        val repo = newRepository()
        val original = CloudBackupConfig(type = "webdav", webdavUsername = "fixture", webdavUrl = "fixture")
        repo.saveCloudBackupConfig(original.copy(webdavUsername = "other-fixture"))
        assertFalse(repo.recordCloudBackupTime(original, 101))
        repo.saveCloudBackupConfig(original.copy(backupPasswordSet = true))
        assertFalse(repo.recordCloudBackupTime(original, 102))
        assertEquals(0L, repo.cloudBackupConfigFlow.first().lastSyncAt)
    }

    @Test
    fun duplicateProviderImportKeepsTheLocallyEditedVersion() = runBlocking {
        val repository = newRepository()
        val provider = ProviderConfig(id = "same", displayName = "local")
        assertTrue(repository.importProviderIfAbsent(provider))
        assertFalse(repository.importProviderIfAbsent(provider.copy(displayName = "incoming")))
        assertEquals("local", repository.providersFlow.first().single { it.id == provider.id }.displayName)
    }

    @Test
    fun avatarAndNameUpdatesPreserveTheOtherProfileFields() = runBlocking {
        val repository = newRepository()
        repository.enterGuestMode()
        assertNull(repository.accountStateFlow.first().profileName)

        val avatar = "file:///profile-fixture.jpg"
        repository.updateUserProfile { it.copy(avatarUri = avatar) }
        assertNull(repository.accountStateFlow.first().profileName)
        repository.updateUserProfile { it.copy(userNickName = "Lin", city = "Fixture City") }

        val reopened = newRepository()
        assertEquals("Lin", reopened.accountStateFlow.first().profileName)
        assertEquals(avatar, reopened.accountStateFlow.first().avatarUri)
        assertEquals("Fixture City", reopened.getUserProfile().city)
    }

    @Test
    fun migratingAvatarMergesNewNameAndDiscardsSupersededCopies() = runBlocking {
        val repository = newRepository()
        val original = "content://fixture/avatar"
        repository.updateUserProfile { it.copy(avatarUri = original, userNickName = "Before") }
        fun copy(): String {
            val directory = context.filesDir.resolve("avatar").apply { mkdirs() }
            return directory.resolve("avatar_${java.util.UUID.randomUUID()}.jpg").apply { writeText("fixture") }.absolutePath
        }
        val first = copy()
        assertEquals(
            first,
            repository.saveAccountAvatar(original, migration = true) { _, _ ->
                repository.updateUserProfile { it.copy(userNickName = "After") }
                first
            },
        )
        assertEquals("After", repository.getUserProfile().userNickName)
        val stale = copy()
        val latest = copy()
        assertNull(
            repository.saveAccountAvatar(first, migration = true) { _, _ ->
                repository.saveAccountAvatar("content://fixture/replacement") { _, _ -> latest }
                stale
            },
        )
        repository.saveUserProfile(repository.getUserProfile().copy(city = "Edited", avatarUri = first))
        assertEquals(latest, repository.getUserProfile().avatarUri)
        assertFalse(java.io.File(first).exists())
        assertFalse(java.io.File(stale).exists())
        assertTrue(java.io.File(latest).exists())
    }

    @Test
    fun clearingReviewSelectionRemovesBothKeysAndFollowsTheSelectedMainModel() = runBlocking {
        val repository = newRepository()
        val main = ProviderConfig(
            id = "fixture-main",
            displayName = "Main",
            models = listOf(
                Model(id = "fixture-first", providerId = "fixture-main"),
                Model(id = "fixture-selected", providerId = "fixture-main"),
            ),
        )
        val reviewer = ProviderConfig(
            id = "fixture-review",
            displayName = "Review",
            models = listOf(Model(id = "fixture-selected", providerId = "fixture-review")),
        )
        repository.addProvider(main)
        repository.addProvider(reviewer)
        repository.setActiveProvider(main.id)
        repository.saveSelectedModel("fixture-selected")
        repository.saveLlmReviewEnabled(true)
        val reference = ModelReference(reviewer.id, "fixture-selected")
        repository.saveTeamReviewModel(reference)

        val reopened = newRepository()
        assertEquals(reference, reopened.teamReviewSettingsFlow.first().target?.reference)
        reopened.saveTeamReviewModel(null)
        val stored = context.museSettingsDataStore.data.first()
        assertNull(stored[stringPreferencesKey("multi_agent_review_provider")])
        assertNull(stored[stringPreferencesKey("multi_agent_review_model")])
        val settings = reopened.teamReviewSettingsFlow.first()
        assertTrue(settings.enabled)
        assertTrue(settings.followsMainModel)
        assertEquals(ModelReference(main.id, "fixture-selected"), settings.target?.reference)
    }

    @Test
    fun onboardingCheckpointAndNormalProviderSavePersistIndependently() = runBlocking {
        val original = SecureKeyStore.delegate
        val secret = "sample-first-run-key"
        val encrypted = "fixture-encrypted"
        try {
            SecureKeyStore.delegate = object : SecureKeyCipher {
                override suspend fun encrypt(plain: String): String = if (plain == secret) encrypted else plain
                override suspend fun decrypt(stored: String): String = if (stored == encrypted) secret else stored
            }
            val provider = ProviderConfig(
                id = "preset_custom_openai",
                displayName = "Custom",
                baseUrl = "https://verified.invalid/v1",
                apiKey = secret,
                models = listOf(Model(id = "verified-model", providerId = "preset_custom_openai")),
            )
            val repository = newRepository()
            repository.saveOnboardingPage(OnboardingProgress.PROVIDER)
            repository.saveProviderAndDefault(provider, "verified-model")

            val reopened = newRepository()
            assertEquals(OnboardingProgress.PROVIDER, reopened.readOnboardingPage())
            assertEquals(provider.baseUrl, reopened.getProviderById(provider.id)?.baseUrl)
            assertEquals("verified-model", reopened.getSelectedModel()?.id)
            assertEquals(provider.id, reopened.activeProviderIdFlow.first())
            val rawProviders = context.museSettingsDataStore.data.first()[stringPreferencesKey("providers_json")].orEmpty()
            assertTrue(rawProviders.contains(encrypted))
            assertFalse(rawProviders.contains(secret))
            assertFalse(reopened.exportSettingsSnapshot().keys.any { it.endsWith("_local") && it.startsWith("onboarding_") })

            repository.saveOnboardingPage(OnboardingProgress.LOCAL_DOWNLOADS)
            assertEquals(OnboardingProgress.LOCAL_DOWNLOADS, reopened.readOnboardingPage())
        } finally {
            SecureKeyStore.delegate = original
        }
    }

    @Test
    fun finishingOnboardingClearsTheLocalCheckpoint() = runBlocking {
        val repository = newRepository()
        repository.saveOnboardingPage(OnboardingProgress.LOCAL_DOWNLOADS)
        assertEquals(OnboardingProgress.LOCAL_DOWNLOADS, newRepository().readOnboardingPage())

        repository.saveOnboardingShown()
        repository.saveOnboardingPage(OnboardingProgress.PROVIDER)

        assertTrue(repository.onboardingShownFlow.first())
        assertEquals(OnboardingProgress.WELCOME, newRepository().readOnboardingPage())
    }

    @Test
    fun startupOnFreshDataDoesNotSeedAProviderOrSelectAModel() = runBlocking {
        val repository = newRepository()
        try {
            repository.startStartupWork().join()
            assertTrue(repository.providersFlow.first().isEmpty())
            assertNull(repository.providerConfigFlow.first())
            assertNull(repository.getSelectedModel())
            assertNull(repository.activeProviderIdFlow.first())
            assertFalse(repository.onboardingShownFlow.first())
        } finally {
            repository.shutdown()
        }
    }

    @Test
    fun completedUpgradeHidesOnlyTheCredentiallessFreeSeedAndKeepsSavedData() = runBlocking {
        val repository = newRepository()
        val original = SecureKeyStore.delegate
        try {
            SecureKeyStore.delegate = object : SecureKeyCipher {
                override suspend fun encrypt(plain: String): String =
                    if (plain.isEmpty() || plain.startsWith("fixture-cipher:")) plain else "fixture-cipher:" + plain.reversed()

                override suspend fun decrypt(stored: String): String =
                    if (stored.startsWith("fixture-cipher:")) stored.removePrefix("fixture-cipher:").reversed() else stored
            }
            val seed = ProviderConfig(
                id = io.zer0.ai.core.FreeModelConfig.FREE_PROVIDER_ID,
                displayName = "Original seed",
                baseUrl = "https://service.invalid/v1",
                builtIn = true,
                hiddenFromSettings = true,
                allowMissingApiKey = true,
            )
            val custom = ProviderConfig(
                id = "own-service",
                displayName = "免费 Free",
                apiKey = "synthetic-credential",
                baseUrl = "https://siliconflow.cn/v1",
                allowMissingApiKey = true,
                models = listOf(Model(id = "own-chat", providerId = "own-service")),
            )
            val keyless = custom.copy(id = "local-keyless", apiKey = "", models = emptyList())
            val keyedLegacy = seed.copy(id = "preset_siliconflow_free_legacy", apiKey = custom.apiKey, hiddenFromSettings = false)
            listOf(seed, custom, keyless, keyedLegacy).forEach { repository.addProvider(it) }
            repository.setActiveProvider(seed.id)
            repository.saveOnboardingShown()
            val providerKey = stringPreferencesKey("providers_json")
            val before = context.museSettingsDataStore.data.first()[providerKey]

            repository.startStartupWork().join()

            assertEquals(setOf(custom.id, keyless.id, keyedLegacy.id), repository.providersFlow.first().map { it.id }.toSet())
            assertEquals(custom.apiKey, repository.getProviderById(custom.id)?.apiKey)
            assertEquals("own-chat", repository.getProviderById(custom.id)?.models?.single()?.id)
            assertEquals(custom.id, repository.providerConfigFlow.first()?.id)
            assertEquals(before, context.museSettingsDataStore.data.first()[providerKey])
            assertTrue(repository.onboardingShownFlow.first())
        } finally {
            repository.shutdown()
            SecureKeyStore.delegate = original
        }
    }

    @Test
    fun localRecoveryRestoresExactPreferencesIncludingRemovedKeys() = runBlocking {
        val store = context.museSettingsDataStore
        val existing = stringPreferencesKey("recovery_existing")
        val added = stringPreferencesKey("recovery_added")
        store.edit {
            it[existing] = "before"
            it.remove(added)
        }
        val repository = newRepository()
        lateinit var saved: Preferences
        repository.captureLocalPreferencesForRecovery { saved = it }
        store.edit {
            it[existing] = "after"
            it[added] = "new"
        }

        repository.restoreLocalPreferencesForRecovery(saved)

        assertEquals(saved.asMap(), store.data.first().asMap())
    }

    @Test
    fun enterGuestMode_keepsOnboardingNickname() = runBlocking {
        val repo = newRepository()
        repo.saveUserProfile(UserProfile(userNickName = "子奇"))

        repo.enterGuestMode()

        val state = repo.accountStateFlow.first()
        assertTrue(state.isGuestMode)
        assertEquals("子奇", state.userName)
    }

    @Test
    fun enterGuestMode_withoutNicknameFallsBackToGuest() = runBlocking {
        val repo = newRepository()

        repo.enterGuestMode()

        val state = repo.accountStateFlow.first()
        assertTrue(state.isGuestMode)
        assertEquals(context.getString(R.string.settings_repo_guest_name), state.userName)
    }

    @Test
    fun detectTaskType_emptyTextFallsBackToChat() {
        assertEquals(SettingsRepository.TaskType.CHAT, newRepository().detectTaskType(""))
    }

    @Test
    fun detectTaskType_codePromptDoesNotBecomeCreative() {
        assertEquals(SettingsRepository.TaskType.CODE, newRepository().detectTaskType("写代码实现一个排序算法"))
    }

    @Test
    fun detectTaskType_analysisPromptIsDetected() {
        assertEquals(SettingsRepository.TaskType.ANALYSIS, newRepository().detectTaskType("分析这份数据并给出报告"))
    }

    // ── P0-1: 备份密码标志(backupPasswordSet)不可被无关保存重算清空 ──

    @Test
    fun saveCloudBackupConfig_passwordBlankButFlagTrue_keepsFlag() = runBlocking {
        // Keystore 失效场景:密码读回为空,但用户曾设置过密码(标志为 true)。
        // 任何无关保存(如切 autoSync)都不得把标志重算为 false,否则云端/本地导出守卫失效。
        val repo = newRepository()
        repo.saveCloudBackupConfig(CloudBackupConfig(backupPassword = "", backupPasswordSet = true))

        val readBack = repo.cloudBackupConfigFlow.first()

        assertTrue("密码失效后保存无关字段必须保留 backupPasswordSet=true", readBack.backupPasswordSet)
    }

    @Test
    fun saveCloudBackupConfig_passwordProvided_setsFlag() = runBlocking {
        // 用户新设置密码 → 标志置 true(加密走内存替身,Robolectric 无 Android Keystore)
        val original = SecureKeyStore.delegate
        try {
            SecureKeyStore.delegate = object : SecureKeyCipher {
                override suspend fun encrypt(plain: String): String = "fake:$plain"
                override suspend fun decrypt(stored: String): String =
                    if (stored.startsWith("fake:")) stored.removePrefix("fake:") else stored
            }
            val repo = newRepository()
            repo.saveCloudBackupConfig(CloudBackupConfig(backupPassword = "secret123", backupPasswordSet = false))

            val readBack = repo.cloudBackupConfigFlow.first()

            assertTrue("设置密码后 backupPasswordSet 必须为 true", readBack.backupPasswordSet)
        } finally {
            SecureKeyStore.delegate = original
        }
    }

    @Test
    fun saveCloudBackupConfig_passwordBlankAndFlagFalse_staysFalse() = runBlocking {
        // 用户显式清除密码(或从未设置)→ 标志保持 false,允许后续明文导出
        val repo = newRepository()
        repo.saveCloudBackupConfig(CloudBackupConfig(backupPassword = "", backupPasswordSet = false))

        val readBack = repo.cloudBackupConfigFlow.first()

        assertFalse("显式清除密码后 backupPasswordSet 必须为 false", readBack.backupPasswordSet)
    }

    // ── AUDIT §11.3-7: stringSet 类型设置项必须进备份 ──

    @Test
    fun stringSetFavoritesRoundTripThroughBackupSnapshot() = runBlocking {
        // 第二例同类缺口: 快照只遍历 string/bool/int/long 四类,stringSet 一个都没导出,
        // 朋友圈收藏与相册收藏换机即丢。这里跑完整往返:导出 → 改掉本地值 → 恢复 → 逐项比对。
        val repo = newRepository()
        repo.saveMomentFavoriteIds(setOf("moment-a", "moment-b"))
        repo.toggleMiniAlbumFavoriteImage("1024")
        repo.toggleMiniAlbumFavoriteImage("2048")

        val snapshot = repo.exportSettingsSnapshot()
        assertTrue(
            "朋友圈收藏必须进快照: ${snapshot.keys}",
            snapshot.containsKey("stringSet:moment_favorite_ids"),
        )
        assertTrue(
            "相册收藏必须进快照: ${snapshot.keys}",
            snapshot.containsKey("stringSet:mini_album_favorite_image_ids"),
        )

        // 模拟目标设备的现有状态(与备份内容无关)
        repo.saveMomentFavoriteIds(emptySet())
        repo.toggleMiniAlbumFavoriteImage("999")

        repo.restoreSettingsSnapshot(snapshot)

        assertEquals(
            "恢复后收藏内容必须一致",
            setOf("moment-a", "moment-b"),
            repo.momentFavoriteIdsFlow.first(),
        )
        assertEquals(
            "相册收藏恢复是覆盖而非合并:本地原有的 999 应被快照内容替掉",
            setOf("1024", "2048"),
            repo.miniAlbumFavoriteImageIdsFlow.first(),
        )
    }

    @Test
    fun emptyFavoriteSetSurvivesRoundTripAsEmptySet() = runBlocking {
        // 空集合"显式存在"与"没有这个 key"必须能区分:前者恢复后是空集合,
        // 后者应保持目标设备的原值不动。若编码用 joinToString,两者会压成一个空串。
        val repo = newRepository()
        repo.saveMomentFavoriteIds(emptySet())

        val snapshot = repo.exportSettingsSnapshot()
        assertEquals(
            "空集合也要写出这个 key(否则恢复时无法表达清空收藏)",
            "[]",
            snapshot["stringSet:moment_favorite_ids"],
        )
    }

    @Test
    fun oldBackupWithoutStringSetFieldsRestoresWithoutError() = runBlocking {
        // 旧备份(无 stringSet 字段)必须能正常恢复,且不得抹掉目标设备已有的收藏。
        val repo = newRepository()
        repo.saveMomentFavoriteIds(setOf("keep-me"))

        val oldStyleSnapshot = mapOf("theme_id" to "mono")
        repo.restoreSettingsSnapshot(oldStyleSnapshot)

        assertEquals(
            "快照里没这个 key 就不该动它(与其它四类同语义:只覆盖快照包含的 key)",
            setOf("keep-me"),
            repo.momentFavoriteIdsFlow.first(),
        )
    }

    @Test
    fun malformedStringSetValueIsSkippedInsteadOfWiped() = runBlocking {
        // 坏数据写空集会静默销毁收藏;正确做法是跳过这个 key。
        val repo = newRepository()
        repo.saveMomentFavoriteIds(setOf("keep-me"))

        repo.restoreSettingsSnapshot(mapOf("stringSet:moment_favorite_ids" to "not-a-json-array"))

        assertEquals(
            "解析失败应跳过而不是写空集",
            setOf("keep-me"),
            repo.momentFavoriteIdsFlow.first(),
        )
    }

    @Test
    fun nonWhitelistedStringSetIsIgnoredOnRestore() = runBlocking {
        // 恢复数据可能被篡改:未进白名单的 stringSet 不得写入(与四类标量同口径)。
        val repo = newRepository()
        repo.restoreSettingsSnapshot(mapOf("stringSet:daily_summary_claimed_slots" to "[\"2026-10-23#0900\"]"))

        assertFalse(
            "调度去重状态不得随备份恢复",
            repo.isDailySummarySlotClaimed("2026-10-23#0900"),
        )
    }
}

class SettingsRepositoryTestApplication : Application()
