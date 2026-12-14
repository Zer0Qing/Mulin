package io.zer0.muse.data.`import`

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RikkaHubArchiveRecognitionTest {
    @Test
    fun reportsHistoryInRootAndWrappedBackups() {
        for (prefix in listOf("", "backup/")) {
            val settings = "${prefix}settings.json"
            val history = "${prefix}rikka_hub.db"
            assertEquals(RikkaHubArchiveKind.HISTORY_PRESENT, recognizeRikkaHubArchive(listOf(settings, history), settings))
            assertEquals(RikkaHubArchiveKind.HISTORY_PRESENT, recognizeRikkaHubArchive(listOf(settings, history, "$history-wal"), settings))
        }
    }

    @Test
    fun rejectsUnrecognizedConfigurationBeforeAnyImport() {
        for (text in listOf(
            """{}""",
            """{"name":"unknown"}""",
            """{"providers":[{}]}""",
            """{"providers":[{"type":"other-app"}]}""",
        )) {
            assertEquals(text, RikkaHubConfiguration.Unrecognized, validation(text))
        }
        assertEquals(RikkaHubConfiguration.Empty, validation("""{"providers":[],"assistants":[]}"""))
        assertEquals(RikkaHubConfiguration.Malformed, validation("""{"assistants":[4]}"""))
    }

    @Test
    fun rejectsMalformedSectionEvenWhenTheOtherSectionIsRecognized() {
        for (text in listOf(
            """{"providers":[{"type":"openai"}],"assistants":[{"id":"valid"},4]}""",
            """{"providers":[{"type":"openai"}],"assistants":null}""",
            """{"providers":[4],"assistants":[{"id":"valid"}]}""",
            """{"providers":{},"assistants":[{"id":"valid"}]}""",
        )) {
            assertEquals(text, RikkaHubConfiguration.Malformed, validation(text))
        }
    }

    @Test
    fun reportsOnlyNonemptySectionsAfterValidation() {
        val provider = validation("""{"providers":[{"type":"openai","models":[]}],"assistants":[]}""")
        val mixed = validation("""{"providers":[{"type":"openai"}],"assistants":[{"id":"valid"}]}""")
        assertEquals(setOf(ImportConfigurationKind.Provider), (provider as? RikkaHubConfiguration.Ready)?.kinds)
        assertEquals(setOf(ImportConfigurationKind.Provider, ImportConfigurationKind.Assistant), (mixed as? RikkaHubConfiguration.Ready)?.kinds)
    }

    @Test
    fun doesNotOfferASectionThatContainsOnlyEmptyRecords() {
        val assistants = requireNotNull(
            validation("""{"providers":[{}],"assistants":[{},{"id":"assistant"}]}""") as? RikkaHubConfiguration.Ready,
        )
        assertEquals(setOf(ImportConfigurationKind.Assistant), assistants.kinds)
        assertEquals(0, assistants.providers.orEmpty().size)
        assertEquals(1, assistants.assistants.orEmpty().size)

        val providers = requireNotNull(
            validation("""{"providers":[{},{"type":"openai"}],"assistants":[{}]}""") as? RikkaHubConfiguration.Ready,
        )
        assertEquals(setOf(ImportConfigurationKind.Provider), providers.kinds)
        assertEquals(1, providers.providers.orEmpty().size)
        assertEquals(0, providers.assistants.orEmpty().size)
    }

    @Test
    fun standaloneSettingsWithBothCategoriesCanBeRecognizedWithoutBaseUrl() {
        val root = Json.parseToJsonElement(
            """{"providers":[{"id":"provider","type":"openai","models":[]}],"assistants":[{"id":"assistant","name":"Assistant"}]}""",
        ).jsonObject
        val configuration = requireNotNull(validateRikkaHubConfiguration(root) as? RikkaHubConfiguration.Ready)
        assertTrue(configuration.isStandaloneRikkaHubSettings(root))
    }

    @Test
    fun sharedCredentialDoesNotOverrideStandaloneSettingsWithBothCategories() {
        val root = Json.parseToJsonElement(
            """
                {
                  "providers":[{"id":"provider","type":"openai","apiKey":"fixture-only","models":[{"modelId":"fixture-model"}]}],
                  "assistants":[{"id":"assistant","name":"Assistant"}]
                }
            """.trimIndent(),
        ).jsonObject
        val configuration = requireNotNull(validateRikkaHubConfiguration(root) as? RikkaHubConfiguration.Ready)
        assertEquals(setOf(ImportConfigurationKind.Provider, ImportConfigurationKind.Assistant), configuration.kinds)
        assertTrue(configuration.isStandaloneRikkaHubSettings(root))
    }

    @Test
    fun standaloneSettingsKeepExistingDesktopAndProviderOnlyRoutes() {
        for (text in listOf(
            """{"providers":[{"id":"provider","type":"openai","models":[]}]}""",
            """{"providers":[{"id":"provider","type":"openai","models":[]}],"assistants":[{}]}""",
            """{"providers":[{"id":"provider","type":"openai","models":["model"]}],"assistants":[{"name":"Assistant"}]}""",
            """{"providers":[{"id":"provider","type":"openai","models":[{"id":"model"}]}],"assistants":[{"name":"Assistant"}]}""",
            """{"providers":[{"id":"provider","type":"openai","apiHost":"https://fixture.invalid","models":[]}],"assistants":[{"name":"Assistant"}]}""",
            """{"providers":[{"id":"provider","type":"openai","models":[]}],"assistants":[{"name":"Assistant"}],"settings":{"other":{"models":["m"]}}}""",
            """{"providers":[{"id":"provider","type":"openai","apiKey":"fixture-only"}]}""",
            """{"providers":[{"id":"provider","type":"openai","apiKey":"fixture-only","models":[{"id":"model"}]}],"assistants":[{"name":"Assistant"}]}""",
            """{"providers":[{"id":"provider","type":"openai","key":"fixture-only"}],"assistants":[{"name":"Assistant"}]}""",
        )) {
            val root = Json.parseToJsonElement(text).jsonObject
            val configuration = requireNotNull(validateRikkaHubConfiguration(root) as? RikkaHubConfiguration.Ready)
            assertFalse(text, configuration.isStandaloneRikkaHubSettings(root))
        }
    }

    private fun validation(text: String) = validateRikkaHubConfiguration(Json.parseToJsonElement(text).jsonObject)

    @Test
    fun distinguishesSettingsOnlyFromAmbiguousMalformedArchives() {
        val settings = "settings.json"
        val db = "rikka_hub.db"
        assertEquals(RikkaHubArchiveKind.SETTINGS_ONLY, recognizeRikkaHubArchive(listOf(settings, "images/example"), settings))
        for (paths in listOf(
            listOf(db),
            listOf(settings, settings),
            listOf(settings, "other/$settings", db),
            listOf(settings, db, db),
            listOf(settings, "$db-wal"),
            listOf(settings, "other/$db"),
            listOf(settings, db, "other/$db-wal"),
        )) {
            assertEquals(paths.toString(), RikkaHubArchiveKind.INVALID, recognizeRikkaHubArchive(paths, settings))
        }
    }
}
