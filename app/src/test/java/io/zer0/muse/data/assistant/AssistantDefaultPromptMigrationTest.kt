package io.zer0.muse.data.assistant

import android.app.Application
import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import io.zer0.common.AppJson
import io.zer0.muse.data.ChatPreferences
import io.zer0.muse.data.ProactiveMessageConfig
import io.zer0.muse.data.SettingsRepository
import io.zer0.muse.data.agentbot.AgentCapabilityPromptBuilder
import io.zer0.muse.data.session.MuseDb
import io.zer0.muse.transformer.PromptTemplateLoader
import io.zer0.muse.transformer.SystemPromptAssembler
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [33])
class AssistantDefaultPromptMigrationTest {
    private val context: Context get() = ApplicationProvider.getApplicationContext()
    private lateinit var db: MuseDb
    private lateinit var repository: AssistantRepository

    @Before
    fun setUp() {
        db = Room.inMemoryDatabaseBuilder(context, MuseDb::class.java).allowMainThreadQueries().build()
        repository = AssistantRepository(db.assistantDao(), context, database = db)
    }

    @After
    fun tearDown() {
        db.close()
    }

    @Test
    fun updatesUntouchedDefaultPromptDuringNormalStartup() = runBlocking {
        val dao = db.assistantDao()
        val settings = mockk<SettingsRepository>(relaxed = true)
        every { settings.getLanguageSync() } returns "zh-Hans"
        val repo = AssistantRepository(dao, context, settings, database = db)
        val other = AssistantEntity(id = "other", name = "Other")
        dao.upsert(other)
        for ((template, oldPrompt) in listOf(DefaultPersonaTemplate.ZH to LEGACY_ZH, DefaultPersonaTemplate.EN to LEGACY_EN)) {
            val previous = AssistantEntity(id = "default", name = "小聆", systemPrompt = oldPrompt, summary = "Synthetic profile")
            dao.upsert(previous)

            assertEquals("other", repo.ensureDefaultExists(preferredDefaultId = "other"))
            assertEquals(previous.copy(systemPrompt = template.fallback), repo.getById("default"))
            assertEquals("other", repo.ensureDefaultExists(preferredDefaultId = "other"))
            assertEquals(previous.copy(systemPrompt = template.fallback), repo.getById("default"))
            assertEquals(other, repo.getById("other"))
        }
    }

    @Test
    fun keepsEditedAndBlankDefaultPromptsAndOtherRoles() = runBlocking {
        val other = AssistantEntity(id = "other", name = "Other", systemPrompt = LEGACY_ZH)
        repository.upsert(other)
        for (prompt in listOf(LEGACY_ZH + "请用粤语回答。", " $LEGACY_ZH", "", " \n ")) {
            val edited = AssistantEntity(id = "default", name = "小聆", systemPrompt = prompt)
            repository.upsert(edited)
            repository.ensureDefaultExists(preferredDefaultId = "default")
            assertEquals(edited, repository.getById("default"))
            assertEquals(other, repository.getById("other"))
        }
    }

    @Test
    fun protectsAnOldPromptExplicitlyChosenAfterAnotherPrompt() = runBlocking {
        val custom = AssistantEntity(id = "default", name = "小聆", systemPrompt = "Synthetic role")
        repository.upsert(custom)
        val edited = custom.copy(systemPrompt = LEGACY_EN)
        repository.upsert(edited)
        repository.reconcileAfterRestore("default")
        repository.ensureDefaultExists(preferredDefaultId = "default")
        assertEquals(edited, repository.getById("default"))
    }

    @Test
    fun postRestoreUpgradesKnownPromptAndCompareAndSetProtectsReplacementRows() = runBlocking {
        val dao = db.assistantDao()
        val restored = AssistantEntity(id = "default", name = "小聆", systemPrompt = LEGACY_EN, createdAt = 1L)
        dao.upsert(restored)
        assertEquals(0, dao.replaceDefaultPrompt(2L, LEGACY_EN, "stale upgrade"))
        assertEquals(0, dao.replaceDefaultPrompt(1L, LEGACY_ZH, "stale upgrade"))
        assertEquals(restored, dao.getById("default"))

        repository.reconcileAfterRestore("other")
        assertEquals(restored.copy(systemPrompt = DefaultPersonaTemplate.EN.fallback), dao.getById("default"))
    }

