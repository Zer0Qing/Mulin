package io.zer0.muse.ui.settings

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import io.zer0.muse.R
import io.zer0.muse.ui.common.form.MuseTwoPageTabs
import io.zer0.muse.ui.theme.MusePaddings
import io.zer0.muse.ui.theme.MuseSpacing

@Composable
internal fun AuthorSupportPage(onBack: () -> Unit) {
    var selected by rememberSaveable { mutableIntStateOf(0) }
    val payment = if (selected == 0) R.string.author_support_alipay else R.string.author_support_wechat
    SettingsSubPageScaffold(stringResource(R.string.author_support_title), onBack) {
        item("platform") {
            MuseTwoPageTabs(
                first = stringResource(R.string.author_support_alipay),
                second = stringResource(R.string.author_support_wechat),
                selectedIndex = selected,
                onSelect = { selected = it },
                modifier = Modifier.padding(top = MuseSpacing.lg),
            )
        }
        item("code") {
            Column(
                modifier = Modifier.fillMaxWidth(),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(MuseSpacing.lg),
            ) {
                Box(
                    Modifier.widthIn(max = MusePaddings.supportCodeMaxWidth)
                        .fillMaxWidth()
                        .aspectRatio(1f)
                        .background(Color.White),
                    contentAlignment = Alignment.Center,
                ) {
                    Image(
                        painter = painterResource(if (selected == 0) R.drawable.author_support_alipay else R.drawable.author_support_wechat),
                        contentDescription = stringResource(R.string.author_support_code_label, stringResource(payment)),
                        modifier = Modifier.fillMaxWidth().padding(MuseSpacing.md),
                        contentScale = ContentScale.Fit,
                    )
                }
                Text(
                    stringResource(if (selected == 0) R.string.author_support_scan_alipay else R.string.author_support_scan_wechat),
                    textAlign = TextAlign.Center,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}
