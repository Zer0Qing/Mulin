package io.zer0.muse.ui.common

import android.graphics.Bitmap
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.stringResource
import io.zer0.muse.R
import io.zer0.muse.ui.common.feedback.MuseDialog

@Composable
internal fun Ui106DailyImagePreview(image: Bitmap, onDismiss: () -> Unit) {
    MuseDialog(
        onDismissRequest = onDismiss,
        dismissText = stringResource(R.string.common_close),
        content = {
            Ui106DailyPhoto(
                bitmap = image,
                description = stringResource(R.string.ux91_daily_view_image),
                modifier = Modifier.fillMaxWidth().aspectRatio(ui106DailyImageRatio(image)),
                scale = ContentScale.Fit,
            )
        },
    )
}

internal fun ui106DailyImageRatio(image: Bitmap): Float = (image.width.toFloat() / image.height).coerceIn(0.75f, 2.5f)

@Composable
internal fun Ui106DailyPhoto(bitmap: Bitmap, description: String?, modifier: Modifier, scale: ContentScale) {
    Image(
        bitmap = remember(bitmap) { bitmap.asImageBitmap() },
        contentDescription = description,
        modifier = modifier,
        contentScale = scale,
    )
}
