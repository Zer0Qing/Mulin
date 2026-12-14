package io.zer0.muse.ui.screen

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import io.zer0.muse.R
import io.zer0.muse.ui.common.form.MuseSearchField
import io.zer0.muse.ui.common.icons.MuseIcons
import io.zer0.muse.ui.common.navigation.MuseCompactTitleHeader
import io.zer0.muse.ui.common.state.MuseEmptyState
import io.zer0.muse.ui.common.surface.MuseDivider
import io.zer0.muse.ui.common.surface.museSafeTopInsetPadding
import io.zer0.muse.ui.theme.MuseSettingsSizes
import io.zer0.muse.ui.theme.MuseSpacing

@Composable
internal fun PaperHomeResources(tools: List<DrawerTool>, onBack: () -> Unit) {
    val focus = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    var query by rememberSaveable { mutableStateOf("") }
    val groups = tools
        .map { tool -> tool to stringResource(tool.title) }
        .filter { (_, title) -> ui106ResourceMatches(query, title) }
        .groupBy { (tool, _) -> tool.group }

    fun dismissKeyboard() {
        focus.clearFocus()
        keyboard?.hide()
    }

    BackHandler {
        dismissKeyboard()
        if (query.isNotEmpty()) query = "" else onBack()
    }
    Surface(color = MaterialTheme.colorScheme.background, modifier = Modifier.fillMaxSize()) {
        Column(
            Modifier.fillMaxSize()
                .windowInsetsPadding(WindowInsets.displayCutout.only(WindowInsetsSides.Horizontal))
                .imePadding()
                .navigationBarsPadding(),
        ) {
            MuseCompactTitleHeader(
                title = stringResource(R.string.ui106_workspace_tools_title),
                onBack = onBack,
                modifier = Modifier.museSafeTopInsetPadding(),
                horizontalPadding = MuseSettingsSizes.horizontalPadding,
                titleMaxLines = 2,
            )
            MuseSearchField(
                query = query,
                onQueryChange = { query = it },
                placeholder = stringResource(R.string.ui106_workspace_tools_search),
                onSearch = ::dismissKeyboard,
                modifier = Modifier.padding(horizontal = MuseSettingsSizes.horizontalPadding),
            )
            LazyColumn(
                modifier = Modifier.fillMaxWidth().weight(1f).testTag("paper_home_resources"),
                contentPadding = PaddingValues(
                    horizontal = MuseSettingsSizes.horizontalPadding,
                    vertical = MuseSpacing.sm,
                ),
            ) {
                groups.forEach { (group, entries) ->
                    item("heading_$group") { ResourceDirectoryHeading(stringResource(group)) }
                    itemsIndexed(entries, key = { _, (tool, _) -> tool.title }) { index, (tool, title) ->
                        ResourceDirectoryRow(
                            title = title,
                            icon = tool.icon,
                            onClick = {
                                dismissKeyboard()
                                tool.onClick()
                            },
                            modifier = Modifier.semantics { if (tool.selected) selected = true },
                            endIcon = if (tool.selected) MuseIcons.check else MuseIcons.chevronRight,
                        )
                        if (index < entries.lastIndex) MuseDivider()
                    }
                }
                if (groups.isEmpty() && query.isNotBlank()) {
                    item("no_resource_matches") {
                        MuseEmptyState(title = stringResource(R.string.command_palette_no_results))
                    }
                }
            }
        }
    }
}
