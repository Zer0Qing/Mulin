package io.zer0.muse.miniphone.ui.misc

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.zer0.muse.miniphone.R
import io.zer0.muse.miniphone.data.db.entity.MpHolidayEventEntity
import io.zer0.muse.miniphone.data.misc.MpHolidayStore
import io.zer0.muse.miniphone.ui.misc.MiniPhoneMiscTags.Holiday
import io.zer0.muse.miniphone.ui.rememberMiniWrite
import io.zer0.muse.miniphone.ui.theme.MiniPhoneTheme
import kotlinx.coroutines.flow.Flow

@Composable
internal fun MiniPhoneHolidayScreen(
    events: Flow<List<MpHolidayEventEntity>>,
    onAdd: suspend (dateKey: String, name: String, note: String, year: Int) -> Unit,
    onDelete: (String) -> Unit,
    onBack: () -> Unit,
) {
    val colors = MiniPhoneTheme.colors
    val dimens = MiniPhoneTheme.dimens
    val rows by events.collectAsStateWithLifecycle(emptyList())
    val form = rememberSaveable(saver = HolidayFormState.Saver) { HolidayFormState() }
    val save = rememberMiniWrite()

    Column(modifier = Modifier.fillMaxSize().testTag(Holiday.PAGE).background(colors.background).imePadding()) {
        MiscHeader(stringResource(R.string.mp_holiday_title), Holiday.BACK, onBack)
        LazyColumn(
            modifier = Modifier.fillMaxWidth().weight(1f).testTag(Holiday.LIST),
            contentPadding = PaddingValues(bottom = dimens.pageMargin / 2),
            verticalArrangement = Arrangement.spacedBy(dimens.pageMargin / 2),
        ) {
            item(key = "holiday-form") {
                HolidayAddPanel(form, save, onAdd)
            }
            if (rows.isEmpty()) {
                item(key = "holiday-empty") {
                    Text(
                        text = stringResource(R.string.mp_holiday_empty),
                        style = MiniPhoneTheme.typography.caption,
                        color = colors.textSecondary,
                        modifier = Modifier.padding(horizontal = dimens.pageMargin).testTag(Holiday.EMPTY),
                    )
                }
            }
            items(rows, key = { it.id }) { event ->
                HolidayEventRow(event, onDelete = onDelete)
            }
        }
    }
}

@Composable
private fun HolidayEventRow(event: MpHolidayEventEntity, onDelete: (String) -> Unit) {
    val colors = MiniPhoneTheme.colors
    val typography = MiniPhoneTheme.typography
    Column(
        modifier = Modifier.fillMaxWidth().testTag(MiniPhoneMiscTags.Holiday.event(event.id))
            .padding(horizontal = 12.dp, vertical = 8.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(text = event.name, style = typography.body.copy(color = colors.textPrimary), modifier = Modifier.weight(1f))
            Text(text = event.dateKey, style = typography.caption.copy(color = colors.textSecondary))
        }
        Text(
            text = stringResource(
                if (MpHolidayStore.isRecurring(event)) R.string.mp_holiday_recurring else R.string.mp_holiday_once,
            ),
            style = typography.caption.copy(color = colors.accent),
            modifier = Modifier.padding(top = 2.dp),
        )
        if (event.note.isNotBlank()) {
            Text(
                text = event.note,
                style = typography.caption.copy(color = colors.textSecondary),
                modifier = Modifier.padding(top = 2.dp),
            )
        }
        MiscAction(
            label = stringResource(R.string.mp_memo_delete),
            tag = MiniPhoneMiscTags.Holiday.delete(event.id),
            enabled = true,
        ) { onDelete(event.id) }
    }
}
