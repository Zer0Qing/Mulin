package io.zer0.muse.ui.account

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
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
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil.compose.SubcomposeAsyncImage
import io.zer0.common.Logger
import io.zer0.common.avatarInitial
import io.zer0.common.resultOf
import io.zer0.muse.R
import io.zer0.muse.data.AvatarStorage
import io.zer0.muse.data.SettingsRepository
import io.zer0.muse.ui.common.feedback.MuseDialog
import io.zer0.muse.ui.common.feedback.MuseToast
import io.zer0.muse.ui.common.icons.MuseIcons
import io.zer0.muse.ui.common.surface.CardGroup
import io.zer0.muse.ui.common.surface.destructiveItem
import io.zer0.muse.ui.common.surface.navigationItem
import io.zer0.muse.ui.common.state.MuseLoadingState
import io.zer0.muse.ui.settings.SettingsFormScaffold
import io.zer0.muse.ui.theme.MuseIconSizes
import io.zer0.muse.util.launchSafely
import kotlinx.coroutines.launch
import org.koin.compose.koinInject

@Composable
fun AccountScreen(onBack: () -> Unit, onOpenUserProfile: () -> Unit, onOpenDataManagement: (() -> Unit)? = null) {
    val settings: SettingsRepository = koinInject()
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val account by settings.accountStateFlow.collectAsStateWithLifecycle(initialValue = null)
    val currentName = account?.profileName.orEmpty()
    var draftName by rememberSaveable { mutableStateOf<String?>(null) }
    val displayName = draftName ?: currentName
    var saving by remember { mutableStateOf(false) }
    var avatarSaving by remember { mutableStateOf(false) }
    var pendingExit by rememberSaveable { mutableStateOf<Ui106AccountExit?>(null) }
    var pendingSafety by rememberSaveable { mutableStateOf<AccountSafetyAction?>(null) }
    var signingOut by remember { mutableStateOf(false) }
    val busy = saving || avatarSaving || signingOut
    val nameChanged = draftName != null && displayName.trim() != currentName.trim()
    val canSave = account != null && nameChanged && displayName.isNotBlank() && !busy

    val pickAvatarLauncher = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri != null && !saving && !avatarSaving) {
            avatarSaving = true
            scope.launch {
                try {
                    val saved = resultOf { settings.saveAccountAvatar(uri.toString()) }
                        .onError { _, cause -> Logger.w("Account", "Could not save avatar", cause) }
                        .getOrNull()
                    if (saved.isNullOrBlank()) {
                        MuseToast.show(context.getString(R.string.assistant_detail_avatar_save_failed))
                    }
                } finally {
                    avatarSaving = false
                }
            }
        }
    }

    val performSave: () -> Unit = {
        val name = (draftName ?: currentName).trim()
        if (account != null && name.isNotEmpty() && name != currentName.trim() && !saving && !avatarSaving) {
            saving = true
            scope.launch {
                try {
                    resultOf { settings.updateUserProfile { it.copy(userNickName = name) } }
                        .onSuccess { onBack() }
                        .onError { _, cause ->
                            Logger.w("Account", "Could not save profile name", cause)
                            MuseToast.show(context.getString(R.string.common_save_failed))
                        }
                } finally {
                    saving = false
                }
            }
        }
    }

    fun leave(destination: Ui106AccountExit) {
        draftName = null
        when (destination) {
            Ui106AccountExit.Back -> onBack()
            Ui106AccountExit.UserProfile -> onOpenUserProfile()
        }
    }

    fun requestExit(destination: Ui106AccountExit) {
        if (saving || avatarSaving || signingOut) return
        if (nameChanged) pendingExit = destination else leave(destination)
    }

    fun confirmSafety(action: AccountSafetyAction) {
        pendingSafety = null
        when (action) {
            AccountSafetyAction.ClearCache -> onOpenDataManagement?.invoke()
            AccountSafetyAction.Logout -> {
                if (signingOut || saving || avatarSaving) return
                signingOut = true
                scope.launch {
                    try {
                        resultOf { settings.logout() }
                            .onSuccess {
                                draftName = null
                                MuseToast.show(context.getString(R.string.finish_n_account_logout_done))
                                onBack()
                            }
                            .onError { _, cause ->
                                Logger.w("Account", "Could not sign out", cause)
                                MuseToast.show(context.getString(R.string.common_save_failed))
                            }
                    } finally {
                        signingOut = false
                    }
                }
            }
            AccountSafetyAction.DeleteAccount -> Unit
        }
    }

    SettingsFormScaffold(
        title = stringResource(R.string.settings_paper_profile),
        dirty = nameChanged,
        saveEnabled = canSave,
        saving = saving,
        onSave = performSave,
        onDismiss = onBack,
        onRequestBack = { requestExit(Ui106AccountExit.Back) },
    ) {
        if (account == null) {
            item(key = "account_loading") { MuseLoadingState() }
        } else {
            item(key = "account_name_card") {
                Ui106AccountProfileCard(
                    name = displayName,
                    avatarUri = account?.avatarUri,
                    busy = busy,
                    nameMissing = nameChanged && displayName.isBlank(),
                    avatarSaving = avatarSaving,
                    onAvatarClick = { pickAvatarLauncher.launchSafely("image/*", context) },
                    onNameChange = { draftName = it },
                )
            }
            item(key = "account_profile_entry") {
                Ui106AccountProfileEntry(busy) { requestExit(Ui106AccountExit.UserProfile) }
            }
            item(key = "account_safety") {
                CardGroup(title = { Text(stringResource(R.string.ui106_safety_privacy)) }) {
                    if (onOpenDataManagement != null) {
                        navigationItem(
                            title = stringResource(R.string.finish_n_account_clear_cache),
                            subtitle = stringResource(R.string.finish_n_account_clear_cache_confirm),
                            enabled = !busy,
                            titleMaxLines = Int.MAX_VALUE,
                            onClick = { pendingSafety = AccountSafetyAction.ClearCache },
                        )
                    }
                    navigationItem(
                        title = stringResource(R.string.finish_n_account_logout),
                        subtitle = stringResource(R.string.finish_n_account_logout_confirm),
                        enabled = !busy,
                        titleMaxLines = Int.MAX_VALUE,
                        onClick = { pendingSafety = AccountSafetyAction.Logout },
                    )
                    destructiveItem(
                        title = stringResource(R.string.finish_n_account_delete),
                        enabled = !busy,
                        onClick = { pendingSafety = AccountSafetyAction.DeleteAccount },
                    )
                }
            }
        }
    }

    pendingSafety?.let { action ->
        val destructive = AccountSafetyPolicy.destructive(action)
        MuseDialog(
            onDismissRequest = { pendingSafety = null },
            title = stringResource(action.titleRes),
            content = { Text(stringResource(action.messageRes)) },
            confirmText = stringResource(action.confirmRes),
            onConfirm = { confirmSafety(action) },
            dismissText = if (action == AccountSafetyAction.DeleteAccount) null else stringResource(R.string.common_cancel),
            onDismiss = { pendingSafety = null },
            destructive = destructive,
        )
    }

    pendingExit?.let { destination ->
        MuseDialog(
            onDismissRequest = { pendingExit = null },
            title = stringResource(R.string.settings_unsaved_changes_title),
            content = { Text(stringResource(R.string.ui106_about_discard_name)) },
            confirmText = stringResource(R.string.settings_unsaved_discard),
            onConfirm = {
                pendingExit = null
                leave(destination)
            },
            dismissText = stringResource(R.string.common_cancel),
            onDismiss = { pendingExit = null },
            destructive = true,
        )
    }
}

private enum class Ui106AccountExit { Back, UserProfile }

@Composable
internal fun UserProfilePortrait(userName: String, avatarUri: String?, modifier: Modifier = Modifier) {
    Surface(modifier = modifier, shape = CircleShape, color = MaterialTheme.colorScheme.primaryContainer) {
        if (avatarUri.isNullOrBlank()) {
            ProfilePortraitPlaceholder(userName)
        } else {
            SubcomposeAsyncImage(
                model = remember(avatarUri) { AvatarStorage.imageModel(avatarUri) },
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize().clip(CircleShape),
                loading = { ProfilePortraitPlaceholder(userName) },
                error = { ProfilePortraitPlaceholder(userName) },
            )
        }
    }
}

@Composable
private fun ProfilePortraitPlaceholder(userName: String) {
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        val initial = userName.avatarInitial()
        if (initial.isBlank()) {
            Icon(MuseIcons.user, null, Modifier.size(MuseIconSizes.iconLarge), tint = MaterialTheme.colorScheme.onPrimaryContainer)
        } else {
            Text(initial, style = MaterialTheme.typography.headlineLarge, color = MaterialTheme.colorScheme.onPrimaryContainer)
        }
    }
}
