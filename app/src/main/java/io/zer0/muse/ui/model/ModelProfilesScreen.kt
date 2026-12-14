package io.zer0.muse.ui.model

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil.compose.AsyncImage
import io.zer0.common.resultOf
import io.zer0.muse.R
import io.zer0.muse.data.AtomicFileStore
import io.zer0.muse.data.ModelProfile
import io.zer0.muse.data.SettingsRepository
import io.zer0.muse.data.assistant.AvatarStorage
import io.zer0.muse.ui.chat.ListActionFeedback
import io.zer0.muse.ui.chat.rememberListAction
import io.zer0.muse.ui.common.form.MuseSearchField
import io.zer0.muse.ui.common.form.MuseSwitch
import io.zer0.muse.ui.common.icons.MuseIcons
import io.zer0.muse.ui.common.navigation.MuseTopBar
import io.zer0.muse.ui.common.state.MuseEmptyState
import io.zer0.muse.ui.common.state.MuseSpinner
import io.zer0.muse.ui.common.surface.MusePageScaffold
import io.zer0.muse.ui.theme.MuseBorderWidth
import io.zer0.muse.ui.theme.MuseIconSizes
import io.zer0.muse.ui.theme.MusePaddings
import io.zer0.muse.ui.theme.MuseShapes
import io.zer0.muse.ui.theme.MuseSpacing
import io.zer0.muse.ui.theme.bodyLargeStrong
import io.zer0.muse.util.launchSafely
import java.io.File
import java.io.IOException
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import org.koin.compose.koinInject

