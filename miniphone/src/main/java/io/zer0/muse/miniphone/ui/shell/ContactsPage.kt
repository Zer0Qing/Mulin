package io.zer0.muse.miniphone.ui.shell

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import io.zer0.muse.miniphone.R
import io.zer0.muse.miniphone.api.MpCharacter
import io.zer0.muse.miniphone.ui.chat.MiniPhoneChatAvatar
import io.zer0.muse.miniphone.ui.theme.MiniPhoneTheme
import kotlinx.coroutines.launch

@Composable
internal fun ContactsPage(
    sections: List<MiniPhoneContactSection>,
    modifier: Modifier = Modifier,
    openingContact: Boolean = false,
    hidden: Set<String> = emptySet(),
    onChatEntry: (String, Boolean) -> Unit = { _, _ -> },
    onOpenContact: (String) -> Unit = {},
) {
    var query by rememberSaveable { mutableStateOf("") }
    val dimens = MiniPhoneTheme.dimens
    val listState = rememberLazyListState()
    val scrollScope = rememberCoroutineScope()
    val search = query.trim()
    val visible = remember(sections, search) {
        if (search.isEmpty()) {
            sections
        } else {
            sections.mapNotNull { section ->
                val matches = section.contacts.filter { it.name.contains(search, ignoreCase = true) }
                section.copy(contacts = matches).takeIf { matches.isNotEmpty() }
            }
        }
    }
    val headerIndices = remember(visible) { contactHeaderIndices(visible) }
    Column(modifier.fillMaxSize()) {
        if (sections.isNotEmpty()) {
            Ui106MiniSearch(
                query = query,
                onQueryChange = {
                    query = it
                    listState.requestScrollToItem(0)
                },
                labelRes = R.string.ui106_mini_search_contacts,
                tag = "ui106-mini-contact-search",
                modifier = Modifier.padding(horizontal = dimens.pageMargin),
            )
        }
        if (openingContact) {
            LinearProgressIndicator(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = dimens.pageMargin)
                    .testTag("ui106-mini-opening-contact"),
            )
        }
        Row(Modifier.weight(1f).fillMaxWidth()) {
            LazyColumn(
                state = listState,
                modifier = Modifier.weight(1f).fillMaxSize(),
                contentPadding = PaddingValues(horizontal = dimens.pageMargin, vertical = dimens.pageMargin / 2),
            ) {
                if (sections.isEmpty()) {
                    item(key = "ui106-mini-no-contacts") {
                        Ui106MiniEmpty(
                            title = stringResource(R.string.mp_contacts_empty_title),
                            hint = stringResource(R.string.mp_contacts_empty_hint),
                            modifier = Modifier.testTag(MiniPhoneTags.EMPTY_CONTACTS),
                        )
                    }
                } else if (visible.isEmpty()) {
                    item(key = "ui106-mini-no-contact-matches") {
                        Ui106MiniEmpty(
                            title = stringResource(R.string.ui106_mini_no_contact_matches),
                            modifier = Modifier.testTag("ui106-mini-no-contact-matches")
                                .semantics { liveRegion = LiveRegionMode.Polite },
                        )
                    }
                }
                visible.forEach { section ->
                    item(key = "header-${section.key}") {
                        Text(
                            text = section.key,
                            style = MiniPhoneTheme.typography.caption,
                            color = MiniPhoneTheme.colors.textSecondary,
                            modifier = Modifier.fillMaxWidth()
                                .padding(vertical = dimens.pageMargin / 4)
                                .testTag(MiniPhoneTags.contactHeader(section.key))
                                .semantics { heading() },
                        )
                    }
                    items(items = section.contacts, key = { "person-${it.id}" }) { character ->
                        if (character.id in hidden) {
                            MiniTextAction(
                                text = stringResource(R.string.mp_show_chat_entry, character.name),
                                modifier = Modifier.fillMaxWidth(),
                                enabled = !openingContact,
                                onClick = { onChatEntry(character.id, true) },
                            )
                        } else {
                            ContactPersonRow(
                                character = character,
                                enabled = !openingContact,
                                onClick = { onOpenContact(character.id) },
                            )
                            MiniTextAction(
                                text = stringResource(R.string.mp_hide_chat_entry),
                                onClick = { onChatEntry(character.id, false) },
                                enabled = !openingContact,
                            )
                        }
                    }
                }
            }
            if (visible.size > 1) {
                Ui106MiniContactIndex(visible) { key ->
                    headerIndices[key]?.let { index ->
                        scrollScope.launch { listState.scrollToItem(index) }
                    }
                }
            }
        }
    }
}

@Composable
private fun Ui106MiniContactIndex(sections: List<MiniPhoneContactSection>, onSelect: (String) -> Unit) {
    val dimens = MiniPhoneTheme.dimens
    LazyColumn(
        modifier = Modifier.width(dimens.pageHeaderHeight).testTag(MiniPhoneTags.CONTACT_INDEX),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        items(sections, key = { it.key }) { section ->
            TextButton(
                onClick = { onSelect(section.key) },
                contentPadding = PaddingValues(dimens.pageMargin / 4),
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = dimens.pageHeaderHeight)
                    .testTag(MiniPhoneTags.contactIndex(section.key)),
            ) {
                Text(section.key, style = MiniPhoneTheme.typography.caption)
            }
        }
    }
}

@Composable
private fun ContactPersonRow(character: MpCharacter, enabled: Boolean, onClick: () -> Unit) {
    val colors = MiniPhoneTheme.colors
    val dimens = MiniPhoneTheme.dimens
    val typography = MiniPhoneTheme.typography
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .testTag(MiniPhoneTags.contact(character.id))
            .clip(RoundedCornerShape(dimens.cardRadius))
            .clickable(enabled = enabled, onClick = onClick)
            .heightIn(min = dimens.settingsRowHeight)
            .padding(vertical = dimens.pageMargin / 2),
        horizontalArrangement = Arrangement.spacedBy(dimens.pageMargin),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        MiniPhoneChatAvatar(name = character.name, avatarUri = character.avatarUri, size = dimens.avatarList)
        Column(Modifier.weight(1f)) {
            Text(
                text = character.name,
                style = typography.title,
                color = colors.textPrimary,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            val tagline = character.tagline.orEmpty()
            if (tagline.isNotBlank()) {
                Text(
                    text = tagline,
                    style = typography.caption,
                    color = colors.textSecondary,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        Ui106MiniChevron()
    }
    HorizontalDivider(
        modifier = Modifier.padding(start = dimens.avatarList + dimens.pageMargin),
        thickness = dimens.settingsHairline,
        color = colors.divider,
    )
}

internal fun contactHeaderIndices(sections: List<MiniPhoneContactSection>): Map<String, Int> {
    val indices = mutableMapOf<String, Int>()
    var cursor = 0
    sections.forEach { section ->
        indices[section.key] = cursor
        cursor += 1 + section.contacts.size
    }
    return indices
}
