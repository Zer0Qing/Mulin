@file:Suppress("FunctionNaming")

package io.zer0.muse.ui.chat

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import io.zer0.muse.R
import io.zer0.muse.ui.common.chat.MessageSelectionLens
import io.zer0.muse.ui.common.icons.MuseIcons
import io.zer0.muse.ui.common.navigation.MuseTopBarIconButton
import io.zer0.muse.ui.theme.MusePaddings

/** 整屏保留足够的拖动选区空间，选区和上下文菜单交给平台。 */
@Composable
fun TextSelectionPanel(text: String, onDismiss: () -> Unit, onCopyAll: (() -> Unit)? = null) {
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(
            usePlatformDefaultWidth = false,
            decorFitsSystemWindows = false,
        ),
    ) {
        Surface(
            modifier = Modifier.fillMaxSize(),
            color = MaterialTheme.colorScheme.background,
        ) {
            Column(modifier = Modifier.fillMaxSize()) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .statusBarsPadding()
                        .padding(
                            horizontal = MusePaddings.screen,
                            vertical = MusePaddings.contentGap,
                        ),
                ) {
                    MuseTopBarIconButton(
                        icon = MuseIcons.x,
                        contentDescription = stringResource(R.string.common_close),
                        onClick = onDismiss,
                        solid = false,
                        modifier = Modifier.align(Alignment.CenterStart),
                    )
                    if (onCopyAll != null) {
                        MuseTopBarIconButton(
                            icon = MuseIcons.copy,
                            contentDescription = stringResource(R.string.common_copy),
                            onClick = onCopyAll,
                            solid = false,
                            modifier = Modifier.align(Alignment.CenterEnd),
                        )
                    }
                    Text(
                        text = stringResource(R.string.action_select_text),
                        style = MaterialTheme.typography.titleMedium,
                        textAlign = TextAlign.Center,
                        modifier = Modifier
                            .align(Alignment.Center)
                            .fillMaxWidth()
                            .padding(horizontal = MusePaddings.emptyStateGap),
                    )
                }

                MessageSelectionLens { lens ->
                    SelectionContainer {
                        Text(
                            text = text,
                            style = MaterialTheme.typography.bodyLarge,
                            color = MaterialTheme.colorScheme.onSurface,
                            modifier = lens
                                .fillMaxSize()
                                .verticalScroll(rememberScrollState())
                                .padding(horizontal = MusePaddings.screen)
                                .padding(bottom = MusePaddings.sectionGap)
                                .navigationBarsPadding(),
                        )
                    }
                }
            }
        }
    }
}
