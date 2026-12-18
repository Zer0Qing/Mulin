package io.zer0.muse.ui.media

import io.zer0.muse.data.media.MediaGenAssetEntity
import io.zer0.muse.data.media.MediaGenTaskEntity

internal class MediaImagePreview(asset: MediaGenAssetEntity, visibleAssets: List<MediaGenAssetEntity>) {
    val initialId = asset.id

    // Keep the browsing order while favorites and other live gallery data change.
    private val imageIds = visibleAssets.filter { it.kind == MediaGenTaskEntity.KIND_IMAGE }.map { it.id }

    fun currentImages(assets: List<MediaGenAssetEntity>): List<MediaGenAssetEntity> {
        val byId = assets.associateBy { it.id }
        return imageIds.mapNotNull(byId::get)
    }
}
