package io.zer0.muse.ui.chat

import android.app.Activity
import android.content.ClipData
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ActivityInfo
import android.content.pm.ApplicationInfo
import android.provider.MediaStore
import org.robolectric.Shadows.shadowOf
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class VisualAttachmentPickerTest {
    @Test
    fun `system photo picker opens in ordered multi select mode for photos and mixed media`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        installPicker(context, MediaStore.ACTION_PICK_IMAGES, null)
        installPicker(context, MediaStore.ACTION_PICK_IMAGES, "image/*")
        val contract = OrderedVisualAttachmentContract()
        for (mixed in listOf(true, false)) {
            val request = contract.createIntent(context, mixed)
            assertEquals(MediaStore.ACTION_PICK_IMAGES, request.action)
            assertFalse(request.hasCategory(Intent.CATEGORY_OPENABLE))
            assertEquals(if (mixed) null else "image/*", request.type)
            assertTrue(request.getIntExtra(MediaStore.EXTRA_PICK_IMAGES_MAX, 0) > 1)
            assertTrue(request.getBooleanExtra("android.provider.extra.PICK_IMAGES_IN_ORDER", false))
        }
        val single = ChatReferenceImageContract().createIntent(context, referencePhotoRequest())
        assertEquals(MediaStore.ACTION_PICK_IMAGES, single.action)
        assertEquals("image/*", single.type)
        assertFalse(single.hasExtra(MediaStore.EXTRA_PICK_IMAGES_MAX))
    }

    private fun installPicker(context: Context, action: String, type: String?) {
        val manager = shadowOf(context.packageManager)
        val component = ComponentName("test.gallery", "test.gallery.Picker${if (type == null) 1 else 2}")
        manager.addOrUpdateActivity(ActivityInfo().apply {
            packageName = component.packageName
            name = component.className
            exported = true
            applicationInfo = ApplicationInfo().apply { packageName = component.packageName }
        })
        manager.addIntentFilterForActivity(component, IntentFilter(action).apply {
            addCategory(Intent.CATEGORY_DEFAULT)
            if (type != null) addDataType(type)
        })
    }

    @Test
    @Config(sdk = [28])
    fun `older phones prefer the installed gallery to documents`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        installPicker(context, Intent.ACTION_PICK, "image/*")
        for (mixed in listOf(true, false)) {
            val intent = OrderedVisualAttachmentContract().createIntent(context, mixed)
            assertEquals(Intent.ACTION_PICK, intent.action)
            assertTrue(intent.getBooleanExtra(Intent.EXTRA_ALLOW_MULTIPLE, false))
            assertEquals(if (mixed) "*/*" else "image/*", intent.type)
            if (mixed) assertEquals(listOf("image/*", "video/*"), intent.getStringArrayExtra(Intent.EXTRA_MIME_TYPES)?.toList())
        }
        val single = ChatReferenceImageContract().createIntent(context, referencePhotoRequest())
        assertEquals(Intent.ACTION_PICK, single.action)
        assertFalse(single.getBooleanExtra(Intent.EXTRA_ALLOW_MULTIPLE, false))
    }

    @Test
    @Config(sdk = [28])
    fun `only devices without a picker or gallery use the system document chooser in multiple selection mode`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val contract = OrderedVisualAttachmentContract()
        val photos = contract.createIntent(context, false)
        val visualMedia = contract.createIntent(context, true)

        for (intent in listOf(photos, visualMedia)) {
            assertEquals(Intent.ACTION_OPEN_DOCUMENT, intent.action)
            assertTrue(intent.hasCategory(Intent.CATEGORY_OPENABLE))
            assertTrue(intent.getBooleanExtra(Intent.EXTRA_ALLOW_MULTIPLE, false))
        }
        assertEquals("image/*", photos.type)
        assertEquals(listOf("image/*", "video/*"), visualMedia.getStringArrayExtra(Intent.EXTRA_MIME_TYPES)?.toList())
    }

    @Test
    fun `clip data sequence wins when a picker also puts a selected item in data`() {
        val tapped = listOf(4, 1, 3, 2).map { Uri.parse("content://test.picker/$it") }
        val result = Intent().setData(tapped[2]).apply {
            clipData = ClipData.newRawUri("selection", tapped.first()).apply {
                tapped.drop(1).forEach { addItem(ClipData.Item(it)) }
            }
        }
        val contract = OrderedVisualAttachmentContract()

        assertEquals(tapped, contract.parseResult(Activity.RESULT_OK, result))
        assertEquals(emptyList<Uri>(), contract.parseResult(Activity.RESULT_CANCELED, result))
        assertEquals(listOf(tapped[2]), contract.parseResult(Activity.RESULT_OK, Intent().setData(tapped[2])))
    }

    @Test
    fun `large selection keeps all content URIs in provider order and skips duplicates and other schemes`() {
        val ordered = (31 downTo 1).map { Uri.parse("content://test.picker/$it") }
        val wrongScheme = Uri.parse("file:///not-granted.jpg")
        val result = Intent().setData(ordered.last()).apply {
            clipData = ClipData.newRawUri("selection", ordered.first()).apply {
                addItem(ClipData.Item(wrongScheme))
                ordered.drop(1).forEach { addItem(ClipData.Item(it)) }
                addItem(ClipData.Item(ordered.first()))
            }
        }

        val returned = OrderedVisualAttachmentContract().parseResult(Activity.RESULT_OK, result)
        assertEquals(ordered, visualAttachmentUris(returned))
    }

    @Test
    fun `returning to the same chat does not revive a request from an earlier selection`() {
        val guard = SessionSwitchGuard()
        fun recipient() = "owner/${guard.currentToken()}/chat-a"
        val request = VisualAttachmentRequest(recipient(), asOcr = true)
        assertTrue(request.belongsTo(recipient()))
        assertTrue(request.asOcr)
        assertFalse(request.belongsTo(null))

        guard.begin()
        guard.begin()
        assertFalse(request.belongsTo(recipient()))
    }
}
