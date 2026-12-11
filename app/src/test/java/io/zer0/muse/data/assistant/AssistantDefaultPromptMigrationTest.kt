package io.zer0.muse.data.assistant

import android.app.Application
import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import io.zer0.common.AppJson
import io.zer0.muse.data.agentbot.AgentCapabilityPromptBuilder
import io.zer0.muse.data.session.MuseDb
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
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
        for (version in listOf("v5", "v6")) {
            for (locale in listOf("zh", "en")) {
                val oldPrompt = context.assets.open("prompt_templates/legacy/default_persona_${locale}_$version.prompt")
                    .bufferedReader().use { it.readText() }
                repository.upsert(AssistantEntity(id = "default", name = "Muse", systemPrompt = oldPrompt))
                repository.ensureDefaultExists(preferredDefaultId = "default")
                val current = repository.getById("default")?.systemPrompt
                assertNotEquals(oldPrompt, current)
                assertEquals(repository.loadDefaultPrompt(), current)
            }
        }
    }

    @Test
    fun keepsEditedDefaultPromptAndNewAssistantSettings() = runBlocking {
        val oldPrompt = context.assets.open("prompt_templates/legacy/default_persona_zh_v6.prompt")
            .bufferedReader().use { it.readText() }
        val edited = oldPrompt + "\n请用粤语回答。"
        repository.upsert(AssistantEntity(id = "default", name = "Muse", systemPrompt = edited))
        repository.upsert(AssistantEntity(id = "other", name = "Other", systemPrompt = oldPrompt))
        repository.ensureDefaultExists(preferredDefaultId = "default")
        assertEquals(edited, repository.getById("default")?.systemPrompt)
        assertEquals(oldPrompt, repository.getById("other")?.systemPrompt)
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

        repository.reconcileBuiltInDisplayName()

        assertEquals(restored.copy(name = "小聆"), repository.getById("default"))
    }

    private fun defaultAssistant(id: String = "default", name: String): AssistantEntity = AssistantEntity(
        id = id,
        name = name,
        avatarImageUrl = "android.resource://${context.packageName}/drawable/default_assistant_avatar",
        systemPrompt = repository.loadDefaultPrompt(),
    )
}
