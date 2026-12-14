package io.zer0.muse.ui.screen

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.hideFromAccessibility
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.currentStateAsState
import io.zer0.muse.R
import io.zer0.muse.ui.common.focus.SafeAutoFocusEffect
import io.zer0.muse.ui.common.form.MuseTactileButton
import io.zer0.muse.ui.common.icons.MuseIcons
import io.zer0.muse.ui.common.surface.MusePageScaffold
import io.zer0.muse.ui.theme.MuseBorderWidth
import io.zer0.muse.ui.theme.MuseIconSizes
import io.zer0.muse.ui.theme.MusePaddings
import io.zer0.muse.ui.theme.MuseShapes
import io.zer0.muse.ui.theme.MuseSpacing
import io.zer0.muse.ui.theme.accentColors
import io.zer0.muse.ui.theme.pill

@Composable
internal fun SearchPageScaffold(
    query: String,
    placeholder: String,
    onQueryChange: (String) -> Unit,
    onClear: () -> Unit,
    onSubmit: () -> Unit,
    onBack: () -> Unit,
    inputEnabled: Boolean = true,
    clearEnabled: Boolean = true,
    imeAction: ImeAction = ImeAction.Search,
    content: @Composable ColumnScope.() -> Unit,
) {
    val focusRequester = remember { FocusRequester() }
    var focused by remember { mutableStateOf(false) }
    var hasFocused by rememberSaveable { mutableStateOf(false) }
    val lifecycleState by LocalLifecycleOwner.current.lifecycle.currentStateAsState()
    SafeAutoFocusEffect(
        condition = { lifecycleState.isAtLeast(Lifecycle.State.RESUMED) && !hasFocused },
        focusRequester = focusRequester,
    )
    MusePageScaffold(
        modifier = Modifier.windowInsetsPadding(WindowInsets.displayCutout.only(WindowInsetsSides.Horizontal)).imePadding(),
        topBarHandlesInsets = false,
        topBar = {
            Surface(color = MaterialTheme.colorScheme.background, modifier = Modifier.fillMaxWidth()) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(MuseSpacing.sm),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(MuseSpacing.sm),
                ) {
                    MuseTactileButton(
                        icon = MuseIcons.chevronLeft,
                        contentDescription = stringResource(R.string.action_back),
                        onClick = onBack,
                    )
                    Surface(
                        shape = MuseShapes.pill,
                        color = MaterialTheme.colorScheme.surfaceContainer,
                        border = BorderStroke(
                            MuseBorderWidth.hairline,
                            if (focused) MaterialTheme.accentColors.accent else MaterialTheme.colorScheme.outlineVariant,
                        ),
                        modifier = Modifier.weight(1f),
                    ) {
                        Row(
                            modifier = Modifier.heightIn(min = MuseIconSizes.touchTarget).padding(start = MuseSpacing.md),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(MuseSpacing.sm),
                        ) {
                            Icon(MuseIcons.search, null, Modifier.size(MuseIconSizes.iconSmall), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                            BasicTextField(
                                value = query,
                                onValueChange = onQueryChange,
                                enabled = inputEnabled,
                                modifier = Modifier.weight(1f)
                                    .heightIn(min = MuseIconSizes.touchTarget)
                                    .semantics { contentDescription = placeholder }
                                    .focusRequester(focusRequester)
                                    .onFocusChanged {
                                        focused = it.isFocused
                                        if (it.isFocused) hasFocused = true
                                    },
                                singleLine = true,
                                cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                                keyboardOptions = KeyboardOptions(imeAction = imeAction),
                                keyboardActions = KeyboardActions(onSearch = { onSubmit() }, onGo = { onSubmit() }),
                                textStyle = MaterialTheme.typography.bodyLarge.copy(color = MaterialTheme.colorScheme.onSurface),
                                decorationBox = { innerTextField ->
                                    Box(
                                        modifier = Modifier.heightIn(min = MuseIconSizes.touchTarget),
                                        contentAlignment = Alignment.CenterStart,
                                    ) {
                                        if (query.isEmpty()) {
                                            Text(
                                                text = placeholder,
                                                modifier = Modifier.clearAndSetSemantics { hideFromAccessibility() },
                                                style = MaterialTheme.typography.bodyLarge,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                            )
                                        }
                                        innerTextField()
                                    }
                                },
                            )
                            if (query.isNotEmpty()) {
                                MuseTactileButton(
                                    icon = MuseIcons.x,
                                    contentDescription = stringResource(R.string.common_clear),
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                    enabled = clearEnabled,
                                    iconSize = MuseIconSizes.iconMedium,
                                    size = MuseIconSizes.touchTarget,
                                    onClick = onClear,
                                )
                            } else {
                                Spacer(Modifier.width(MuseSpacing.xs))
                            }
                        }
                    }
                }
            }
        },
        containerColor = MaterialTheme.colorScheme.background,
    ) { innerPadding ->
        Column(Modifier.fillMaxSize().padding(innerPadding).navigationBarsPadding(), content = content)
    }
}

@Composable
internal fun SearchEmptyHint(text: String) {
    Text(
        text = text,
        modifier = Modifier.padding(horizontal = MusePaddings.screen, vertical = MuseSpacing.lg),
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        style = MaterialTheme.typography.bodyMedium,
    )
}

@Composable
internal fun SearchNoResults(
    modifier: Modifier = Modifier,
    title: String = stringResource(R.string.search_no_result),
    showSearchTip: Boolean = true,
) {
    Box(modifier = modifier, contentAlignment = Alignment.Center) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurface,
                textAlign = TextAlign.Center,
            )
            if (showSearchTip) {
                Text(
                    text = stringResource(R.string.search_try_other),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = MuseSpacing.xs),
                    textAlign = TextAlign.Center,
                )
            }
        }
    }
}
