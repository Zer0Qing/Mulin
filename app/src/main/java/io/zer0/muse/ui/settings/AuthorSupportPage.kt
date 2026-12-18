package io.zer0.muse.ui.settings

import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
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
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import io.zer0.muse.R
import io.zer0.muse.feedback.FeedbackType
import io.zer0.muse.ui.common.form.MuseTwoPageTabs
import io.zer0.muse.ui.common.icons.MuseIcons
import io.zer0.muse.ui.common.surface.CardGroup
import io.zer0.muse.ui.common.surface.navigationItem
import io.zer0.muse.ui.theme.MusePaddings
import io.zer0.muse.ui.theme.MuseSpacing

@Composable
internal fun AuthorSupportPage(
    onBack: () -> Unit,
    onOpenFeedback: (FeedbackType) -> Unit,
) {
    var selected by rememberSaveable { mutableIntStateOf(0) }
    val alipay = selected == 0
    val payment = if (alipay) R.string.author_support_alipay else R.string.author_support_wechat
    SettingsSubPageScaffold(stringResource(R.string.author_support_title), onBack) {
        item("payment") {
            CardGroup {
                content(key = "method") {
                    MuseTwoPageTabs(
                        first = stringResource(R.string.author_support_alipay),
                        second = stringResource(R.string.author_support_wechat),
                        selectedIndex = selected,
                        onSelect = { selected = it },
                    )
                }
                content(key = "code") {
                    Column(
                        modifier = Modifier.fillMaxWidth().padding(MusePaddings.cardInner),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(MuseSpacing.md),
                    ) {
                        Text(
                            text = stringResource(if (alipay) R.string.author_support_scan_alipay else R.string.author_support_scan_wechat),
                            textAlign = TextAlign.Center,
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Image(
                            painter = painterResource(
                                if (alipay) R.drawable.author_support_alipay else R.drawable.author_support_wechat,
                            ),
                            contentDescription = stringResource(R.string.author_support_code_label, stringResource(payment)),
                            modifier = Modifier.widthIn(max = MusePaddings.supportCodeMaxWidth).fillMaxWidth(),
                            contentScale = ContentScale.Fit,
                        )
                    }
                }
            }
        }
        item("feedback") {
            CardGroup {
                navigationItem(
                    key = "experience_feedback",
                    title = stringResource(R.string.feedback_type_experience),
                    icon = MuseIcons.edit,
                    titleMaxLines = SETTINGS_DIRECTORY_TITLE_LINES,
                    onClick = { onOpenFeedback(FeedbackType.EXPERIENCE) },
                )
                navigationItem(
                    key = "issue_feedback",
                    title = stringResource(R.string.feedback_type_issue),
                    icon = MuseIcons.bug,
                    titleMaxLines = SETTINGS_DIRECTORY_TITLE_LINES,
                    onClick = { onOpenFeedback(FeedbackType.ISSUE) },
                )
            }
        }
    }
}
