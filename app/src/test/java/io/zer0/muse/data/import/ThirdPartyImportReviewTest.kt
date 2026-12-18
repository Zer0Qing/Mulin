package io.zer0.muse.data.`import`

import android.app.Application
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteException
import android.net.Uri
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import io.zer0.ai.core.MessageRole
import io.zer0.ai.core.UIMessage
import io.zer0.common.ProcessWriteGate
import io.zer0.muse.R
import io.zer0.muse.data.SecureKeyCipher
import io.zer0.muse.data.SecureKeyStore
import io.zer0.muse.data.SettingsRepository
import io.zer0.muse.data.assistant.AssistantRepository
import io.zer0.muse.data.audit.AuditLogger
import io.zer0.muse.data.session.MessageFtsDdl
import io.zer0.muse.data.session.MessageFtsRuntime
import io.zer0.muse.data.session.MessageImageStore
import io.zer0.muse.data.session.MuseDb
import io.zer0.muse.data.session.SessionRepository
import io.zer0.muse.importer.ConfigImporter
import io.zer0.muse.ui.settings.ImportSource
import io.zer0.muse.ui.settings.accepts
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = Application::class)
class ThirdPartyImportReviewTest {
    @get:Rule val temporary = TemporaryFolder()

    private lateinit var database: MuseDb
    private lateinit var sessions: SessionRepository
    private lateinit var importer: ThirdPartyImportReview
    private lateinit var assistants: AssistantRepository
    private lateinit var settings: SettingsRepository
    private var previousFts5 = false