    @Test
    fun freshInstallSeedsTheBuiltInNameAndBotPromptUsesIt() = runBlocking {
        val id = repository.ensureDefaultExists()
        val assistant = checkNotNull(repository.getById(id))
        assertEquals("default", id)
        assertEquals("小聆", assistant.name)
        assertEquals(repository.loadDefaultPrompt(), assistant.systemPrompt)
        val builder = AgentCapabilityPromptBuilder()
        assertEquals("小聆", builder.build(assistant.name, "{{char}}", emptyList()).lineSequence().first())
        assertEquals("朋友", builder.build("朋友", "{{char}}", emptyList()).lineSequence().first())
    }

    @Test
    fun freshSeedUsesConfiguredLanguageAndSurvivesLaterLocaleChanges() = runBlocking {
        val settings = mockk<SettingsRepository>(relaxed = true)
        val localized = AssistantRepository(db.assistantDao(), context, settings, database = db)
        every { settings.getLanguageSync() } returns "en"
        val id = localized.ensureDefaultExists()
        assertEquals(DefaultPersonaTemplate.EN.fallback, localized.getById(id)?.systemPrompt)

        every { settings.getLanguageSync() } returns "zh-Hant"
        assertEquals(DefaultPersonaTemplate.ZH.fallback, localized.loadDefaultPrompt())
        localized.ensureDefaultExists()
        assertEquals(DefaultPersonaTemplate.EN.fallback, localized.getById(id)?.systemPrompt)
    }

    @Test
    fun ordinarySnapshotKeepsTheFullStoredPersonaBeforeStyleAndMoodSections() = runBlocking {
        val settings = mockk<SettingsRepository>(relaxed = true)
        coEvery { settings.getChatPreferences() } returns ChatPreferences(responseStyle = "concise")
        every { settings.proactiveMessageConfigFlow } returns flowOf(ProactiveMessageConfig())
        val assembler = SystemPromptAssembler(
            promptLoader = PromptTemplateLoader(context),
            context = context,
            settings = settings,
            memoryTicker = mockk(relaxed = true),
            toolRegistry = io.zer0.muse.tools.ToolRegistry(context),
            skillRepository = mockk(relaxed = true),
        )
        val repo = AssistantRepository(db.assistantDao(), context, settings, database = db)
        for (template in DefaultPersonaTemplate.entries) {
            every { settings.getLanguageSync() } returns template.language
            db.assistantDao().deleteAll()
            val assistant = checkNotNull(repo.getById(repo.ensureDefaultExists()))
            val snapshot = assembler.buildStaticSnapshot(assistant, memoryEnabled = false, memorySpaceId = "fixture")
            val personaIndex = snapshot.indexOf(template.fallback)
            val styleIndex = snapshot.indexOf("输出风格约束")
            val moodIndex = snapshot.indexOf("<mood>")
            assertTrue(personaIndex >= 0)
            assertTrue(personaIndex < styleIndex && styleIndex < moodIndex)
        }
    }

    private companion object {
        const val LEGACY_ZH = "你是 {{char}}，{{user_name}} 的灵感伙伴。\n"
        const val LEGACY_EN = "You are {{char}}, {{user_name}}'s creative companion.\n"
    }

    @Test
    fun renamesAnUntouchedBuiltInAssistantOnlyOnce() = runBlocking {
        val builtIn = defaultAssistant(name = "デフォルトのアシスタント")
        val unrelated = defaultAssistant(id = "user-created", name = "小聆").copy(personaDefinition = "我的人设")
        repository.upsert(builtIn)
        repository.upsert(defaultAssistant(id = "other", name = "Default Assistant"))
        repository.upsert(unrelated)

        repository.ensureDefaultExists()

        assertEquals(builtIn.copy(name = "小聆"), repository.getById("default"))
        assertEquals("Default Assistant", repository.getById("other")?.name)
        assertEquals(unrelated, repository.getById(unrelated.id))

        repository.ensureDefaultExists()
        assertEquals("小聆", repository.getById("default")?.name)
        repository.upsert(builtIn.copy(name = "Default Assistant"))
        db.assistantRoleRevisionDao().trim("default", 0)
        repository.ensureDefaultExists()
        assertEquals("Default Assistant", repository.getById("default")?.name)
    }

