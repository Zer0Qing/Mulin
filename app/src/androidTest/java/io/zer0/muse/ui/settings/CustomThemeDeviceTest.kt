package io.zer0.muse.ui.settings

import android.content.Context
import android.net.Uri
import androidx.activity.ComponentActivity
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.core.app.ActivityOptionsCompat
import androidx.core.graphics.ColorUtils
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.zer0.common.AppJson
import io.zer0.muse.R
import io.zer0.muse.data.AppearanceSettingsStore
import io.zer0.muse.ui.common.feedback.MuseToast
import io.zer0.muse.ui.common.feedback.MuseToastHost
import io.zer0.muse.ui.theme.CustomTheme
import io.zer0.muse.ui.theme.MuseTheme
import java.io.File
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class CustomThemeDeviceTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val appearance = AppearanceSettingsStore(context)

    @Test
    fun editorKeepsItsDraftAndPreventsSavingInvalidHsl() = withOriginalThemes {
        val restoration = StateRestorationTester(compose)
        restoration.setContent { ThemeSettings() }
        click(R.string.settings_theme_custom_add)
        val name = "Editable ${UUID.randomUUID()}"
        editorField(0).performTextReplacement(name)
        hslField().performScrollTo().performTextReplacement("hsl(25 105% 40%)")
        inDialog(label(R.string.common_save)).assertIsNotEnabled()
        await(label(R.string.settings_theme_custom_hsl_error))

        restoration.emulateSavedInstanceStateRestore()
        await(name)
        inDialog(label(R.string.common_save)).assertIsNotEnabled()
        hslField().performScrollTo().performTextReplacement("hsl(25 1% 40%)")
        inDialog(label(R.string.common_save)).performClick()
        compose.waitUntil(10_000) { runBlocking { appearance.customThemesFlow.first().any { it.name == name } } }
        val saved = runBlocking { appearance.customThemesFlow.first().single { it.name == name } }
        val expected = ColorUtils.HSLToColor(floatArrayOf(25f, 0.01f, 0.4f)).toLong() and 0xFFFFFFFFL
        assertEquals(expected, saved.primaryColorArgb)
        assertNotEquals(saved.id, runBlocking { appearance.themeIdFlow.first() })
    }

    @Test
    fun importPreviewCanBeCancelledSavedOrApplied() = withOriginalThemes {
        val fixtureId = UUID.randomUUID()
        val original = CustomTheme(id = "device-$fixtureId", name = "Original $fixtureId")
        val revised = original.copy(name = "Imported $fixtureId", primaryColorArgb = 0xFFBA2810L)
        val file = File(context.cacheDir, "$fixtureId.json")
        val picker = ThemePicker()
        try {
            runBlocking {
                appearance.upsertCustomTheme(original)
                appearance.saveThemeId(original.id)
                appearance.saveDynamicColor(true)
            }
            compose.setContent {
                CompositionLocalProvider(LocalActivityResultRegistryOwner provides picker) { ThemeSettings() }
            }
            file.writeText("{\"unrelated\":true}")
            pick(picker, file)
            await(label(R.string.settings_theme_custom_invalid_file))

            file.writeText(AppJson.encodeToString(CustomTheme.serializer(), revised))
            pick(picker, file)
            await(label(R.string.settings_theme_custom_import_copy))
            inDialog(label(R.string.settings_theme_dark)).performClick()
            inDialog(label(R.string.common_cancel)).performClick()
            assertFalse(runBlocking { appearance.customThemesFlow.first().any { it.name == revised.name } })

            pick(picker, file)
            await(label(R.string.settings_theme_custom_import_copy))
            inDialog(label(R.string.settings_theme_custom_import_only)).performClick()
            compose.waitUntil(10_000) { runBlocking { appearance.customThemesFlow.first().any { it.name == revised.name } } }
            val saved = runBlocking { appearance.customThemesFlow.first().single { it.name == revised.name } }
            assertNotEquals(original.id, saved.id)
            assertEquals(original.id, runBlocking { appearance.themeIdFlow.first() })
            assertTrue(runBlocking { appearance.dynamicColorFlow.first() })

            pick(picker, file)
            await(label(R.string.settings_theme_custom_import_copy))
            inDialog(label(R.string.settings_theme_custom_apply_import)).performClick()
            compose.waitUntil(10_000) { runBlocking { appearance.themeIdFlow.first() == saved.id } }
            assertFalse(runBlocking { appearance.dynamicColorFlow.first() })
            await("Theme probe ${saved.generateColorScheme(false).primary.toArgb()}")
            compose.onNodeWithText(revised.name).assertIsSelected()
            assertEquals(1, runBlocking { appearance.customThemesFlow.first().count { it.name == revised.name } })
        } finally {
            file.delete()
        }
    }

    @Composable
    private fun ThemeSettings() {
        val themes by appearance.customThemesFlow.collectAsStateWithLifecycle(initialValue = emptyList())
        val selected by appearance.themeIdFlow.collectAsStateWithLifecycle(initialValue = AppearanceSettingsStore.DEFAULT_THEME_ID)
        val dynamic by appearance.dynamicColorFlow.collectAsStateWithLifecycle(initialValue = false)
        MuseTheme(darkTheme = false, themeId = selected, dynamicColor = dynamic, customThemes = themes) {
            Box {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    Text("Theme probe ${MaterialTheme.colorScheme.primary.toArgb()}")
                    CustomThemeSection(appearance, selected.takeUnless { dynamic }.orEmpty(), false, false)
                }
                MuseToastHost()
            }
        }
    }

    private fun editorField(index: Int) = compose.onAllNodes(hasSetTextAction() and hasAnyAncestor(isDialog()))[index]

    private fun hslField() = editorField(1)

    private fun click(resource: Int) = compose.onNodeWithText(label(resource)).performScrollTo().performClick()

    private fun await(text: String) =
        compose.waitUntil(10_000) { compose.onAllNodes(hasText(text), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty() }

    private fun label(resource: Int) = context.getString(resource)

    private fun inDialog(text: String) = compose.onNode(hasText(text) and hasAnyAncestor(isDialog()))

    private fun pick(picker: ThemePicker, file: File) {
        click(R.string.settings_theme_custom_import)
        compose.waitUntil(10_000) { picker.requestCode.get() != 0 }
        compose.runOnUiThread { picker.deliver(Uri.fromFile(file)) }
    }

    private fun withOriginalThemes(block: () -> Unit) {
        val themes = runBlocking { appearance.customThemesFlow.first() }
        val selected = runBlocking { appearance.themeIdFlow.first() }
        val dynamic = runBlocking { appearance.dynamicColorFlow.first() }
        try {
            block()
        } finally {
            MuseToast.clear()
            runBlocking {
                appearance.saveCustomThemes(themes)
                appearance.saveThemeId(selected)
                appearance.saveDynamicColor(dynamic)
            }
        }
    }

    private class ThemePicker : ActivityResultRegistryOwner {
        val requestCode = AtomicInteger()
        override val activityResultRegistry = object : ActivityResultRegistry() {
            override fun <I, O> onLaunch(
                requestCode: Int,
                contract: ActivityResultContract<I, O>,
                input: I,
                options: ActivityOptionsCompat?,
            ) {
                check((input as? Array<*>)?.contains("application/json") == true)
                this@ThemePicker.requestCode.set(requestCode)
            }
        }

        fun deliver(uri: Uri) {
            check(activityResultRegistry.dispatchResult(requestCode.getAndSet(0), uri))
        }
    }
}
