package io.zer0.muse.ui.common.chat

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import io.zer0.muse.R
import io.zer0.muse.ui.common.animation.MuseInkGlyph
import io.zer0.muse.ui.common.animation.MuseThinkingGlyphSize
import io.zer0.muse.ui.theme.MusePaddings
import kotlinx.coroutines.delay

@Composable
internal fun MuseReplyWaiting(
    @StringRes initialLabel: Int,
    modifier: Modifier = Modifier,
    turnKey: Long? = null,
    announce: Boolean = true,
) {
    var delayed by remember(turnKey) { mutableStateOf(false) }
    LaunchedEffect(turnKey) {
        delay(6_000L)
        delayed = true
    }
    val color = MaterialTheme.colorScheme.onSurfaceVariant
    Row(
        modifier = if (announce) modifier.semantics { liveRegion = LiveRegionMode.Polite } else modifier,
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(MusePaddings.contentGap),
    ) {
        MuseInkGlyph(modifier = Modifier.size(MuseThinkingGlyphSize), color = color)
        Text(
            text = stringResource(if (delayed) R.string.reply_waiting_delayed else initialLabel),
            style = MaterialTheme.typography.bodySmall,
            color = color,
        )
    }
}
