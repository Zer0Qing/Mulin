package io.zer0.muse.ui.media

import android.content.ContentUris
import android.content.ContextWrapper
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.provider.MediaStore
import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.isEnabled
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.performClick
import androidx.core.content.IntentCompat
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SdkSuppress
import androidx.test.platform.app.InstrumentationRegistry
import io.zer0.muse.R
import io.zer0.muse.data.media.MediaAssetStorage
import io.zer0.muse.data.media.MediaGenAssetEntity
import io.zer0.muse.data.media.MediaGenDao
import io.zer0.muse.data.media.MediaGenTaskEntity
import io.zer0.muse.data.media.MediaGenerationManager
import io.zer0.muse.ui.artifact.ArtifactCenterScreen
import io.zer0.muse.ui.common.SsrfGuard
import io.zer0.muse.ui.theme.MuseTheme
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.InetAddress
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.runBlocking
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.koin.core.context.GlobalContext

@RunWith(AndroidJUnit4::class)
class CreationPreviewRecoveryDeviceTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private val inPreview = hasAnyAncestor(isDialog())

    @Test
    fun studioRetriesAnUnavailableDownloadAndUsesTheRecoveredImageForVideo() = withFixture(failFirst = true) { fixture ->
        val imageForVideo = AtomicReference<String>()
        compose.setContent {
            MuseTheme {
                MediaStudioGalleryTab(
                    tasks = listOf(fixture.task),
                    assets = listOf(fixture.asset),
                    storage = fixture.storage,
                    manager = GlobalContext.get().get<MediaGenerationManager>(),
                    scope = rememberCoroutineScope(),
                    onGoCreateImage = {},
                    onGoCreateVideo = {},
                    onReuseImageParams = {},
                    onUseImageForVideo = imageForVideo::set,
                )
            }
        }
        val download = hasText(label(R.string.media_studio_preview_remote_available)) and hasClickAction() and isEnabled()
        compose.waitUntil(10_000) { compose.onAllNodes(download).fetchSemanticsNodes().isNotEmpty() }
        assertEquals(0, fixture.requests.get())
        compose.onNode(download).performClick()
        val retry = hasText(label(R.string.common_retry)) and inPreview
        compose.waitUntil(10_000) { compose.onAllNodes(retry).fetchSemanticsNodes().isNotEmpty() }
        assertEquals(1, fixture.requests.get())
        compose.onNode(retry).performClick()
        val useImage = hasText(label(R.string.media_studio_to_video)) and isEnabled() and inPreview
        compose.waitUntil(10_000) { compose.onAllNodes(useImage).fetchSemanticsNodes().isNotEmpty() }
        compose.onNode(useImage).performClick()
        compose.waitUntil(10_000) { imageForVideo.get() != null }
        assertArrayEquals(fixture.bytes, File(requireNotNull(imageForVideo.get())).readBytes())
        assertEquals(2, fixture.requests.get())
    }

    @Test
    @SdkSuppress(minSdkVersion = 29)
    fun artifactCenterSharesAndSavesTheDownloadedFileInsteadOfTheMissingOriginal() = withFixture { fixture ->
        val shared = AtomicReference<Uri>()
        val sharedMime = AtomicReference<String>()
        compose.setContent {
            val base = LocalContext.current
            val recordingContext = remember(base) {
                object : ContextWrapper(base) {
                    override fun startActivity(intent: Intent) {
                        check(intent.action == Intent.ACTION_CHOOSER)
                        val share = requireNotNull(IntentCompat.getParcelableExtra(intent, Intent.EXTRA_INTENT, Intent::class.java))
                        sharedMime.set(share.type)
                        shared.set(IntentCompat.getParcelableExtra(share, Intent.EXTRA_STREAM, Uri::class.java))
                    }
                }
            }
            CompositionLocalProvider(LocalContext provides recordingContext) {
                MuseTheme { ArtifactCenterScreen(onBack = {}, mediaStorage = fixture.storage) }
            }
        }
        val tile = hasText(fixture.asset.prompt) and hasClickAction() and isEnabled()
        compose.waitUntil(15_000) { compose.onAllNodes(tile).fetchSemanticsNodes().isNotEmpty() }
        assertEquals(0, fixture.requests.get())
        compose.onNode(tile).performClick()
        val share = hasContentDescription(label(R.string.common_share)) and inPreview
        compose.waitUntil(10_000) { compose.onAllNodes(share).fetchSemanticsNodes().isNotEmpty() }
        compose.onNode(share).performClick()
        compose.waitUntil(10_000) { shared.get() != null }
        val uri = requireNotNull(shared.get())
        assertEquals("image/png", sharedMime.get())
        assertArrayEquals(fixture.bytes, compose.activity.contentResolver.openInputStream(uri)?.use { it.readBytes() })

        val existing = importedImages(fixture.bytes)
        try {
            val save = hasContentDescription(label(R.string.chat_save_image_cd)) and inPreview and isEnabled()
            compose.onNode(save).performClick()
            compose.waitUntil(15_000) { (importedImages(fixture.bytes) - existing).isNotEmpty() }
            assertEquals(1, fixture.requests.get())
        } finally {
            (importedImages(fixture.bytes) - existing).forEach { compose.activity.contentResolver.delete(it, null, null) }
        }
    }

    @Test
    fun restoredVideoCanBeOpenedAndSharedAsALocalFile() = withFixture(kind = MediaGenTaskEntity.KIND_VIDEO) { fixture ->
        val shared = AtomicReference<Intent>()
        compose.setContent {
            val base = LocalContext.current
            val recordingContext = remember(base) {
                object : ContextWrapper(base) {
                    override fun startActivity(intent: Intent) {
                        shared.set(intent)
                    }
                }
            }
            CompositionLocalProvider(LocalContext provides recordingContext) {
                MuseTheme { ArtifactCenterScreen(onBack = {}, mediaStorage = fixture.storage) }
            }
        }
        val tile = hasText(fixture.asset.prompt) and hasClickAction() and isEnabled()
        compose.waitUntil(15_000) { compose.onAllNodes(tile).fetchSemanticsNodes().isNotEmpty() }
        assertEquals(0, fixture.requests.get())
        compose.onNode(tile).performClick()
        val share = hasContentDescription(label(R.string.common_share)) and inPreview and isEnabled()
        compose.waitUntil(15_000) { compose.onAllNodes(share).fetchSemanticsNodes().isNotEmpty() }
        compose.onNode(share).performClick()
        compose.waitUntil(10_000) { shared.get() != null }
        val chooser = requireNotNull(shared.get())
        assertEquals(Intent.ACTION_CHOOSER, chooser.action)
        val send = requireNotNull(IntentCompat.getParcelableExtra(chooser, Intent.EXTRA_INTENT, Intent::class.java))
        assertEquals("video/mp4", send.type)
        val uri = requireNotNull(IntentCompat.getParcelableExtra(send, Intent.EXTRA_STREAM, Uri::class.java))
        assertArrayEquals(fixture.bytes, compose.activity.contentResolver.openInputStream(uri)?.use { it.readBytes() })
        assertEquals(1, fixture.requests.get())
    }

    private fun withFixture(
        failFirst: Boolean = false,
        kind: String = MediaGenTaskEntity.KIND_IMAGE,
        block: (Fixture) -> Unit,
    ) {
        val context = compose.activity
        val dao = GlobalContext.get().get<MediaGenDao>()
        val id = UUID.randomUUID().toString()
        val time = System.currentTimeMillis()
        val task = MediaGenTaskEntity(
            id = id,
            kind = kind,
            status = MediaGenTaskEntity.STATUS_SUCCEEDED,
            prompt = "Preview recovery fixture",
            providerId = "fixture",
            modelId = "fixture",
            createdAt = time,
            updatedAt = time,
        )
        val isVideo = kind == MediaGenTaskEntity.KIND_VIDEO
        val extension = if (isVideo) "mp4" else "png"
        val mimeType = if (isVideo) "video/mp4" else "image/png"
        val asset = MediaGenAssetEntity(
            id = id, taskId = id, kind = task.kind, localPath = File(context.cacheDir, "$id-missing.$extension").absolutePath,
            mimeType = if (isVideo) mimeType else "image/jpeg", remoteUrl = "https://creation-preview.example/$id.$extension",
            prompt = task.prompt, modelId = task.modelId, providerId = task.providerId, createdAt = time,
        )
        val bytes = if (isVideo) {
            InstrumentationRegistry.getInstrumentation().context.assets.open("media/video-preview.mp4").use { it.readBytes() }
        } else {
            val bitmap = Bitmap.createBitmap(12, 12, Bitmap.Config.ARGB_8888)
            val output = ByteArrayOutputStream()
            try {
                check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, output))
                output.toByteArray()
            } finally {
                bitmap.recycle()
            }
        }
        val requests = AtomicInteger()
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            check(chain.request().url.toString() == asset.remoteUrl)
            val attempt = requests.incrementAndGet()
            val status = if (failFirst && attempt == 1) 503 else 200
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(status)
                .message(if (status == 200) "OK" else "Unavailable")
                .body(bytes.toResponseBody(mimeType.toMediaType())).build()
        }.build()
        val storage = MediaAssetStorage(context, client)
        SsrfGuard.setResolverForTest { arrayOf(InetAddress.getByAddress(byteArrayOf(8, 8, 8, 8))) }
        try {
            runBlocking {
                dao.upsertTask(task)
                dao.insertAssets(listOf(asset))
            }
            block(Fixture(task, asset, storage, bytes, requests))
        } finally {
            SsrfGuard.resetForTest()
            runBlocking {
                dao.deleteAsset(asset.id, asset.localPath, asset.thumbnailPath, asset.createdAt)
                dao.deleteTask(task.id)
            }
        }
    }

    private fun label(id: Int): String = compose.activity.getString(id)

    private fun importedImages(bytes: ByteArray): Set<Uri> {
        val resolver = compose.activity.contentResolver
        val collection = MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        return resolver.query(
            collection,
            arrayOf(MediaStore.MediaColumns._ID),
            "${MediaStore.MediaColumns.RELATIVE_PATH} = ? AND ${MediaStore.MediaColumns.SIZE} = ? AND " +
                "${MediaStore.MediaColumns.IS_PENDING} = 0",
            arrayOf("Pictures/Muse/", bytes.size.toString()),
            null,
        )?.use { cursor ->
            buildSet {
                while (cursor.moveToNext()) {
                    val uri = ContentUris.withAppendedId(collection, cursor.getLong(0))
                    if (resolver.openInputStream(uri)?.use { it.readBytes().contentEquals(bytes) } == true) add(uri)
                }
            }
        }.orEmpty()
    }

    private data class Fixture(
        val task: MediaGenTaskEntity,
        val asset: MediaGenAssetEntity,
        val storage: MediaAssetStorage,
        val bytes: ByteArray,
        val requests: AtomicInteger,
    )
}