@Composable
fun ModelProfilesScreen(onBack: () -> Unit, settings: SettingsRepository = koinInject()) {
    val context = LocalContext.current
    val providers by settings.providersFlow.collectAsStateWithLifecycle(initialValue = null)
    val profiles by settings.modelProfilesFlow.collectAsStateWithLifecycle(initialValue = null)
    val save = rememberListAction()
    var query by rememberSaveable { mutableStateOf("") }
    var pendingModelId by rememberSaveable { mutableStateOf<String?>(null) }
    val imageLauncher = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        val modelId = pendingModelId ?: return@rememberLauncherForActivityResult
        pendingModelId = null
        if (uri == null) return@rememberLauncherForActivityResult
        val current = profiles?.get(modelId) ?: ModelProfile()
        val stillUsed = profiles?.any { (id, profile) -> id != modelId && profile.avatarUrl == current.avatarUrl } == true
        save.submit(onSuccess = {}) {
            resultOf {
                withContext(Dispatchers.IO + NonCancellable) {
                    val directory = File(context.filesDir, "avatars")
                    val file = File(directory, "model_${UUID.randomUUID()}.jpg")
                    var saved = false
                    try {
                        val input = context.contentResolver.openInputStream(uri) ?: throw IOException("Avatar stream unavailable")
                        input.use { source ->
                            AtomicFileStore.write(file) { output ->
                                if (source.copyTo(output) == 0L) throw IOException("Avatar stream is empty")
                            }
                        }
                        settings.saveModelProfile(modelId, current.copy(avatarUrl = Uri.fromFile(file).toString()))
                        saved = true
                    } finally {
                        if (!saved) AvatarStorage.removeFile(file)
                    }
                    val oldPath = Uri.parse(current.avatarUrl).path
                    val oldFile = oldPath?.let(::File)
                    if (!stillUsed && oldFile != null && oldFile.parentFile == directory &&
                        oldFile.name.matches(Regex("model_[0-9a-f-]{36}[.]jpg"))
                    ) {
                        AvatarStorage.removeFile(oldFile)
                    }
                }
            }.isSuccess
        }
    }

    MusePageScaffold(
        topBar = { MuseTopBar(title = stringResource(R.string.model_profile_title), onBack = onBack) },
        containerColor = MaterialTheme.colorScheme.background,
    ) { innerPadding ->
        val providerList = providers
        val modelProfiles = profiles
        when {
            providerList == null || modelProfiles == null -> {
                Box(Modifier.fillMaxSize().padding(innerPadding), contentAlignment = Alignment.Center) {
                    MuseSpinner()
                }
            }
            providerList.none { it.models.isNotEmpty() } -> {
                Box(Modifier.fillMaxSize().padding(innerPadding), contentAlignment = Alignment.Center) {
                    MuseEmptyState(
                        icon = MuseIcons.memoryChip,
                        title = stringResource(R.string.model_profile_empty_title),
                        subtitle = stringResource(R.string.model_profile_empty_subtitle),
                    )
                }
            }
            else -> {
                val keyword = query.trim()
                val groups = providerList.mapNotNull { provider ->
                    val name = provider.displayName.ifBlank { provider.type.name }
                    val matches = provider.models.distinctBy { it.id }.filter { model ->
                        name.contains(keyword, ignoreCase = true) || model.name.contains(keyword, ignoreCase = true) ||
                            model.id.contains(keyword, ignoreCase = true)
                    }
                    if (matches.isEmpty()) null else provider to matches
                }
                LazyColumn(
                    modifier = Modifier.fillMaxSize().padding(innerPadding),
                    contentPadding = PaddingValues(MusePaddings.screen),
                    verticalArrangement = Arrangement.spacedBy(MuseSpacing.xs),
                ) {
                    item(key = "avatar-search") {
                        Column(verticalArrangement = Arrangement.spacedBy(MuseSpacing.sm)) {
                            MuseSearchField(
                                query = query,
                                onQueryChange = { query = it },
                                placeholder = stringResource(R.string.ui106_models_search),
                            )
                            ListActionFeedback(save, R.string.assistant_detail_avatar_save_failed)
                        }
                    }
                    if (groups.isEmpty()) {
                        item(key = "avatar-empty") {
                            Text(
                                stringResource(R.string.provider_edit_no_model_matches),
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(vertical = MuseSpacing.lg),
                            )
                        }
                    }
                    groups.forEach { (provider, models) ->
                        val name = provider.displayName.ifBlank { provider.type.name }
                        item(key = "avatar-provider:${provider.id}") {
                            Text(
                                name,
                                modifier = Modifier.padding(top = MuseSpacing.md, bottom = MuseSpacing.xs).semantics { heading() },
                                style = MaterialTheme.typography.titleSmall,
                            )
                        }
                        items(models, key = { "avatar:${provider.id.length}:${provider.id}${it.id}" }) { model ->
                            val profile = modelProfiles[model.id] ?: ModelProfile()
                            Ui106ModelProfileRow(
                                providerName = name,
                                modelName = model.name.ifBlank { model.id },
                                profile = profile,
                                enabled = !save.pending && pendingModelId == null,
                                onToggleShow = { show ->
                                    save.submit(onSuccess = {}) {
                                        resultOf { settings.saveModelProfile(model.id, profile.copy(showAvatar = show)) }.isSuccess
                                    }
                                },
                                onPickImage = {
                                    pendingModelId = model.id
                                    if (!imageLauncher.launchSafely("image/*", context)) pendingModelId = null
                                },
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun Ui106ModelProfileRow(
    providerName: String,
    modelName: String,
    profile: ModelProfile,
    enabled: Boolean,
    onToggleShow: (Boolean) -> Unit,
    onPickImage: () -> Unit,
) {
    val editLabel = stringResource(
        if (profile.avatarUrl.isBlank()) R.string.assistant_avatar_choose else R.string.assistant_avatar_replace,
    )
    Surface(
        shape = MuseShapes.medium,
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(MuseBorderWidth.hairline, MaterialTheme.colorScheme.outlineVariant),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(MusePaddings.cardInner),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(MuseSpacing.sm),
        ) {
            Row(
                modifier = Modifier.weight(1f)
                    .clickable(enabled = enabled, role = Role.Button, onClick = onPickImage)
                    .semantics { contentDescription = editLabel },
                horizontalArrangement = Arrangement.spacedBy(MuseSpacing.sm),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Surface(
                    modifier = Modifier.size(MusePaddings.touchTarget).clip(CircleShape),
                    shape = CircleShape,
                    color = MaterialTheme.colorScheme.surfaceContainer,
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(MuseIcons.camera, null, Modifier.size(MuseIconSizes.iconMedium))
                        if (profile.avatarUrl.isNotBlank()) {
                            AsyncImage(
                                model = profile.avatarUrl,
                                contentDescription = null,
                                contentScale = ContentScale.Crop,
                                modifier = Modifier.fillMaxSize(),
                            )
                        }
                    }
                }
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(MuseSpacing.xxs)) {
                    Text(modelName, style = MaterialTheme.typography.bodyLargeStrong)
                    Text(editLabel, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            MuseSwitch(
                checked = profile.showAvatar,
                onCheckedChange = onToggleShow.takeIf { enabled },
                contentDescription = stringResource(R.string.access_avatar, modelName, providerName),
                modifier = Modifier.testTag("ui106_models_show_avatar"),
            )
        }
    }
}
