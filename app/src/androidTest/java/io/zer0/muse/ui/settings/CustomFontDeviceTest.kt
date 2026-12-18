package io.zer0.muse.ui.settings

import android.content.Context
import android.net.Uri
import androidx.activity.ComponentActivity
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.font.FontFamily
import androidx.core.app.ActivityOptionsCompat
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.zer0.common.ProcessWriteGate
import io.zer0.muse.R
import io.zer0.muse.data.CustomFontReference
import io.zer0.muse.data.CustomFontStore
import io.zer0.muse.data.SettingsRepository
import io.zer0.muse.ui.theme.MuseTheme
import io.zer0.muse.ui.theme.rememberAppFontFamily
import java.io.File
import java.io.RandomAccessFile
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.koin.core.context.GlobalContext

@RunWith(AndroidJUnit4::class)
class CustomFontDeviceTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val settings get() = GlobalContext.get().get<SettingsRepository>()

    @Test
    fun previewCancelMalformedFilesApplyReplaceAndResetUseTheRealAppFont() {
        val previous = readFont()
        val picker = FontPicker()
        val fixtureId = UUID.randomUUID()
        val first = File(context.cacheDir, "Carrois-${fixtureId}.ttf")
        val second = File(context.cacheDir, "Ahom-${fixtureId}.otf")
        val invalid = File(context.cacheDir, "invalid-${fixtureId}.ttf")
        val oversized = File(context.cacheDir, "large-${fixtureId}.otf")
        try {
            File("/system/fonts/CarroisGothicSC-Regular.ttf").copyTo(first)
            File("/system/fonts/NotoSansAhom-Regular.otf").copyTo(second)
            invalid.writeText("not a font")
            RandomAccessFile(oversized, "rw").use { it.setLength(CustomFontStore.MAX_MIB * 1024L * 1024L + 1L) }
            assertTrue(writeSetting(previous, null))
            compose.setContent {
                val current = rememberAppFontFamily(settings)
                MuseTheme(bodyFontFamily = current) {
                    CompositionLocalProvider(LocalActivityResultRegistryOwner provides picker) {
                        Column {
                            Text(APP_SAMPLE, style = MaterialTheme.typography.bodyMedium)
                            CustomFontSection(settings.appearance)
                        }
                    }
                }
            }
            await(label(R.string.settings_font_body_default))
            assertEquals(FontFamily.Default, familyUsedByApp())

            pick(R.string.settings_font_import, picker, first)
            await(label(R.string.settings_font_preview_title))
            inDialog(first.name).assertExists()
            assertNull(readFont())
            inDialog(label(R.string.common_cancel)).performClick()
            assertNull(readFont())

            pick(R.string.settings_font_import, picker, first)
            await(label(R.string.settings_font_preview_title))
            inDialog(label(R.string.settings_font_apply)).performClick()
            compose.waitUntil(10_000) { readFont()?.displayName == first.name }
            val applied = requireNotNull(readFont())
            assertTrue(File(applied.path).readBytes().contentEquals(first.readBytes()))
            await(first.name)
            compose.waitUntil(10_000) { familyUsedByApp() != FontFamily.Default }
            val firstFamily = familyUsedByApp()

            pick(R.string.settings_font_replace, picker, invalid)
            await(label(R.string.settings_font_import_failed))
            assertEquals(applied, readFont())
            assertTrue(File(applied.path).isFile)
            pick(R.string.settings_font_replace, picker, oversized)
            await(context.getString(R.string.settings_font_too_large, CustomFontStore.MAX_MIB))
            assertEquals(applied, readFont())

            pick(R.string.settings_font_replace, picker, second)
            await(label(R.string.settings_font_preview_title))
            inDialog(second.name).assertExists()
            inDialog(label(R.string.settings_font_apply)).performClick()
            compose.waitUntil(10_000) { readFont()?.displayName == second.name && !File(applied.path).exists() }
            val replacement = requireNotNull(readFont())
            assertNotEquals(applied.path, replacement.path)
            assertTrue(replacement.path.endsWith(".otf"))
            await(second.name)
            compose.waitUntil(10_000) {
                val font = familyUsedByApp()
                font != FontFamily.Default && font != firstFamily
            }

            compose.onNodeWithText(label(R.string.settings_font_clear)).performClick()
            compose.waitUntil(10_000) { readFont() == null && !File(replacement.path).exists() }
            await(label(R.string.settings_font_body_default))
            assertEquals(FontFamily.Default, familyUsedByApp())
        } finally {
            val current = readFont()
            if (writeSetting(current, previous) && current != null && current != previous) {
                CustomFontStore.discardPrevious(context, current)
            }
            listOf(first, second, invalid, oversized).forEach { it.delete() }
        }
    }

    private fun pick(action: Int, picker: FontPicker, file: File) {
        compose.onNodeWithText(label(action)).performClick()
        compose.waitUntil(10_000) { picker.requestCode.get() != 0 }
        compose.runOnUiThread { picker.deliver(Uri.fromFile(file)) }
    }

    private fun familyUsedByApp(): FontFamily? {
        val result = mutableListOf<TextLayoutResult>()
        compose.onNodeWithText(APP_SAMPLE).performSemanticsAction(SemanticsActions.GetTextLayoutResult) { action ->
            assertTrue(action(result))
        }
        return result.single().layoutInput.style.fontFamily
    }

    private fun readFont() = runBlocking { settings.appearance.customFontFlow.first() }

    private fun writeSetting(previous: CustomFontReference?, next: CustomFontReference?) = runBlocking {
        settings.appearance.replaceCustomFont(previous, next, ProcessWriteGate.generation)
    }

    private fun inDialog(text: String) = compose.onNode(hasText(text) and hasAnyAncestor(isDialog()))

    private fun await(text: String) =
        compose.waitUntil(10_000) { compose.onAllNodes(hasText(text), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty() }

    private fun label(resource: Int) = context.getString(resource)

    private class FontPicker : ActivityResultRegistryOwner {
        val requestCode = AtomicInteger()
        override val activityResultRegistry = object : ActivityResultRegistry() {
            override fun <I, O> onLaunch(
                requestCode: Int,
                contract: ActivityResultContract<I, O>,
                input: I,
                options: ActivityOptionsCompat?,
            ) {
                assertTrue((input as? Array<*>)?.contains("font/*") == true)
                this@FontPicker.requestCode.set(requestCode)
            }
        }

        fun deliver(uri: Uri) {
            check(activityResultRegistry.dispatchResult(requestCode.getAndSet(0), uri))
        }
    }

    private companion object {
        const val APP_SAMPLE = "Font fixture sample text"
    }
}
