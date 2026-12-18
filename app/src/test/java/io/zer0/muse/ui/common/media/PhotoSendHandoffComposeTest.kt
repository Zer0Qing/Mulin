package io.zer0.muse.ui.common.media

import android.app.Application
import android.graphics.Bitmap
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.dp
import io.zer0.muse.ui.theme.MuseMotion
import io.zer0.muse.ui.theme.MuseShapes
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = Application::class, qualifiers = "en-rUS-w320dp-h640dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class PhotoSendHandoffComposeTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun switchingMotionPolicyPreservesTheFocusedComposer() {
        var scale by mutableStateOf(1f)
        var disposals = 0
        compose.setContent {
            MuseMotion.WithAnimatorScale(scale) {
                PhotoSendHandoffHost(rememberPhotoSendHandoff("conversation")) {
                    val focus = remember { FocusRequester() }
                    DisposableEffect(Unit) { onDispose { disposals++ } }
                    BasicTextField(
                        value = "Draft",
                        onValueChange = {},
                        modifier = Modifier.focusRequester(focus).testTag("composer"),
                    )
                    LaunchedEffect(focus) { focus.requestFocus() }
                }
            }
        }

        compose.onNodeWithTag("composer").assertIsFocused()
        compose.runOnIdle { scale = 0f }
        compose.onNodeWithTag("composer").assertIsFocused()
        compose.runOnIdle { scale = 1f }
        compose.onNodeWithTag("composer").assertIsFocused()
        compose.runOnIdle { assertEquals(0, disposals) }
    }

    @Test
    fun clippedDestinationStaysVisibleAndCannotReplayWhenUnclipped() {
        var controller: PhotoSendHandoff? = null
        var clipSize by mutableStateOf(24.dp)
        var placed: LayoutCoordinates? = null
        compose.setContent {
            MaterialTheme {
                val handoff = rememberPhotoSendHandoff("dialog")
                SideEffect { controller = handoff }
                PhotoSendHandoffHost(handoff, Modifier.fillMaxWidth().height(200.dp)) {
                    // A centered child extends beyond this clipping viewport in the first layout.
                    Box(Modifier.size(clipSize).clipToBounds()) {
                        Box(Modifier.requiredSize(60.dp).onGloballyPositioned { placed = it })
                    }
                }
            }
        }

        val target = PhotoSendTarget(fitsFrame = false, shape = MuseShapes.medium)
        target.ready = true
        lateinit var ticket: PhotoSendTicket
        compose.runOnIdle {
            val owner = requireNotNull(controller)
            val source = PhotoSendSource("photo", "photo")
            val bitmap = Bitmap.createBitmap(2, 2, Bitmap.Config.ARGB_8888).asImageBitmap()
            val photo = FlyingPhoto(bitmap, Rect(0f, 0f, 60f, 60f), source)
            ticket = PhotoSendTicket(owner, mapOf(0 to photo), 1, requireNotNull(owner.host).boundsInWindow(), 0)
            ticket.placeTarget(target, requireNotNull(placed))
            assertTrue(target.rejected)
            assertTrue(ticket.showTarget(0, target))
            assertFalse(ticket.destinationPlaced.isCompleted)
            clipSize = 80.dp
        }
        compose.runOnIdle {
            val coordinates = requireNotNull(placed)
            assertTrue(ticket.owner.boundsOf(coordinates) != null)
            ticket.placeTarget(target, coordinates)
            assertTrue(ticket.showTarget(0, target))
            assertFalse(ticket.destinationPlaced.isCompleted)
        }
    }
}
