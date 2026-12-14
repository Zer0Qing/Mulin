package io.zer0.muse.ui.settings

import android.app.Application
import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.test.core.app.ApplicationProvider
import io.mockk.coEvery
import io.mockk.mockk
import io.zer0.muse.R
import io.zer0.muse.data.audit.AuditLogDao
import io.zer0.muse.data.audit.AuditLogEntity
import io.zer0.muse.data.audit.AuditLogger
import io.zer0.muse.ui.common.feedback.MuseToast
import io.zer0.muse.ui.theme.MuseTheme
import io.zer0.muse.util.RuntimeLocaleProvider
import io.zer0.muse.util.withAppLanguage
import kotlinx.coroutines.CompletableDeferred
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.koin.compose.KoinIsolatedContext
import org.koin.dsl.koinApplication
import org.koin.dsl.module
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, qualifiers = "en-w360dp-h720dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class SettingsAsyncResourceLocaleTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun auditClearFailureUsesTheLanguageActiveWhenTheOperationCompletes() {
        val deleteStarted = CompletableDeferred<Unit>()
        val finishDelete = CompletableDeferred<Unit>()
        val auditDao = mockk<AuditLogDao>()
        coEvery { auditDao.query(Int.MAX_VALUE, 0) } returns listOf(
            AuditLogEntity(id = 1L, timestamp = 0L, category = "system", action = "fixture"),
        )
        coEvery { auditDao.deleteAll() } coAnswers {
            deleteStarted.complete(Unit)
            finishDelete.await()
            throw IllegalStateException("Could not delete the test audit log")
        }
        val services = koinApplication { modules(module { single { AuditLogger(auditDao) } }) }
        val context = ApplicationProvider.getApplicationContext<Context>()
        val english = context.withAppLanguage("en")
        val chinese = context.withAppLanguage("zh")
        val clearInEnglish = english.getString(R.string.audit_log_clear)
        val clearInChinese = chinese.getString(R.string.audit_log_clear)
        val errorInChinese = chinese.getString(R.string.settings_fix_clear_failed)
        var language by mutableStateOf("en")

        MuseToast.clear()
        try {
            assertNotEquals(english.getString(R.string.settings_fix_clear_failed), errorInChinese)
            compose.setContent {
                KoinIsolatedContext(services) {
                    RuntimeLocaleProvider(lang = language) {
                        MuseTheme(darkTheme = false) {
                            AuditLogPage(onBack = {})
                        }
                    }
                }
            }

            compose.onNodeWithTag(SETTINGS_SCROLL_CONTAINER_TAG).performScrollToNode(hasText(clearInEnglish))
            compose.onNodeWithText(clearInEnglish).performClick()
            val confirmButton = hasAnyAncestor(isDialog()) and
                SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button)
            compose.onNode(hasText(clearInEnglish) and confirmButton).performClick()
            compose.waitUntil(timeoutMillis = 5_000) { deleteStarted.isCompleted }

            compose.runOnIdle { language = "zh" }
            compose.onNode(hasText(clearInChinese) and confirmButton).assertExists()
            assertNull(MuseToast.message.value)
            compose.runOnIdle { finishDelete.complete(Unit) }

            compose.waitUntil(timeoutMillis = 5_000) { MuseToast.message.value != null }
            assertEquals(errorInChinese, MuseToast.message.value?.text)
        } finally {
            finishDelete.cancel()
            services.close()
            MuseToast.clear()
        }
    }
}
