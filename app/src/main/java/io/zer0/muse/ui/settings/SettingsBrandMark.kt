package io.zer0.muse.ui.settings

import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.colorResource
import androidx.compose.ui.res.painterResource
import io.zer0.muse.R
import io.zer0.muse.ui.theme.MuseSettingsSizes
import io.zer0.muse.ui.theme.MuseShapes
import io.zer0.muse.ui.theme.semiLarge

@Composable
internal fun SettingsBrandMark(modifier: Modifier = Modifier) {
    Surface(
        modifier = modifier.size(MuseSettingsSizes.leadingIconSize),
        shape = MuseShapes.semiLarge,
        color = colorResource(R.color.ic_launcher_background),
    ) {
        Image(painterResource(R.mipmap.ic_launcher_foreground), contentDescription = null)
    }
}
