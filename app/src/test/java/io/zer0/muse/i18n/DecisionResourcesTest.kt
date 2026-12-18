package io.zer0.muse.i18n

import android.content.Context
import android.content.res.Configuration
import android.content.res.Resources
import androidx.test.core.app.ApplicationProvider
import io.zer0.common.Result
import io.zer0.common.resultOf
import io.zer0.muse.R
import io.zer0.muse.ui.memory.pinnedDedupMessage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.IOException
import java.util.Locale

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "zh")
class DecisionResourcesTest {
    private val locales = listOf("zh", "en", "ja", "ko", "ru", "es", "pt-BR")

    private fun resources(tag: String): Resources {
        val app = ApplicationProvider.getApplicationContext<Context>()
        val configuration = Configuration(app.resources.configuration).apply {
            setLocale(Locale.forLanguageTag(tag))
        }
        return app.createConfigurationContext(configuration).resources
    }

    @Test
    fun consentNamesCloudProcessingAndApprovalIdentifiesBothTargets() {
        val cloud = mapOf("ja" to "クラウド", "ko" to "클라우드", "ru" to "облач", "es" to "nube", "pt-BR" to "nuvem")
        cloud.forEach { (tag, term) ->
            val res = resources(tag)
            for (key in listOf(R.string.device_context_city_consent, R.string.device_context_health_consent)) {
                assertTrue(tag, res.getString(key).contains(term))
            }
            val target = res.getString(R.string.agent_mcp_approval_target, "TestServer", "TestTool")
            assertTrue(tag, "TestServer" in target && "TestTool" in target)
            assertNotEquals(tag, res.getString(R.string.agent_mcp_approval_allow_once), res.getString(R.string.agent_mcp_approval_reject))
            assertNotEquals(tag, res.getString(R.string.tool_approval_always_approve), res.getString(R.string.tool_approval_confirm_always))
        }
    }

    @Test
    fun successNeedsNoArgumentAndDocumentReviewTakesOneCategory() {
        locales.forEach { tag ->
            val res = resources(tag)
            assertFalse(tag, '%' in res.getString(R.string.settings_rag_onnx_picked))
            assertTrue(tag, "TestCategory" in res.getString(R.string.settings_sticker_review_hint, "TestCategory"))
            val stats = res.getString(R.string.tools_settings_stats, 91, 82, 73, 64, 55)
            assertTrue(tag, listOf("91", "82", "73", "64", "55").all { it in stats })
        }
    }

    @Test
    fun deleteAndClearCountStickersIndividually() {
        val forbidden = mapOf("ja" to "パック", "ko" to "팩", "ru" to "набор", "pt-BR" to "pacote", "zh" to "表情包")
        forbidden.forEach { (tag, pack) ->
            val res = resources(tag)
            val keys = listOf(
                R.string.settings_sticker_batch_confirm_content,
                R.string.settings_sticker_cleared_toast,
                R.string.settings_sticker_deleted_toast,
            )
            for (key in keys) {
                for (count in listOf(1, 2)) {
                    val text = res.getString(key, count)
                    assertTrue(text, count.toString() in text)
                    assertFalse(text, text.contains(pack, ignoreCase = true))
                }
            }
            assertFalse(tag, res.getString(R.string.settings_sticker_clear_all_confirm_content).contains(pack, ignoreCase = true))
        }
    }

    @Test
    fun sharingAndStatusCountsSelectRussianFormsAndFormatInEveryLocale() {
        val counts = listOf(1, 2, 5, 21, 22, 25)
        val keys = mapOf(
            R.plurals.chat_shared_attachments_failed to listOf("файл", "файла", "файлов"),
            R.plurals.chat_status_remaining to listOf("запись", "записи", "записей"),
            R.plurals.agent_status_count to listOf("обновление", "обновления", "обновлений"),
        )
        locales.forEach { tag ->
            val res = resources(tag)
            keys.forEach { (id, endings) ->
                counts.forEachIndexed { index, n ->
                    val value = res.getQuantityString(id, n, n)
                    assertTrue(value, n.toString() in value)
                    if (tag == "ru") assertTrue(value, value.endsWith(endings[index % endings.size]))
                }
            }
        }
    }

    @Test
    fun pinnedDedupReportsFailureSeparatelyUsingTheSelectedLanguage() {
        val failure = resultOf<Int> { throw IOException("test failure") }
        val english = resources("en")
        assertNotEquals(resources("zh").pinnedDedupMessage(failure), english.pinnedDedupMessage(failure))
        assertEquals(english.getString(R.string.memory_pinned_dedup_failed), english.pinnedDedupMessage(failure))
        assertEquals(english.getString(R.string.memory_pinned_dedup_none), english.pinnedDedupMessage(Result.Success(0)))
        assertEquals("Merged 1 duplicate pinned item", english.pinnedDedupMessage(Result.Success(1)))
        assertEquals("Merged 2 duplicate pinned items", english.pinnedDedupMessage(Result.Success(2)))
    }
}
