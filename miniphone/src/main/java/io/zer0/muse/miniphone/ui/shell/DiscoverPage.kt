package io.zer0.muse.miniphone.ui.shell

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import io.zer0.muse.miniphone.ui.theme.MiniPhoneTheme

@Composable
internal fun DiscoverPage(modifier: Modifier = Modifier, onOpenFeature: (MiniPhoneFeature) -> Unit = {}) {
    val dimens = MiniPhoneTheme.dimens
    val moments = MiniPhoneFeature.MOMENTS
    LazyColumn(
        modifier = modifier.fillMaxSize(),
        contentPadding = PaddingValues(dimens.pageMargin),
    ) {
        item(key = moments.id) {
            Ui106MiniPanel {
                DiscoverEntry(
                    feature = moments,
                    onClick = { onOpenFeature(moments) },
                    featured = true,
                )
            }
        }
        items(MiniPhoneFeatureCatalog.entries.filterNot { it == moments }, key = { it.id }) { feature ->
            DiscoverEntry(feature = feature, onClick = { onOpenFeature(feature) })
            HorizontalDivider(
                modifier = Modifier.padding(start = dimens.tabIcon + dimens.pageMargin),
                thickness = dimens.settingsHairline,
                color = MiniPhoneTheme.colors.divider,
            )
        }
    }
}

@Composable
private fun DiscoverEntry(feature: MiniPhoneFeature, onClick: () -> Unit, featured: Boolean = false) {
    val colors = MiniPhoneTheme.colors
    val dimens = MiniPhoneTheme.dimens
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(dimens.cardRadius))
            .clickable(role = Role.Button, onClick = onClick)
            .testTag(feature.tag)
            .heightIn(min = dimens.settingsRowHeight)
            .padding(
                horizontal = if (featured) dimens.pageMargin else dimens.hairline,
                vertical = dimens.pageMargin / 2,
            ),
        horizontalArrangement = Arrangement.spacedBy(dimens.pageMargin),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        val tile = if (featured) {
            Modifier.size(dimens.launcherTile)
                .clip(RoundedCornerShape(dimens.cardRadius))
                .background(MaterialTheme.colorScheme.surfaceContainer)
        } else {
            Modifier
        }
        Box(modifier = tile, contentAlignment = Alignment.Center) {
            Icon(
                imageVector = MiniPhoneFeatureCatalog.iconOf(feature),
                contentDescription = null,
                tint = colors.textPrimary,
                modifier = Modifier.size(if (featured) dimens.launcherIcon else dimens.tabIcon),
            )
        }
        Text(
            text = stringResource(feature.labelRes),
            modifier = Modifier.weight(1f),
            style = if (featured) MaterialTheme.typography.titleLarge else MiniPhoneTheme.typography.body,
            color = colors.textPrimary,
        )
        Ui106MiniChevron()
    }
}
