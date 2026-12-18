package io.zer0.muse.ui.groupchat

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import io.zer0.common.AppJson
import io.zer0.common.resultOf
import io.zer0.muse.R
import io.zer0.muse.data.groupchat.GroupChatMessageEntity
import io.zer0.muse.ui.chat.SmartImage
import io.zer0.muse.ui.common.media.FullScreenMediaViewer
import io.zer0.muse.ui.common.media.MessageImageGallery
import io.zer0.muse.ui.common.media.chatImageModels
import io.zer0.muse.ui.common.media.photoSendArrival
import io.zer0.muse.ui.theme.MessageGallerySizes
import io.zer0.muse.ui.theme.MuseShapes
import io.zer0.muse.ui.theme.semiLarge
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.serializer

@Composable
internal fun rememberGroupMessageImages(encoded: String): List<String> = remember(encoded) {
    resultOf {
        AppJson.decodeFromString(ListSerializer(String.serializer()), encoded)
    }.getOrNull()?.let { chatImageModels(it) }.orEmpty()
}

@Composable
internal fun GroupMessageImages(
    message: GroupChatMessageEntity,
    outgoing: Boolean,
    enabled: Boolean,
    modifier: Modifier = Modifier,
    images: List<String> = rememberGroupMessageImages(message.imageBase64Json),
) {
    var previewIndex by remember(message.id, images) { mutableStateOf<Int?>(null) }
    val sendingMessageId = message.id.takeIf { outgoing }
    if (images.size > 1) {
        MessageImageGallery(
            images = images,
            outgoing = outgoing,
            onOpenImage = { previewIndex = it },
            modifier = modifier,
            enabled = enabled,
            sendingMessageId = sendingMessageId,
        )
    } else if (images.size == 1) {
        val arrival = photoSendArrival(sendingMessageId, 0, 1, fitsFrame = true, shape = MuseShapes.semiLarge)
        SmartImage(
            model = images.first(),
            onImageReady = arrival.onImageReady,
            contentDescription = stringResource(R.string.groupchat_image),
            modifier = modifier
                .size(MessageGallerySizes.singleGroupWidth)
                .then(arrival.modifier)
                .clip(MuseShapes.semiLarge)
                .clickable(enabled = enabled, role = Role.Button) { previewIndex = 0 },
            contentScale = ContentScale.Fit,
        )
    }
    previewIndex?.let { index ->
        FullScreenMediaViewer(images = images, initialIndex = index, onDismiss = { previewIndex = null })
    }
}
