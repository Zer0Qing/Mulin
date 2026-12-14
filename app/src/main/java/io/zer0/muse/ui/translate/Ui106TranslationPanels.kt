package io.zer0.muse.ui.translate

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.onClick as setClickSemantics
import androidx.compose.ui.semantics.semantics
import io.zer0.muse.R
import io.zer0.muse.ui.common.form.MuseChip
import io.zer0.muse.ui.common.form.MuseChipRole
import io.zer0.muse.ui.theme.MuseBorderWidth
import io.zer0.muse.ui.theme.MuseIconSizes
import io.zer0.muse.ui.theme.MusePaddings
import io.zer0.muse.ui.theme.MuseShapes

@Composable
internal fun Ui106TranslationPanel(content: @Composable () -> Unit) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = MuseShapes.extraLarge,
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(MuseBorderWidth.hairline, MaterialTheme.colorScheme.outlineVariant),
    ) {
        Column(
            modifier = Modifier.padding(MusePaddings.cardInner),
            verticalArrangement = Arrangement.spacedBy(MusePaddings.contentGap),
        ) {
            content()
        }
    }
}

@Composable
internal fun Ui106TranslationStyleAction(style: String, enabled: Boolean, onClick: () -> Unit) {
    val action = stringResource(R.string.translate_page_style_label)
    MuseChip(
        chipRole = MuseChipRole.Button,
        selected = false,
        label = style,
        enabled = enabled,
        onClick = onClick,
        modifier = Modifier.heightIn(min = MuseIconSizes.touchTarget).semantics { setClickSemantics(label = action, action = null) },
    )
}
