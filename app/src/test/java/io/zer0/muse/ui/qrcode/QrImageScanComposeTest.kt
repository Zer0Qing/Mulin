package io.zer0.muse.ui.qrcode

import android.app.Application
import android.content.Context
import android.net.Uri
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.core.app.ActivityOptionsCompat
import androidx.test.core.app.ApplicationProvider
import io.zer0.muse.R
import kotlinx.coroutines.CompletableDeferred
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], qualifiers = "en", application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class QrImageScanComposeTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun failedDecodeRetainsRetryAfterRestorationAndCancellationOfReplacementPicker() {
        val picker = TestPicker()
        val firstDecode = CompletableDeferred<String?>()
        val restoration = StateRestorationTester(compose)
        var visible by mutableStateOf(true)
        var result: String? = null
        val unreadable = Uri.parse("content://qr-test/unreadable")
        val readable = Uri.parse("content://qr-test/readable")
        restoration.setContent {
            MaterialTheme {
                CompositionLocalProvider(LocalActivityResultRegistryOwner provides picker) {
                    if (visible) {
                        QrCodeScanDialog(
                            onDismiss = { visible = false },
                            onResult = {
                                result = it
                                visible = false
                            },
                            decodeImage = { _, uri -> if (uri == unreadable) firstDecode.await() else "payload" },
                        )
                    }
                }
            }
        }

        compose.runOnIdle { assertEquals(1, picker.launches) }
        compose.onNodeWithText(text(R.string.qr_scan_pick_button)).assertIsNotEnabled()
        compose.runOnIdle { picker.answer(unreadable) }
        compose.onNodeWithText(text(R.string.qr_scan_scanning)).assertIsDisplayed()
        compose.onNodeWithText(text(R.string.qr_scan_pick_button)).assertIsNotEnabled()

        restoration.emulateSavedInstanceStateRestore()
        compose.onNodeWithText(text(R.string.qr_scan_scanning)).assertIsDisplayed()
        compose.runOnIdle {
            assertEquals(1, picker.launches)
            firstDecode.complete(null)
        }
        compose.onNodeWithText(text(R.string.qr_image_scan_not_detected)).assertIsDisplayed()
        restoration.emulateSavedInstanceStateRestore()
        compose.onNodeWithText(text(R.string.qr_image_scan_not_detected)).assertIsDisplayed()
        compose.runOnIdle { assertEquals(1, picker.launches) }

        val retry = compose.onNodeWithText(text(R.string.qr_image_scan_pick_again))
        retry.performClick()
        retry.assertIsNotEnabled()
        compose.runOnIdle { picker.answer(null) }
        compose.onNodeWithText(text(R.string.qr_image_scan_not_detected)).assertIsDisplayed()
        retry.performClick()
        compose.runOnIdle { picker.answer(readable) }
        compose.onNodeWithText(text(R.string.qr_image_scan_not_detected)).assertDoesNotExist()
        compose.runOnIdle {
            assertEquals("payload", result)
            assertEquals(3, picker.launches)
        }
    }

    @Test
    fun closingInitialPickerDismissesTheDialog() {
        val picker = TestPicker()
        var visible by mutableStateOf(true)
        compose.setContent {
            MaterialTheme {
                CompositionLocalProvider(LocalActivityResultRegistryOwner provides picker) {
                    if (visible) {
                        QrCodeScanDialog(onDismiss = { visible = false }, onResult = { error("Unexpected scan") })
                    }
                }
            }
        }
        compose.runOnIdle { picker.answer(null) }
        compose.onNodeWithText(text(R.string.qr_image_scan_action)).assertDoesNotExist()
    }

    private fun text(id: Int) = ApplicationProvider.getApplicationContext<Context>().getString(id)

    private class TestPicker : ActivityResultRegistryOwner {
        private var request: Int? = null
        var launches = 0
            private set
        override val activityResultRegistry = object : ActivityResultRegistry() {
            override fun <I, O> onLaunch(
                requestCode: Int,
                contract: ActivityResultContract<I, O>,
                input: I,
                options: ActivityOptionsCompat?,
            ) {
                check(request == null)
                request = requestCode
                launches++
            }
        }

        fun answer(uri: Uri?) {
            val requestCode = checkNotNull(request)
            request = null
            check(activityResultRegistry.dispatchResult(requestCode, uri))
        }
    }
}
