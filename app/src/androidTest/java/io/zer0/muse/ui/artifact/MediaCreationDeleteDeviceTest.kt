package io.zer0.muse.ui.artifact

import android.content.Context
import androidx.activity.ComponentActivity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextReplacement
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.zer0.muse.R
import io.zer0.muse.data.media.MediaGenAssetEntity
import io.zer0.muse.data.media.MediaGenDao
import io.zer0.muse.ui.theme.MuseTheme
import java.io.File
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.koin.core.context.GlobalContext

@RunWith(AndroidJUnit4::class)
class MediaCreationDeleteDeviceTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun failedLocalRemovalKeepsTheCreationAndTheConfirmationCanRetry() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val dao = GlobalContext.get().get<MediaGenDao>()
        val id = UUID.randomUUID().toString()
        val path = File(context.filesDir, "media_studio/images/$id.png")
        val asset = MediaGenAssetEntity(
            id = id,
            taskId = "fixture-$id",
            kind = "IMAGE",
            localPath = path.absolutePath,
            mimeType = "image/png",
            prompt = "Media delete fixture $id",
            modelId = "fixture",
            providerId = "fixture",
            createdAt = System.currentTimeMillis(),
        )
        val deleteLabel = context.getString(R.string.media_studio_delete_asset_cd)
        val failure = context.getString(R.string.media_studio_delete_failed)
        val confirm = hasText(context.getString(R.string.common_delete)) and hasAnyAncestor(isDialog()) and
            SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button)
        try {
            check(path.mkdirs())
            runBlocking { dao.insertAssets(listOf(asset)) }
            compose.setContent { MuseTheme { ArtifactCenterScreen(onBack = {}) } }
            compose.waitUntil(10_000) { compose.onAllNodes(hasSetTextAction()).fetchSemanticsNodes().isNotEmpty() }
            compose.onNode(hasSetTextAction()).performTextReplacement(asset.prompt)
            compose.waitUntil(10_000) {
                compose.onAllNodes(hasContentDescription(deleteLabel)).fetchSemanticsNodes().size == 1 &&
                    compose.onAllNodes(hasText(asset.prompt) and !hasSetTextAction()).fetchSemanticsNodes().isNotEmpty()
            }
            compose.onNodeWithContentDescription(deleteLabel).performClick()
            compose.onNode(confirm).performClick()

            compose.waitUntil(10_000) { compose.onAllNodes(hasText(failure)).fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithText(failure).assertIsDisplayed()
            assertNotNull(runBlocking { dao.getAssetById(id) })
            check(path.delete())
            path.writeText("Generated file fixture")
            compose.onNode(confirm).performClick()
            compose.waitUntil(10_000) { runBlocking { dao.getAssetById(id) } == null }
            compose.waitUntil(10_000) { !path.exists() }
            assertFalse(path.exists())
        } finally {
            runBlocking { dao.deleteAsset(id, asset.localPath, asset.thumbnailPath, asset.createdAt) }
            path.delete()
        }
    }
}