    @Before
    fun setUp() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        database = Room.inMemoryDatabaseBuilder(context, MuseDb::class.java).build()
        previousFts5 = MessageFtsRuntime.useFts5
        database.openHelper.writableDatabase.execSQL(MessageFtsDdl.createSql(useFts5 = false))
        MessageFtsRuntime.useFts5 = false
        sessions = SessionRepository(
            database.sessionDao(),
            database.messageDao(),
            database,
            context,
            MessageImageStore(temporary.newFolder()),
        )
        assistants = AssistantRepository(database.assistantDao(), context)
        assistants.ensureDefaultExists()
        settings = SettingsRepository(context, AuditLogger(database.auditLogDao()))
        importer = ThirdPartyImportReview(context, settings, assistants, sessions, database, ConfigImporter(settings))
    }

    @After
    fun tearDown() {
        try {
            database.close()
        } finally {
            MessageFtsRuntime.useFts5 = previousFts5
        }
    }

    @Test
    fun previewIsReadOnlyAndConfirmationWritesOnlySelectedCopy() = runBlocking {
        val original = sessions.createSession()
        sessions.renameSession(original, "Shared")
        sessions.appendMessage(original, UIMessage(role = MessageRole.USER, content = "Local", createdAt = 1))
        val file = fixture("Shared", "Ignored")
        val review = importer.preview(Uri.fromFile(file))
        assertEquals(listOf(ConversationImportConflict.SameTitle, ConversationImportConflict.New), review.rows.map { it.conflict })
        assertEquals(1, database.sessionDao().count())
        assertEquals(setOf(ConversationImportFormat.ChatGpt), review.formats)

        val chosen = review.rows.first().conversation.id
        val result = importer.execute(review, setOf(chosen), ConversationImportPolicy.KeepCopy, false, ::copyTitle)
        assertTrue(result is ConversationImportOutcome.Finished)
        assertEquals(listOf("Shared", "Shared (copy 1)"), sessions.observeAllSessions().first().map { it.title }.sorted())
        assertEquals("Local", sessions.readMessagesForExport(original).single().content)
        assertEquals("Imported 0", sessions.readMessagesForExport(chosen).single().content)
        assertEquals(2, database.messageFtsDao().countFts())
        assertEquals(ConversationImportConflict.AlreadyImported, importer.preview(Uri.fromFile(file)).rows.first().conflict)
    }

    @Test
    fun documentEditAndNewLocalConflictBothRequireFreshConfirmation() = runBlocking {
        val file = fixture("Shared")
        val beforeFileChange = importer.preview(Uri.fromFile(file))
        file.appendText("\n")
        val selection = setOf(beforeFileChange.rows.single().conversation.id)
        val afterFileChange = importer.execute(beforeFileChange, selection, ConversationImportPolicy.KeepCopy, false, ::copyTitle)
        assertTrue(afterFileChange is ConversationImportOutcome.Changed)
        assertEquals(0, database.sessionDao().count())

        val beforeLocalChange = importer.preview(Uri.fromFile(file))
        sessions.renameSession(sessions.createSession(), " shared ")
        val afterLocalChange = importer.execute(beforeLocalChange, selection, ConversationImportPolicy.KeepCopy, false, ::copyTitle)
        assertTrue(afterLocalChange is ConversationImportOutcome.Changed)
        assertEquals(1, database.sessionDao().count())
    }

    @Test
    fun confirmedSkipProtectsLocalAndEarlierChosenConversationTitles() = runBlocking {
        sessions.renameSession(sessions.createSession(), "Shared")
        val preview = importer.preview(Uri.fromFile(fixture("Shared", "New", "New")))
        val picked = preview.rows.mapTo(hashSetOf()) { it.conversation.id }
        val result = importer.execute(preview, picked, ConversationImportPolicy.Skip, false, ::copyTitle)
        val report = requireNotNull(result as? ConversationImportOutcome.Finished)
        assertEquals(1, report.sessions)
        assertEquals(1L, report.messages)
        assertEquals(2, report.skipped)
        assertEquals(listOf("New", "Shared"), sessions.observeAllSessions().first().map { it.title }.sorted())
    }

    @Test
    fun reportsParsedFormatAndKeepsConfigurationOptIn() = runBlocking {
        val archive = temporary.newFile("desktop.json").apply {
            writeText("""
                {
                  "indexedDB":{"topics":[{"id":"t1","name":"Sample","messages":[
                    {"role":"user","blocks":[{"type":"main_text","content":"Message"}]}
                  ]}]},
                  "providers":[{"id":"review_fixture","apiHost":"https://example.invalid","models":["model"]}]
                }
            """.trimIndent())
        }
        val preview = importer.preview(Uri.fromFile(archive))
        assertEquals(setOf(ConversationImportFormat.Cherry), preview.formats)
        assertTrue(preview.hasConfiguration)
        val selected = setOf(preview.rows.single().conversation.id)
        val result = importer.execute(preview, selected, ConversationImportPolicy.KeepCopy, false, ::copyTitle)
        val report = requireNotNull(result as? ConversationImportOutcome.Finished)
        assertEquals(1, report.sessions)
        assertEquals(0, report.diagnostics.providersImported)
        assertEquals(null, report.providerResult)
    }

    @Test
    fun assistantConfigurationAlonePreservesExistingIdsAndAcceptsSameName() = runBlocking {
        val existing = temporary.newFile("first-settings.json").apply {
            writeText("""{"assistants":[{"id":"same","name":"Assistant","systemPrompt":"Local"}]}""")
        }
        val first = importer.preview(Uri.fromFile(existing))
        assertEquals(setOf(ImportConfigurationKind.Assistant), first.configurationKinds)
        assertTrue(first.rows.isEmpty())
        assertEquals(null, assistants.getAll().firstOrNull { it.id == "rikka_same" })

        val initial = importer.execute(first, emptySet(), ConversationImportPolicy.KeepCopy, true, ::copyTitle)
        assertEquals(1, requireNotNull(initial as? ConversationImportOutcome.Finished).diagnostics.assistantsImported)

        val later = temporary.newFile("later-settings.json").apply {
            writeText("""
                {"assistants":[
                    {"id":"same","name":"Assistant","systemPrompt":"Do not replace"},
                    {"id":"new","name":"Assistant","systemPrompt":"New"}
                ]}
            """.trimIndent())
        }
        val review = importer.preview(Uri.fromFile(later))
        val result = importer.execute(review, emptySet(), ConversationImportPolicy.KeepCopy, true, ::copyTitle)
        val report = requireNotNull(result as? ConversationImportOutcome.Finished)
        assertEquals(0, report.sessions)
        assertEquals(1, report.diagnostics.assistantsImported)
        assertEquals(1, report.diagnostics.configurationConflictsSkipped)
        assertEquals(1, report.diagnostics.errors.size)
        val stored = assistants.getAll().associateBy { it.id }
        assertEquals("Local", stored.getValue("rikka_same").systemPrompt)
        assertEquals("New", stored.getValue("rikka_new").systemPrompt)
        assertEquals(0, database.sessionDao().count())
    }

    @Test
    fun standaloneRikkaSettingsWithoutBaseUrlPreviewAndImportBothCategories() = runBlocking {
        val file = temporary.newFile("combined-settings.json").apply {
            writeText("""
                {
                  "providers":[{"id":"combined-provider","type":"openai","models":[]},{}],
                  "assistants":[{"id":"combined-assistant","name":"Imported assistant"},{}]
                }
            """.trimIndent())
        }
        val uri = Uri.fromFile(file)
        val originalProviders = settings.providersFlow.first().map { it.id }.toSet()
        val originalAssistants = assistants.getAll().map { it.id }.toSet()
        val review = importer.preview(uri)
        assertEquals(setOf(ConversationImportFormat.Rikka), review.formats)
        assertEquals(setOf(ImportConfigurationKind.Provider, ImportConfigurationKind.Assistant), review.configurationKinds)
        assertTrue(review.formats.all { ImportSource.Auto.accepts(it) && ImportSource.Rikka.accepts(it) })
        assertFalse(review.formats.any { ImportSource.Desktop.accepts(it) })
        assertTrue(review.rows.isEmpty())
        assertTrue(review.diagnostics.errors.isEmpty())
        assertEquals(originalProviders, settings.providersFlow.first().map { it.id }.toSet())
        assertEquals(originalAssistants, assistants.getAll().map { it.id }.toSet())

        val result = importer.execute(review, emptySet(), ConversationImportPolicy.KeepCopy, true, ::copyTitle)
        val report = requireNotNull(result as? ConversationImportOutcome.Finished)
        assertEquals(0, report.sessions)
        assertEquals(1, report.diagnostics.providersImported)
        assertEquals(1, report.diagnostics.assistantsImported)
        assertEquals(null, report.providerResult)
        assertEquals(originalProviders + "rikka_combined-provider", settings.providersFlow.first().map { it.id }.toSet())
        assertEquals(originalAssistants + "rikka_combined-assistant", assistants.getAll().map { it.id }.toSet())

        val repeat = importer.execute(importer.preview(uri), emptySet(), ConversationImportPolicy.KeepCopy, true, ::copyTitle)
        val repeatedReport = requireNotNull(repeat as? ConversationImportOutcome.Finished)
        assertEquals(0, repeatedReport.diagnostics.providersImported)
        assertEquals(0, repeatedReport.diagnostics.assistantsImported)
        assertEquals(2, repeatedReport.diagnostics.configurationConflictsSkipped)
    }

    @Test
    fun standaloneSettingsWithApiKeyAndNoAddressImportBothCategories() = runBlocking {
        val placeholder = "fixture-only"
        val file = temporary.newFile("shared-field-settings.json").apply {
            writeText("""
                {
                  "providers":[{"id":"shared-field-provider","type":"openai","apiKey":"$placeholder"}],
                  "assistants":[{"id":"shared-field-assistant","name":"Imported assistant"}]
                }
            """.trimIndent())
        }
        val review = importer.preview(Uri.fromFile(file))
        assertEquals(setOf(ConversationImportFormat.Rikka), review.formats)
        assertEquals(setOf(ImportConfigurationKind.Provider, ImportConfigurationKind.Assistant), review.configurationKinds)
        assertTrue(review.formats.all { ImportSource.Auto.accepts(it) && ImportSource.Rikka.accepts(it) })
        assertFalse(review.formats.any { ImportSource.Desktop.accepts(it) })

        val previousCipher = SecureKeyStore.delegate
        try {
            SecureKeyStore.delegate = object : SecureKeyCipher {
                override suspend fun encrypt(plain: String): String = plain.reversed()
                override suspend fun decrypt(stored: String): String = stored.reversed()
            }
            val result = importer.execute(review, emptySet(), ConversationImportPolicy.KeepCopy, true, ::copyTitle)
            val report = requireNotNull(result as? ConversationImportOutcome.Finished)
            assertEquals(1, report.diagnostics.providersImported)
            assertEquals(1, report.diagnostics.assistantsImported)
            assertEquals(null, report.providerResult)
            val provider = settings.providersFlow.first().single { it.id == "rikka_shared-field-provider" }
            assertTrue(provider.apiKey == placeholder)
            assertTrue(assistants.getAll().any { it.id == "rikka_shared-field-assistant" })
        } finally {
            SecureKeyStore.delegate = previousCipher
        }
    }

    @Test
    fun standaloneDesktopModelRecordsKeepTheirProviderImportRoute() = runBlocking {
        val file = temporary.newFile("desktop-provider-settings.json").apply {
            writeText("""
                {
                  "providers":[{"id":"desktop-route","type":"openai","models":[{"id":"desktop-model"}]}],
                  "assistants":[{"id":"outside-desktop-scope","name":"Assistant"}]
                }
            """.trimIndent())
        }
        val review = importer.preview(Uri.fromFile(file))
        assertEquals(setOf(ConversationImportFormat.DesktopConfiguration), review.formats)
        assertEquals(setOf(ImportConfigurationKind.Provider), review.configurationKinds)
        assertTrue(review.formats.all { ImportSource.Desktop.accepts(it) })
        assertFalse(review.formats.any { ImportSource.Rikka.accepts(it) })
        val result = importer.execute(review, emptySet(), ConversationImportPolicy.KeepCopy, true, ::copyTitle)
        val report = requireNotNull(result as? ConversationImportOutcome.Finished)
        assertEquals(1, requireNotNull(report.providerResult).imported)
        assertEquals(0, report.diagnostics.assistantsImported)
        val provider = settings.providersFlow.first().single { it.id == "desktop-route" }
        assertEquals(listOf("desktop-model"), provider.models.map { it.id })
        assertFalse(assistants.getAll().any { it.id == "rikka_outside-desktop-scope" })
    }

    @Test
    fun malformedRikkaSettingsCannotFallThroughToProviderOnlyImport() = runBlocking {
        val file = temporary.newFile("malformed-settings.json").apply {
            writeText("""
                {
                  "providers":[{"id":"malformed-provider","type":"openai","models":[]}],
                  "assistants":[{"id":"valid-entry"},4]
                }
            """.trimIndent())
        }
        val uri = Uri.fromFile(file)
        val review = importer.preview(uri)
        val parseIssue = ApplicationProvider.getApplicationContext<Context>()
            .getString(R.string.import_review_malformed_configuration)
        assertEquals(setOf(ConversationImportFormat.Rikka), review.formats)
        assertFalse(review.hasConfiguration)
        assertTrue(review.diagnostics.rikkaHubConfigurationMalformed)
        assertEquals(listOf(parseIssue), review.diagnostics.errors)
        val rejected = runCatching {
            importer.execute(review, emptySet(), ConversationImportPolicy.KeepCopy, true, ::copyTitle)
        }.exceptionOrNull()
        assertTrue(rejected is IllegalArgumentException)

        val direct = ThirdPartyImporter.importFromUri(
            ApplicationProvider.getApplicationContext<Context>(), uri, settings, assistants, sessions,
        )
        assertTrue(direct.rikkaHubConfigurationMalformed)
        assertEquals(listOf(parseIssue), direct.errors)
        assertFalse(settings.providersFlow.first().any { it.id in setOf("rikka_malformed-provider", "malformed-provider") })
        assertFalse(assistants.getAll().any { it.id == "rikka_valid-entry" })
    }

    @Test
    fun validRikkaArchiveOffersBothConfigurationKindsAndWritesSelectedContents() = runBlocking {
        val archive = rikkaArchive(
            """{"providers":[{"id":"provider","type":"openai"}],"assistants":[{"id":"assistant","name":"Imported"}]}""",
        )
        val review = importer.preview(Uri.fromFile(archive))
        assertEquals(setOf(ImportConfigurationKind.Provider, ImportConfigurationKind.Assistant), review.configurationKinds)
        assertTrue(review.diagnostics.errors.isEmpty())
        val id = review.rows.single().conversation.id
        val outcome = importer.execute(review, setOf(id), ConversationImportPolicy.KeepCopy, true, ::copyTitle)
        val report = requireNotNull(outcome as? ConversationImportOutcome.Finished)
        assertEquals(1, report.sessions)
        assertEquals(1, report.diagnostics.providersImported)
        assertEquals(1, report.diagnostics.assistantsImported)
        assertTrue(settings.providersFlow.first().any { it.id == "rikka_provider" })
        assertTrue(assistants.getAll().any { it.id == "rikka_assistant" })
        assertEquals("Imported history", sessions.readMessagesForExport(id).single().content)
    }

    @Test
    fun malformedRikkaArchiveStillAllowsHistoryOnlyImport() = runBlocking {
        val archive = rikkaArchive(
            """{"providers":[{"id":"provider","type":"openai"}],"assistants":[{"id":"assistant"},4]}""",
        )
        val review = importer.preview(Uri.fromFile(archive))
        assertFalse(review.hasConfiguration)
        assertTrue(review.diagnostics.rikkaHubConfigurationMalformed)
        assertFalse(review.diagnostics.rikkaHubHistoryNotImported)
        val id = review.rows.single().conversation.id
        val outcome = importer.execute(review, setOf(id), ConversationImportPolicy.KeepCopy, false, ::copyTitle)
        val report = requireNotNull(outcome as? ConversationImportOutcome.Finished)
        assertEquals(1, report.sessions)
        assertEquals(review.diagnostics, report.diagnostics)
        assertEquals("Imported history", sessions.readMessagesForExport(id).single().content)
        assertFalse(settings.providersFlow.first().any { it.id == "rikka_provider" })
        assertFalse(assistants.getAll().any { it.id == "rikka_assistant" })
    }

    @Test
    fun mixedFileImportsBothSelectionsAndKeepsProviderOnReimport() = runBlocking {
        val file = temporary.newFile("mixed.json").apply {
            writeText("""
                {
                  "indexedDB":{"topics":[{"id":"t1","name":"Sample","messages":[
                    {"role":"user","blocks":[{"type":"main_text","content":"Imported message"}]}
                  ]}]},
                  "providers":[{"id":"review_fixture","name":"Original","models":["model"]}]
                }
            """.trimIndent())
        }
        val review = importer.preview(Uri.fromFile(file))
        assertEquals(setOf(ImportConfigurationKind.Provider), review.configurationKinds)
        val id = review.rows.single().conversation.id
        val outcome = importer.execute(review, setOf(id), ConversationImportPolicy.KeepCopy, true, ::copyTitle)
        val report = requireNotNull(outcome as? ConversationImportOutcome.Finished)
        assertEquals(1, report.sessions)
        assertEquals(1, requireNotNull(report.providerResult).imported)
        assertEquals("Imported message", sessions.readMessagesForExport(id).single().content)

        file.writeText(file.readText().replace("Original", "Replacement"))
        val retry = importer.preview(Uri.fromFile(file))
        assertEquals(ConversationImportConflict.AlreadyImported, retry.rows.single().conflict)
        val retryOutcome = importer.execute(retry, emptySet(), ConversationImportPolicy.KeepCopy, true, ::copyTitle)
        val retryReport = requireNotNull((retryOutcome as? ConversationImportOutcome.Finished)?.providerResult)
        assertEquals(0, retryReport.imported)
        assertEquals(1, retryReport.skipped)
        assertEquals("Original", settings.providersFlow.first().single { it.id == "review_fixture" }.displayName)
        assertEquals(1, database.sessionDao().count())
    }

    @Test
    fun emptyKelivoSettingsAreUnavailableButAssistantSectionCanBeImportedAlone() = runBlocking {
        val file = temporary.newFile("kelivo.zip")
        fun writeArchive(config: String) {
            ZipOutputStream(file.outputStream()).use { archive ->
                mapOf("chats.json" to """{"conversations":[],"messages":[]}""", "settings.json" to config).forEach { (name, content) ->
                    archive.putNextEntry(ZipEntry(name))
                    archive.write(content.toByteArray())
                    archive.closeEntry()
                }
            }
        }
        writeArchive("""{"provider_configs_v1":"{}","assistants_v1":"[]"}""")
        val empty = importer.preview(Uri.fromFile(file))
        assertTrue(empty.rows.isEmpty())
        assertFalse(empty.hasConfiguration)
        assertEquals(setOf(ConversationImportFormat.Kelivo), empty.formats)

        writeArchive("""{"provider_configs_v1":"{}","assistants_v1":"[{\"id\":\"fixture\",\"name\":\"Assistant\"}]"}""")
        val review = importer.preview(Uri.fromFile(file))
        assertEquals(setOf(ImportConfigurationKind.Assistant), review.configurationKinds)
        val result = importer.execute(review, emptySet(), ConversationImportPolicy.KeepCopy, true, ::copyTitle)
        val report = requireNotNull(result as? ConversationImportOutcome.Finished)
        assertEquals(0, report.sessions)
        assertEquals(1, report.diagnostics.assistantsImported)
        assertTrue(assistants.getAll().any { it.id == "kelivo_fixture" })
    }

    @Test
    fun removedConfigurationFileRequiresReviewAndWritesNothing() = runBlocking {
        val file = temporary.newFile("removed-settings.json").apply {
            writeText("""{"assistants":[{"id":"lost","name":"Assistant"}]}""")
        }
        val reviewed = importer.preview(Uri.fromFile(file))
        assertTrue(file.delete())
        val outcome = importer.execute(reviewed, emptySet(), ConversationImportPolicy.KeepCopy, true, ::copyTitle)
        val latest = requireNotNull(outcome as? ConversationImportOutcome.Changed).preview
        assertFalse(latest.hasConfiguration)
        assertTrue(latest.diagnostics.errors.isNotEmpty())
        assertFalse(assistants.getAll().any { it.id == "rikka_lost" })
        assertEquals(0, database.sessionDao().count())
    }

    @Test
    fun confirmationFailureAndCancellationRollBackEarlierSessions() = runBlocking {
        val original = sessions.createSession()
        sessions.renameSession(original, "Shared")
        val review = importer.preview(Uri.fromFile(fixture("First", "Shared")))
        val selection = review.rows.mapTo(linkedSetOf()) { it.conversation.id }
        val firstId = review.rows.first().conversation.id
        val failure = IllegalStateException("Fixture copy allocation failed")
        val cancellation = CancellationException("Fixture cancelled")
        for (problem in listOf(failure, cancellation)) {
            val error = runCatching {
                importer.execute(review, selection, ConversationImportPolicy.KeepCopy, false) { _, _ ->
                    database.openHelper.writableDatabase.query(
                        "SELECT COUNT(*) FROM messages WHERE sessionId = ?",
                        arrayOf(firstId),
                    ).use {
                        assertTrue(it.moveToFirst())
                        assertEquals(1, it.getInt(0))
                    }
                    throw problem
                }
            }.exceptionOrNull()
            assertEquals(problem.javaClass, error?.javaClass)
            assertEquals(problem.message, error?.message)
            assertTrue(generateSequence(error) { it.cause }.any { it === problem })
            assertEquals(listOf(original), sessions.observeAllSessions().first().map { it.id })
            assertEquals(0, database.messageDao().countBySession(firstId))
            assertEquals(0, database.messageFtsDao().countFts())
        }
        val result = importer.execute(review, selection, ConversationImportPolicy.KeepCopy, false, ::copyTitle)
        assertEquals(2, requireNotNull(result as? ConversationImportOutcome.Finished).sessions)
    }

    @Test
    fun failedIndexWriteRollsBackHistoryAndPreventsConfigurationImport() = runBlocking {
        val file = temporary.newFile("unavailable-index.json").apply {
            writeText("""
                {
                  "indexedDB":{"topics":[{"id":"topic","name":"First","messages":[{"role":"user","content":"Imported history"}]}]},
                  "providers":[{"id":"unavailable_index_provider","name":"Fixture","models":["model"]}]
                }
            """.trimIndent())
        }
        val review = importer.preview(Uri.fromFile(file))
        val id = review.rows.single().conversation.id
        database.openHelper.writableDatabase.execSQL("DROP TABLE messages_fts")

        val error = runCatching {
            importer.execute(review, setOf(id), ConversationImportPolicy.KeepCopy, true, ::copyTitle)
        }.exceptionOrNull()
        assertTrue(error is SQLiteException)
        assertEquals(0, database.sessionDao().count())
        assertEquals(0, database.messageDao().countBySession(id))
        assertFalse(settings.providersFlow.first().any { it.id == "unavailable_index_provider" })

        database.openHelper.writableDatabase.execSQL(MessageFtsDdl.createSql(useFts5 = false))
        val retry = importer.execute(review, setOf(id), ConversationImportPolicy.KeepCopy, true, ::copyTitle)
        val report = requireNotNull(retry as? ConversationImportOutcome.Finished)
        assertEquals(1, report.sessions)
        assertEquals(1, requireNotNull(report.providerResult).imported)
        assertEquals("Imported history", sessions.readMessagesForExport(id).single().content)
        assertEquals(1, database.messageFtsDao().countFts())
    }

    @Test
    fun recoveryGenerationChangeRequiresFreshReviewBeforeWriting() = runBlocking {
        val review = importer.preview(Uri.fromFile(fixture("Shared")))
        val id = review.rows.single().conversation.id
        assertTrue(ProcessWriteGate.begin())
        try {
            assertTrue(ProcessWriteGate.restoring)
        } finally {
            ProcessWriteGate.end()
        }

        val outcome = importer.execute(review, setOf(id), ConversationImportPolicy.KeepCopy, false, ::copyTitle)
        val updated = requireNotNull(outcome as? ConversationImportOutcome.Changed).preview
        assertTrue(updated.generation > review.generation)
        assertEquals(0, database.sessionDao().count())
        assertEquals(0, database.messageDao().countBySession(id))

        val retry = importer.execute(updated, setOf(id), ConversationImportPolicy.KeepCopy, false, ::copyTitle)
        assertEquals(1, requireNotNull(retry as? ConversationImportOutcome.Finished).sessions)
        assertEquals("Imported 0", sessions.readMessagesForExport(id).single().content)
    }

    @Test
    fun differentMessageVersionsRemainIsolatedAndLocalIdentifiersAreIgnored() {
        val a = UIMessage(role = MessageRole.USER, content = "first", createdAt = 1)
        val b = UIMessage(role = MessageRole.USER, content = "first", createdAt = 1)
        val id = reviewedConversationId("source", "external-id", "original title", listOf(a))
        assertEquals(id, reviewedConversationId("source", "external-id", "renamed title", listOf(b)))
        assertNotEquals(id, reviewedConversationId("source", "external-id", "original title", listOf(a.copy(content = "edited"))))
        assertNotEquals(id, reviewedConversationId("another", "external-id", "original title", listOf(a)))
    }

    @Test
    fun generatedCopyNameLeavesReviewedOriginalTitlesAvailable() {
        val occupied = hashSetOf("shared")
        val reserved = setOf("shared", "shared (copy 1)")
        assertEquals("Shared (copy 2)", nextImportTitle("Shared", occupied, reserved, ::copyTitle))
        assertFalse("shared (copy 1)" in occupied)
    }

    private fun rikkaArchive(configuration: String): File {
        val history = temporary.newFile("rikka-history.db")
        SQLiteDatabase.openOrCreateDatabase(history, null).use { sqlite ->
            sqlite.execSQL("CREATE TABLE ConversationEntity (id TEXT, title TEXT, assistant_id TEXT, nodes TEXT)")
            sqlite.execSQL(
                "INSERT INTO ConversationEntity VALUES (?, ?, ?, ?)",
                arrayOf(
                    "history", "Imported", "assistant",
                    """[{"messages":[{"role":"user","parts":[{"type":"text","text":"Imported history"}]}]}]""",
                ),
            )
        }
        return temporary.newFile("rikka.zip").apply {
            ZipOutputStream(outputStream()).use { archive ->
                archive.putNextEntry(ZipEntry("settings.json"))
                archive.write(configuration.toByteArray())
                archive.closeEntry()
                archive.putNextEntry(ZipEntry("rikka_hub.db"))
                history.inputStream().use { it.copyTo(archive) }
                archive.closeEntry()
            }
        }
    }

    private fun fixture(vararg titles: String): File = temporary.newFile("export.json").apply {
        writeText(titles.mapIndexed { index, title ->
            """
            {
              "id":"sample-$index","title":"$title","current_node":"msg",
              "mapping":{"msg":{"parent":null,"message":{
                "author":{"role":"user"},"content":{"parts":["Imported $index"]},"create_time":10.0
              }}}
            }
            """.trimIndent()
        }.joinToString(prefix = "[", postfix = "]"))
    }

    private fun copyTitle(title: String, index: Int): String = "$title (copy $index)"
}
