package io.zer0.muse.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import io.zer0.muse.BuildConfig
import io.zer0.muse.R
import io.zer0.muse.perf.MemoryBudget
import io.zer0.muse.ui.common.icons.MuseIcons
import io.zer0.muse.ui.common.surface.CardGroup
import io.zer0.muse.ui.common.surface.navigationItem
import io.zer0.muse.ui.theme.MuseIconSizes
import io.zer0.muse.ui.theme.MusePaddings
import io.zer0.muse.ui.theme.MuseSpacing

@Composable
internal fun Ui106AboutIdentity(versionName: String, versionCode: Long) {
    Column(
        modifier = Modifier.fillMaxWidth().padding(vertical = MuseSpacing.lg),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(MuseSpacing.sm),
    ) {
        SettingsBrandMark(Modifier.size(MuseIconSizes.iconEmpty))
        Text(
            text = stringResource(R.string.app_name),
            style = MaterialTheme.typography.headlineMedium,
            textAlign = TextAlign.Center,
            modifier = Modifier.semantics { heading() },
        )
        SelectionContainer {
            Text(
                text = stringResource(R.string.settings_about_version_full, versionName, versionCode),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )
        }
    }
}

@Composable
internal fun Ui106AboutDetails() {
    var expanded by rememberSaveable { mutableStateOf(false) }
    CardGroup {
        navigationItem(
            key = "app_info_body",
            title = stringResource(R.string.settings_about_app_info),
            icon = MuseIcons.deviceMobile,
            expanded = expanded,
            titleMaxLines = Int.MAX_VALUE,
            onClick = { expanded = !expanded },
        )
        if (expanded) {
            content(key = "about_build") {
                Column(
                    modifier = Modifier.fillMaxWidth().padding(MusePaddings.cardInner),
                    verticalArrangement = Arrangement.spacedBy(MuseSpacing.sm),
                ) {
                    Text(
                        text = stringResource(
                            if (BuildConfig.DEBUG) R.string.ui106_about_debug_build else R.string.ui106_about_release_build,
                        ),
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    Text(
                        text = stringResource(
                            R.string.settings_about_memory_limit,
                            MemoryBudget.heapMaxMb,
                            stringResource(
                                if (MemoryBudget.isLowHeap) R.string.settings_about_memory_low_heap
                                else R.string.settings_about_memory_normal_heap,
                            ),
                        ),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            item(
                key = "contributor_jose",
                headlineContent = { Text(stringResource(R.string.settings_about_contributors)) },
                supportingContent = {
                    Text(stringResource(R.string.settings_about_contributors_subtitle, "José Luis Farías"))
                    Text("joselofarias-byte", style = MaterialTheme.typography.bodySmall)
                },
            )
        }
    }
}
