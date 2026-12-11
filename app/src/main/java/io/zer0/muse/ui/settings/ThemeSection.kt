package io.zer0.muse.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.zer0.muse.R
import io.zer0.muse.data.SettingsRepository
import io.zer0.muse.ui.common.form.MusePropertyOptions
import io.zer0.muse.ui.common.surface.CardGroup
import io.zer0.muse.ui.screen.HomeTabs
import io.zer0.muse.ui.theme.MusePaddings
import io.zer0.muse.ui.theme.MuseSpacing

/**
 * 启动默认页选择区 — 仅在启动时决定初始页，运行中切换设置不会重置当前页。
 */
@Composable
internal fun DefaultHomePageSection(settings: SettingsRepository) {
    val scope = rememberCoroutineScope()
    val defaultPage by settings.defaultHomePageFlow.collectAsStateWithLifecycle(initialValue = null)
    val saveFailure = stringResource(R.string.settings_appearance_save_failed)

    CardGroup(title = { Text(stringResource(R.string.settings_default_home_page_title)) }) {
        content(key = "default_home_tab") {
            Column(modifier = Modifier.padding(MusePaddings.cardInner), verticalArrangement = Arrangement.spacedBy(MuseSpacing.sm)) {
                Text(
                    text = stringResource(R.string.settings_default_home_page_desc),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                defaultPage?.let { page ->
                    MusePropertyOptions(
                        title = stringResource(R.string.settings_default_home_page_title),
                        options = HomeTabs.map { stringResource(it) },
                        selectedIndex = page,
                        onSelect = { index ->
                            persistAppearanceChoice(scope, saveFailure) { settings.saveDefaultHomePage(index) }
                        },
                    )
                }
            }
        }
    }
}