    @Test
    fun preservesAUserEditedPersonaWithAnOldDefaultName() = runBlocking {
        val original = defaultAssistant(name = "Default Assistant")
        repository.upsert(original)
        val edited = original.copy(
            personaDefinition = "请用粤语回答。",
            avatarImageUrl = "content://custom/avatar",
            presetMessagesJson = "[{\"role\":\"assistant\",\"content\":\"我的开场白\"}]",
        )
        repository.upsert(edited)

        repository.ensureDefaultExists()

        assertEquals(edited.copy(name = "小聆"), repository.getById("default"))
    }

    @Test
    fun preservesACustomNameEvenIfThePersonaIsStillTheBuiltInOne() = runBlocking {
        val edited = defaultAssistant(name = "Muse")
        repository.upsert(edited)

        repository.ensureDefaultExists()

        assertEquals(edited, repository.getById("default"))
    }

    @Test
    fun restoredHistoryProtectsACustomNameMatchingAnOldDefault() = runBlocking {
        val restored = defaultAssistant(name = "Default Assistant")
        db.assistantDao().insertAll(listOf(restored))
        db.assistantRoleRevisionDao().insert(
            AssistantRoleRevision(
                assistantId = restored.id,
                replacedAt = restored.updatedAt,
                profileJson = AppJson.encodeToString(AssistantRoleProfile.serializer(), restored.copy(name = "朋友").roleProfile()),
            ),
        )

        repository.ensureDefaultExists()

        assertEquals(restored, repository.getById("default"))
    }

    @Test
    fun rechecksTheBuiltInNameAfterAnOlderBackupReplacesTheRow() = runBlocking {
        repository.ensureDefaultExists()
        val restored = defaultAssistant(name = "Mulin")
        db.assistantDao().deleteAll()
        db.assistantDao().insertAll(listOf(restored))

        repository.reconcileAfterRestore("default")

        assertEquals(restored.copy(name = "小聆"), repository.getById("default"))
    }

    @Test
    fun restoredDefaultLookingRenamesSurviveWithoutTheSourceDevicePreferences() = runBlocking {
        val settings = mockk<SettingsRepository>(relaxed = true)
        val target = AssistantRepository(db.assistantDao(), context, settings, database = db)
        for ((previous, chosen, language) in listOf(
            Triple("小聆", "Default Assistant", "zh"),
            Triple("小聆", "Xiaoling", "zh"),
            Triple("Xiaoling", "小聆", "es"),
        )) {
            every { settings.getLanguageSync() } returns language
            val original = defaultAssistant(name = previous)
            val restored = original.copy(name = chosen)
            db.assistantDao().deleteAll()
            db.assistantDao().insertAll(listOf(restored))
            db.assistantRoleRevisionDao().insert(
                AssistantRoleRevision(
                    assistantId = restored.id,
                    replacedAt = restored.updatedAt,
                    profileJson = AppJson.encodeToString(AssistantRoleProfile.serializer(), original.roleProfile()),
                ),
            )
            target.reconcileAfterRestore("default")
            assertEquals(restored, target.getById("default"))
            repeat(2) { target.ensureDefaultExists() }
            assertEquals(restored, target.getById("default"))
        }
    }

    @Test
    fun missingOrDamagedHistoryDoesNotAuthorizeRenamingAnUnverifiedRow() = runBlocking {
        val seed = defaultAssistant(name = "Xiaoling").copy(createdAt = 10L, updatedAt = 10L)
        for (row in listOf(
            seed.copy(updatedAt = 20L),
            seed.copy(avatarImageUrl = ""),
            seed.copy(systemPrompt = "Synthetic custom prompt"),
            seed.copy(personaDefinition = "Synthetic custom persona"),
        )) {
            db.assistantDao().upsert(row)
            repository.reconcileAfterRestore("default")
            repository.ensureDefaultExists()
            assertEquals(row, repository.getById("default"))
        }
        db.assistantDao().upsert(seed)
        db.assistantRoleRevisionDao().insert(AssistantRoleRevision(assistantId = "default", replacedAt = 20L, profileJson = "{}"))
        repository.reconcileAfterRestore("default")
        repository.ensureDefaultExists()
        assertEquals(seed, repository.getById("default"))
    }

