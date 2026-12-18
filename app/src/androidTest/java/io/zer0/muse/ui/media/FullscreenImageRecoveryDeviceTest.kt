package io.zer0.muse.ui.media

import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.isEnabled
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.zer0.muse.R
import io.zer0.muse.ui.common.media.FullScreenMediaViewer
import io.zer0.muse.ui.theme.MuseTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.UUID
import java.util.concurrent.atomic.AtomicReference

@RunWith(AndroidJUnit4::class)
class FullscreenImageRecoveryDeviceTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun missingImageCanRetryInPlaceAndSaveTheRecoveredSource() {
        val context = compose.activity
        val file = File(context.cacheDir, "${UUID.randomUUID()}.png")
        val uri = Uri.fromFile(file).toString()
        val saved = AtomicReference<Pair<Int, String>>()
        try {
            compose.setContent {
                MuseTheme(darkTheme = true) {
                    FullScreenMediaViewer(
                        images = listOf(uri),
                        initialIndex = 0,
                        onDismiss = {},
                        onSaveImage = { index, source -> saved.set(index to source) },
                    )
                }
            }
            val dialogue = hasAnyAncestor(isDialog())
            val error = hasText(context.getString(R.string.image_preview_load_failed)) and dialogue
            val retry = hasText(context.getString(R.string.common_retry)) and isEnabled() and dialogue
            compose.waitUntil(15_000) { compose.onAllNodes(error).fetchSemanticsNodes().isNotEmpty() }
            compose.onNode(error).assertIsDisplayed()
            compose.onNode(hasContentDescription(context.getString(R.string.common_close)) and dialogue).assertIsDisplayed()

            val bitmap = Bitmap.createBitmap(32, 12, Bitmap.Config.ARGB_8888)
            try {
                bitmap.eraseColor(Color.DKGRAY)
                file.outputStream().use { check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }
            } finally {
                bitmap.recycle()
            }
            compose.onNode(retry).performClick()
            val picture = hasContentDescription(context.getString(R.string.chat_image_page_cd, 1, 1)) and dialogue
            val loading = hasText(context.getString(R.string.media_studio_preview_loading)) and dialogue
            compose.waitUntil(15_000) {
                compose.onAllNodes(picture).fetchSemanticsNodes().isNotEmpty() &&
                    compose.onAllNodes(error).fetchSemanticsNodes().isEmpty() &&
                    compose.onAllNodes(loading).fetchSemanticsNodes().isEmpty()
            }
            compose.onNode(picture).assertIsDisplayed()
            compose.onNode(
                hasContentDescription(context.getString(R.string.chat_save_image_cd)) and isEnabled() and dialogue,
            ).performClick()
            assertEquals(0 to uri, saved.get())
        } finally {
            file.delete()
        }
    }
}
