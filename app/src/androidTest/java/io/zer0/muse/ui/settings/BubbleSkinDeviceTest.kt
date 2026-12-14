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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.dp
import androidx.core.app.ActivityOptionsCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.zer0.common.AppJson
import io.zer0.muse.R
import io.zer0.muse.data.ChatPreferences
import io.zer0.muse.ui.common.feedback.MuseToast
import io.zer0.muse.ui.common.feedback.MuseToastHost
import io.zer0.muse.ui.theme.BubbleRole
import io.zer0.muse.ui.theme.BubbleRoleStyle
import io.zer0.muse.ui.theme.BubbleSkin
import io.zer0.muse.ui.theme.BubbleSkinCatalog
import io.zer0.muse.ui.theme.BubbleSkinLibrary
import io.zer0.muse.ui.theme.BubbleSkinStore
import io.zer0.muse.ui.theme.MuseTheme
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.io.RandomAccessFile
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger

@RunWith(AndroidJUnit4::class)
class BubbleSkinDeviceTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private val context = ApplicationProvider.getApplicationContext<Context>()

    @Test
    fun skinNamesShowTheirDistinctSuffixesOnANarrowPage() {
        val prefix = "Shared skin name ".repeat(6)
        val style = BubbleRoleStyle(surfaceArgb = 0xFF1B2A38L, contentArgb = 0xFFF2F7FBL)
        val first = BubbleSkin(
            id = "skin-first", name = prefix + "First", author = "Same author", light = mapOf(BubbleRole.USER to style),
        )
        val second = first.copy(id = "skin-second", name = prefix + "Second")
        val store = BubbleSkinStore(context)
        compose.setContent {
            MuseTheme(darkTheme = false) {
                Column(Modifier.width(240.dp).verticalScroll(rememberScrollState())) {
                    BubbleSkinSection(
                        ChatPreferences(), defaultDark = false, store = store,
                        library = BubbleSkinLibrary(customSkins = listOf(first, second)),
                    )
                }
            }
        }

        listOf(first.name, second.name).forEach { name ->
            val layouts = mutableListOf<TextLayoutResult>()
            compose.onNodeWithText(name, useUnmergedTree = true).performScrollTo()
                .performSemanticsAction(SemanticsActions.GetTextLayoutResult) { read -> read(layouts) }
            val layout = layouts.single()
            assertFalse(layout.hasVisualOverflow)
            assertEquals(name.length, layout.getLineEnd(layout.lineCount - 1, visibleEnd = true))
        }
    }

    @Test
    fun previewCancelSaveAndApplyUseSeparateChoicesAndPreserveTheOriginal() {
        val store = BubbleSkinStore(context)
        val originalSelection = runBlocking { store.selectedSkinIdFlow.first() }
        val picker = SkinPicker()
        val fixtureId = UUID.randomUUID()
        val name = "Skin $fixtureId"
        val style = BubbleRoleStyle(surfaceArgb = 0xFF1B2A38L, contentArgb = 0xFFF2F7FBL)
        val original = BubbleSkin(id = "skin-$fixtureId", name = name, light = mapOf(BubbleRole.USER to style))
        val edited = original.copy(light = mapOf(BubbleRole.USER to style.copy(radiusDp = 30f, fontScale = 1.3f)))
        val valid = File(context.cacheDir, "$fixtureId.json")
        val invalid = File(context.cacheDir, "$fixtureId-invalid.json")
        val oversized = File(context.cacheDir, "$fixtureId-large.json")
        try {
            valid.writeText(AppJson.encodeToString(BubbleSkin.serializer(), original))
            invalid.writeText("{broken")
            RandomAccessFile(oversized, "rw").use { it.setLength(128L * 1024L + 1L) }
            runBlocking { store.saveSelectedSkinId(BubbleSkinCatalog.DEFAULT_SKIN_ID) }
            compose.setContent {
                MuseTheme(darkTheme = false) {
                    CompositionLocalProvider(LocalActivityResultRegistryOwner provides picker) {
                        Box {
                            Column(Modifier.verticalScroll(rememberScrollState())) {
                                val library = store.libraryFlow.collectAsStateWithLifecycle(initialValue = BubbleSkinLibrary())
                                BubbleSkinSection(ChatPreferences(), defaultDark = false, store = store, library = library.value)
                            }
                            MuseToastHost()
                        }
                    }
                }
            }

            pick(picker, invalid)
            await(label(R.string.settings_bubble_skin_invalid_file))
            pick(picker, oversized)
            await(context.getString(R.string.settings_bubble_skin_file_too_large, 128))
            assertFalse(runBlocking { store.customSkinsFlow.first().any { it.name == name } })

            pick(picker, valid)
            await(name)
            inDialog(label(R.string.settings_theme_dark)).performClick()
            inDialog(label(R.string.common_cancel)).performClick()
            assertFalse(runBlocking { store.customSkinsFlow.first().any { it.name == name } })

            pick(picker, valid)
            await(name)
            inDialog(label(R.string.settings_bubble_skin_import_only)).performClick()
            compose.waitUntil(10_000) { runBlocking { store.customSkinsFlow.first().contains(original) } }
            assertNull(runBlocking { store.selectedSkinFlow.first() })
            compose.onNodeWithText(name).performScrollTo().performClick()
            compose.waitUntil(10_000) { runBlocking { store.selectedSkinFlow.first() == original } }

            valid.writeText(AppJson.encodeToString(BubbleSkin.serializer(), edited))
            pick(picker, valid)
            await(label(R.string.settings_bubble_skin_import_copy))
            inDialog(label(R.string.settings_bubble_skin_import_apply)).performClick()
            compose.waitUntil(10_000) { runBlocking { store.selectedSkinFlow.first()?.light == edited.light } }
            val applied = requireNotNull(runBlocking { store.selectedSkinFlow.first() })
            assertNotEquals(original.id, applied.id)
            assertEquals(setOf(original, applied), runBlocking { store.customSkinsFlow.first().filter { it.name == name }.toSet() })
        } finally {
            MuseToast.clear()
            runBlocking {
                store.customSkinsFlow.first().filter { it.name == name }.forEach { store.deleteSkin(it.id) }
                store.saveSelectedSkinId(originalSelection)
            }
            listOf(valid, invalid, oversized).forEach { it.delete() }
        }
    }

    private fun pick(picker: SkinPicker, file: File) {
        compose.onNodeWithText(label(R.string.settings_bubble_skin_import)).performScrollTo().performClick()
        compose.waitUntil(10_000) { picker.requestCode.get() != 0 }
        compose.runOnUiThread { picker.deliver(Uri.fromFile(file)) }
    }

    private fun inDialog(text: String) = compose.onNode(hasText(text) and hasAnyAncestor(isDialog()))

    private fun await(text: String) =
        compose.waitUntil(10_000) { compose.onAllNodes(hasText(text), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty() }

    private fun label(resource: Int) = context.getString(resource)

    private class SkinPicker : ActivityResultRegistryOwner {
        val requestCode = AtomicInteger()
        override val activityResultRegistry = object : ActivityResultRegistry() {
            override fun <I, O> onLaunch(
                requestCode: Int,
                contract: ActivityResultContract<I, O>,
                input: I,
                options: ActivityOptionsCompat?,
            ) {
                check((input as? Array<*>)?.contains("application/json") == true)
                this@SkinPicker.requestCode.set(requestCode)
            }
        }

        fun deliver(uri: Uri) {
            check(activityResultRegistry.dispatchResult(requestCode.getAndSet(0), uri))
        }
    }
}