    @Test
    fun noHistoryAccessOrPotentiallyTruncatedRevisionsCannotProveTheNameWasNeverEdited() = runBlocking {
        val seed = defaultAssistant(name = "Xiaoling").copy(createdAt = 10L, updatedAt = 10L)
        db.assistantDao().upsert(seed)
        AssistantRepository(db.assistantDao(), context).ensureDefaultExists()
        assertEquals(seed, repository.getById("default"))

        val revisions = db.assistantRoleRevisionDao()
        repeat(20) { index ->
            val previous = seed.copy(summary = "Synthetic revision $index")
            revisions.insert(
                AssistantRoleRevision(
                    assistantId = seed.id,
                    replacedAt = 20L + index,
                    profileJson = AppJson.encodeToString(AssistantRoleProfile.serializer(), previous.roleProfile()),
                ),
            )
        }
        repository.reconcileAfterRestore("default")
        repository.ensureDefaultExists()
        assertEquals(seed, repository.getById("default"))
    }

    @Test
    fun untouchedSpanishSeedLocalizesAcrossRestartsWithoutEditingThePersona() = runBlocking {
        val settings = mockk<SettingsRepository>(relaxed = true)
        every { settings.getLanguageSync() } returns "es"
        val localized = AssistantRepository(db.assistantDao(), context, settings, database = db)
        val original = checkNotNull(localized.getById(localized.ensureDefaultExists()))
        assertEquals("Xiaoling", original.name)
        every { settings.getLanguageSync() } returns "zh"
        repeat(2) { localized.ensureDefaultExists() }
        assertEquals(original.copy(name = "小聆"), localized.getById("default"))
        every { settings.getLanguageSync() } returns "es"
        repeat(2) { localized.ensureDefaultExists() }
        assertEquals(original, localized.getById("default"))
    }

    private fun defaultAssistant(id: String = "default", name: String): AssistantEntity = AssistantEntity(
        id = id,
        name = name,
        avatarImageUrl = "android.resource://${context.packageName}/drawable/default_assistant_avatar",
        systemPrompt = repository.loadDefaultPrompt(),
    )

    @Test
    fun deletingTheOnlyEnabledDefaultIsBlockedAndAFailedDeleteRestoresThePointer() = runBlocking {
        val settings = io.zer0.muse.data.SettingsRepository(context, io.mockk.mockk(relaxed = true))
        val repo = AssistantRepository(db.assistantDao(), context, settings, database = db)
        repo.upsert(AssistantEntity("primary", "Primary"))
        repo.upsert(AssistantEntity("other", "Other", enabled = false))
        repo.selectDefault("primary")
        org.junit.Assert.assertTrue(runCatching { repo.delete("primary") }.isFailure)
        assertEquals("primary", settings.getDefaultAssistantId())
        assertEquals(2, repo.count())
        repo.setEnabled("other", true)
        db.openHelper.writableDatabase.execSQL(
            "CREATE TRIGGER reject_delete BEFORE DELETE ON assistants BEGIN SELECT RAISE(ABORT, 'fixture'); END",
        )
        org.junit.Assert.assertTrue(runCatching { repo.delete("primary") }.isFailure)
        assertEquals("primary", settings.getDefaultAssistantId())
        assertEquals(2, repo.count())
        db.openHelper.writableDatabase.execSQL("DROP TRIGGER reject_delete")
        repo.delete("primary")
        assertEquals("other", settings.getDefaultAssistantId())
        assertEquals(listOf("other"), repo.getAll().map { it.id })
    }

    @Test
    fun disablingTheDefaultChoosesAnEnabledSuccessorAndStartupRepairsMissingIds() = runBlocking {
        val settings = io.zer0.muse.data.SettingsRepository(context, io.mockk.mockk(relaxed = true))
        val repo = AssistantRepository(db.assistantDao(), context, settings, database = db)
        repo.upsert(AssistantEntity("a", "A"))
        repo.upsert(AssistantEntity("b", "B"))
        repo.selectDefault("a")
        repo.setEnabled("a", false)
        assertEquals("b", settings.getDefaultAssistantId())
        settings.saveDefaultAssistantId("gone")
        assertEquals("b", repo.ensureDefaultExists("gone"))
        assertEquals("b", settings.getDefaultAssistantId())
    }
}
