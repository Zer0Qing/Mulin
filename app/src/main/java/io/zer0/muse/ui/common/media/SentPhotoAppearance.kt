package io.zer0.muse.ui.common.media

import androidx.compose.foundation.shape.CornerBasedShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.unit.IntSize
import io.zer0.muse.ui.theme.MuseAnimation
import io.zer0.muse.ui.theme.MuseShapes

internal const val PHOTO_HANDOFF_LIMIT = 3
private const val PHOTO_STAGGER_MS = 30
internal const val PHOTO_HANDOFF_DURATION_MS =
    MuseAnimation.CONTENT_ENTER_MS + PHOTO_STAGGER_MS * (PHOTO_HANDOFF_LIMIT - 1)

internal fun photoHandoffFraction(progress: Float, index: Int): Float {
    val elapsed = progress * PHOTO_HANDOFF_DURATION_MS - index * PHOTO_STAGGER_MS
    return MuseAnimation.EaseOutCubic.transform((elapsed / MuseAnimation.CONTENT_ENTER_MS).coerceIn(0f, 1f))
}

internal class PhotoArrival(
    val modifier: Modifier,
    val onImageReady: ((IntSize) -> Unit)? = null,
)

private val staticPhoto = PhotoArrival(Modifier)

@Composable
internal fun photoSendArrival(
    messageId: String?,
    index: Int,
    count: Int,
    fitsFrame: Boolean = false,
    shape: CornerBasedShape = MuseShapes.medium,
): PhotoArrival {
    val handoff = LocalPhotoSendHandoff.current ?: return staticPhoto
    if (messageId == null || index >= PHOTO_HANDOFF_LIMIT) return staticPhoto
    val ticket by remember(handoff, messageId, count) {
        derivedStateOf { handoff.current?.takeIf { it.messageId == messageId && it.count == count } }
    }
    val matching = ticket?.takeIf { index in it.photos } ?: return staticPhoto
    val target = remember(matching, index, fitsFrame, shape) { PhotoSendTarget(fitsFrame, shape) }
    DisposableEffect(matching, index, target) {
        matching.targets[index] = target
        onDispose { if (matching.targets[index] === target) matching.targets.remove(index) }
    }
    return remember(matching, target) {
        PhotoArrival(
            modifier = Modifier.onGloballyPositioned { matching.placeTarget(target, it) }.drawWithContent {
                if (matching.owner.current !== matching || matching.showTarget(index, target)) drawContent()
            },
            onImageReady = {
                target.ready = true
                matching.targetReady(target)
            },
        )
    }
}
