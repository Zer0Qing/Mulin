package io.zer0.muse.miniphone.ui.shell

import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.TextButton
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import io.zer0.muse.miniphone.R
import io.zer0.muse.miniphone.ui.icons.MiniPhoneIcons
import io.zer0.muse.miniphone.ui.theme.MiniPhoneTheme

@Composable
internal fun MiniTextAction(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    TextButton(
        onClick = onClick,
        enabled = enabled,
        modifier = modifier.heightIn(min = MiniPhoneTheme.dimens.pageHeaderHeight),
        shape = CircleShape,
    ) {
        Text(text, style = MaterialTheme.typography.labelMedium)
    }
}

@Composable
internal fun Ui106MiniPanel(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    val dimens = MiniPhoneTheme.dimens
    val colors = MiniPhoneTheme.colors
    val shape = RoundedCornerShape(dimens.settingsCardRadius)
    Surface(
        modifier = modifier.fillMaxWidth().border(dimens.settingsHairline, colors.divider, shape),
        shape = shape,
        color = colors.surface,
        contentColor = colors.textPrimary,
    ) {
        Column(content = content)
    }
}

@Composable
internal fun Ui106MiniSectionTitle(text: String, modifier: Modifier = Modifier) {
    val dimens = MiniPhoneTheme.dimens
    Text(
        text = text,
        modifier = modifier
            .fillMaxWidth()
            .padding(vertical = dimens.pageMargin / 2)
            .semantics { heading() },
        style = MaterialTheme.typography.titleSmall,
        color = MiniPhoneTheme.colors.textSecondary,
    )
}

@Composable
internal fun Ui106MiniSearch(
    query: String,
    onQueryChange: (String) -> Unit,
    labelRes: Int,
    tag: String,
    modifier: Modifier = Modifier,
) {
    val focusManager = LocalFocusManager.current
    val dimens = MiniPhoneTheme.dimens
    OutlinedTextField(
        value = query,
        onValueChange = onQueryChange,
        modifier = modifier.fillMaxWidth().testTag(tag),
        textStyle = MiniPhoneTheme.typography.body,
        label = { Text(stringResource(labelRes)) },
        trailingIcon = if (query.isNotEmpty()) {
            {
                IconButton(onClick = { onQueryChange("") }) {
                    Icon(
                        imageVector = MiniPhoneIcons.Plus,
                        contentDescription = stringResource(R.string.ui106_mini_clear_search),
                        modifier = Modifier.graphicsLayer { rotationZ = 45f },
                    )
                }
            }
        } else {
            null
        },
        singleLine = true,
        shape = RoundedCornerShape(dimens.cardRadius),
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
        keyboardActions = KeyboardActions(onSearch = { focusManager.clearFocus() }),
    )
}

@Composable
internal fun Ui106MiniEmpty(
    title: String,
    modifier: Modifier = Modifier,
    hint: String? = null,
    action: @Composable () -> Unit = {},
) {
    val colors = MiniPhoneTheme.colors
    val typography = MiniPhoneTheme.typography
    val dimens = MiniPhoneTheme.dimens
    Column(
        modifier = modifier.fillMaxWidth().padding(vertical = dimens.pageMargin),
        verticalArrangement = Arrangement.spacedBy(dimens.pageMargin / 2),
    ) {
        Text(title, color = colors.textPrimary, style = typography.title)
        if (hint != null) Text(hint, color = colors.textSecondary, style = typography.body)
        action()
    }
}

@Composable
internal fun Ui106MiniChevron() {
    Icon(
        imageVector = MiniPhoneIcons.Chevron,
        contentDescription = null,
        modifier = Modifier.size(MiniPhoneTheme.dimens.statusIcon),
        tint = MiniPhoneTheme.colors.textSecondary,
    )
}

@Composable
internal fun Ui106MiniIconButton(
    imageVector: ImageVector,
    description: String,
    tag: String,
    onClick: () -> Unit,
) {
    val dimens = MiniPhoneTheme.dimens
    IconButton(
        onClick = onClick,
        modifier = Modifier.size(dimens.pageHeaderHeight).testTag(tag),
    ) {
        Icon(
            imageVector = imageVector,
            contentDescription = description,
            tint = MiniPhoneTheme.colors.textPrimary,
            modifier = Modifier.size(dimens.tabIcon),
        )
    }
}
