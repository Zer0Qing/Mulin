package io.zer0.muse.ui.chat

import android.content.ActivityNotFoundException
import android.content.Context
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.core.app.ActivityOptionsCompat
import androidx.test.core.app.ApplicationProvider
import io.zer0.muse.R
import io.zer0.muse.ui.common.feedback.MuseToast
import io.zer0.muse.util.withAppLanguage
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], qualifiers = "en")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class LintViewApprovalResourceTest {
    @get:Rule
    val compose = createComposeRule()

    @After
    fun clearToast() {
        MuseToast.clear()
    }

    @Test
    fun pickerLaunchFailureUsesTheCurrentUiLanguageAndKeepsApprovalPending() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val japanese = context.withAppLanguage("ja").resources
        val resources = mutableStateOf(context.resources)
        val reason = "No image picker"
        val requestedMimeTypes = mutableListOf<String?>()
        val owner = object : ActivityResultRegistryOwner {
            override val activityResultRegistry = object : ActivityResultRegistry() {
                override fun <I, O> onLaunch(
                    requestCode: Int,
                    contract: ActivityResultContract<I, O>,
                    input: I,
                    options: ActivityOptionsCompat?,
                ) {
                    requestedMimeTypes.add(input as? String)
                    throw ActivityNotFoundException(reason)
                }
            }
        }
        val expected = japanese.getString(R.string.chat_ref_image_load_failed, reason)
        assertNotEquals(context.getString(R.string.chat_ref_image_load_failed, reason), expected)

        compose.setContent {
            CompositionLocalProvider(
                LocalActivityResultRegistryOwner provides owner,
                LocalResources provides resources.value,
            ) {
                MaterialTheme {
                    ToolApprovalCard(
                        toolName = "generate_image",
                        argumentsPreview = "{}",
                        onApprove = { error("Picker failure approved the tool") },
                        onDeny = { error("Picker failure denied the tool") },
                        onReferenceImageChange = { error("Picker failure changed the selected image") },
                    )
                }
            }
        }

        compose.runOnIdle { resources.value = japanese }
        compose.onNodeWithText(japanese.getString(R.string.chat_ref_image_add)).performClick()
        compose.runOnIdle {
            assertEquals(listOf("image/*"), requestedMimeTypes)
            assertEquals(expected, MuseToast.message.value?.text)
        }
        compose.onNodeWithText(japanese.getString(R.string.tool_approval_approve)).assertExists()
    }
}
