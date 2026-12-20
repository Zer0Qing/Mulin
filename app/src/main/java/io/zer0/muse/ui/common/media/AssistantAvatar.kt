package io.zer0.muse.ui.common.media

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.Dp
import coil.compose.AsyncImage
import coil.request.ImageRequest
import io.zer0.muse.R
import io.zer0.muse.data.assistant.AssistantEntity
import io.zer0.muse.data.assistant.AssistantRepository.Companion.BUILT_IN_ASSISTANT_AVATAR_PATH
import io.zer0.muse.data.assistant.AssistantRepository.Companion.BUILT_IN_ASSISTANT_ID
import io.zer0.muse.ui.common.icons.MuseIcons
import io.zer0.muse.ui.theme.DarkInk
import io.zer0.muse.ui.theme.DarkSurface
import io.zer0.muse.ui.theme.Ink
import io.zer0.muse.ui.theme.LightSurface
import io.zer0.muse.ui.theme.LocalIsDarkTheme
import io.zer0.muse.ui.theme.MuseAvatarSize
import io.zer0.muse.ui.theme.MuseBorderWidth
import io.zer0.muse.ui.theme.menuOutline
import kotlin.math.roundToInt

internal fun assistantAvatarImageRequest(context: android.content.Context, imageUrl: String, sizePx: Int): ImageRequest {
    val boundedSize = sizePx.coerceAtLeast(1)
    return ImageRequest.Builder(context)
        .data(imageUrl)
        // Role-card avatars can be multi-megapixel originals. Decode only what
        // the chat/list surface can display, otherwise one avatar can exhaust
        // the small Android heap before Compose reports the allocation failure.
        .size(boundedSize, boundedSize)
        .crossfade(true)
        .build()
}

internal fun builtInBotAvatarImageUrl(assistant: AssistantEntity, packageName: String): String {
    val bundledAvatar = "android.resource://$packageName/$BUILT_IN_ASSISTANT_AVATAR_PATH"
    // A blank URL can mean the user removed the bundled avatar.
    if (assistant.id != BUILT_IN_ASSISTANT_ID || assistant.avatarImageUrl != bundledAvatar) {
        return assistant.avatarImageUrl
    }
    return "android.resource://$packageName/${R.drawable.mulin_icon_xiaomu_silhouette_monochrome}"
}

@Composable
fun AssistantAvatar(
    assistant: AssistantEntity,
    modifier: Modifier = Modifier,
    avatarSize: Dp = MuseAvatarSize.list,
    showBuiltInBotPortrait: Boolean = false,
    fallbackToAssistantPortrait: Boolean = false,
) {
    val context = LocalContext.current
    val density = LocalDensity.current
    val avatarSizePx = (avatarSize.value * density.density).roundToInt().coerceAtLeast(1)
    val silhouetteRes = R.drawable.mulin_icon_xiaomu_silhouette_monochrome
    val silhouetteUrl = "android.resource://${context.packageName}/$silhouetteRes"
    val imageUrl = builtInBotAvatarImageUrl(assistant, context.packageName)
    val builtIn = assistant.id == BUILT_IN_ASSISTANT_ID
    val avatarDescription = stringResource(R.string.common_avatar_cd, assistant.name)
    val colors = MaterialTheme.colorScheme
    var loadFailed by remember(imageUrl) { mutableStateOf(false) }
    val photo = imageUrl.isNotBlank() && imageUrl != silhouetteUrl && !loadFailed
    val builtInPortrait = !photo && (fallbackToAssistantPortrait || builtIn || showBuiltInBotPortrait && imageUrl == silhouetteUrl)
    val darkTheme = LocalIsDarkTheme.current
    val background = when {
        !builtInPortrait -> colors.surfaceContainer
        darkTheme -> DarkSurface
        else -> LightSurface
    }

    Box(
        modifier = modifier.size(avatarSize).clip(CircleShape).background(background)
            .border(BorderStroke(MuseBorderWidth.hairline, colors.menuOutline), CircleShape),
        contentAlignment = Alignment.Center,
    ) {
        when {
            photo -> {
                val model = remember(context, imageUrl, avatarSizePx) {
                    assistantAvatarImageRequest(context, imageUrl, avatarSizePx)
                }
                AsyncImage(
                    model = model,
                    contentDescription = avatarDescription,
                    onError = { loadFailed = true },
                    modifier = Modifier.matchParentSize(),
                    contentScale = ContentScale.Crop,
                )
            }
            builtInPortrait -> Image(
                painter = painterResource(silhouetteRes),
                contentDescription = avatarDescription,
                colorFilter = ColorFilter.tint(if (darkTheme) DarkInk else Ink),
                modifier = Modifier.matchParentSize(),
                contentScale = ContentScale.Fit,
            )
            else -> Icon(
                MuseIcons.robot,
                contentDescription = avatarDescription,
                tint = colors.onSurface,
                modifier = Modifier.size(avatarSize / 2),
            )
        }
    }
}
