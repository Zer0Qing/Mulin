package io.zer0.muse.ui.settings

import io.zer0.muse.backup.BackupService
import io.zer0.muse.backup.CloudBackupConfig
import io.zer0.muse.backup.destinationId
import io.zer0.muse.backup.operationConfig
import okhttp3.HttpUrl.Companion.defaultPort
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

internal const val UX89_CLOUD_LATEST_COPY = "muse-backup-latest.json"
private val cloudBucketLabel = Regex("[A-Za-z0-9._-]+")

internal enum class Ux89CloudBackupFile {
    NOT_CONFIGURED,
    MODE_UNAVAILABLE,
    DEVICE_ENCRYPTED,
    ENCRYPTED,
    UNENCRYPTED,
    PASSWORD_UNAVAILABLE,
    CREDENTIALS_REQUIRE_PASSWORD,
}

internal fun ux89CloudBackupFile(config: CloudBackupConfig, usesDeviceBackups: Boolean?, includeSecrets: Boolean): Ux89CloudBackupFile =
    when {
        !config.isConfigured -> Ux89CloudBackupFile.NOT_CONFIGURED
        usesDeviceBackups == null -> Ux89CloudBackupFile.MODE_UNAVAILABLE
        usesDeviceBackups -> Ux89CloudBackupFile.DEVICE_ENCRYPTED
        config.backupPassword.isNotBlank() -> Ux89CloudBackupFile.ENCRYPTED
        config.backupPasswordSet -> Ux89CloudBackupFile.PASSWORD_UNAVAILABLE
        BackupService.requiresCloudBackupPassword(config, includeSecrets) ->
            Ux89CloudBackupFile.CREDENTIALS_REQUIRE_PASSWORD
        else -> Ux89CloudBackupFile.UNENCRYPTED
    }

internal fun CloudBackupConfig.ux89CloudTargetLabel(service: String): String {
    val endpoint = when (type) {
        "webdav" -> webdavUrl
        "s3" -> s3Endpoint
        else -> return service
    }
    // Only the parsed host and port are safe to display from a URL that may embed credentials.
    val url = endpoint.toHttpUrlOrNull() ?: return service
    val host = if (':' in url.host) "[${url.host}]" else url.host
    val authority = if (url.port == defaultPort(url.scheme)) host else "$host:${url.port}"
    val bucket = s3Bucket.takeIf { type == "s3" && cloudBucketLabel.matches(it) }
    return listOfNotNull(service, authority, bucket).joinToString(" · ")
}

internal fun ux89CloudDraftDirty(draft: CloudBackupConfig, saved: CloudBackupConfig, passwordEdited: Boolean): Boolean =
    (passwordEdited && draft.backupPassword.isEmpty() && saved.backupPasswordSet) ||
        draft.operationConfig().copy(backupPasswordSet = false) != saved.operationConfig().copy(backupPasswordSet = false)

internal fun CloudBackupConfig.ux89CloudDraftForSave(passwordEdited: Boolean): CloudBackupConfig = when {
    backupPassword.isNotEmpty() -> copy(backupPasswordSet = true)
    passwordEdited -> copy(backupPasswordSet = false)
    else -> this
}

internal fun ux89CloudSaveNeedsAutoConsent(
    saved: CloudBackupConfig,
    draftForSave: CloudBackupConfig,
    usesDeviceBackups: Boolean?,
): Boolean {
    val sameDestination = saved.destinationId() == draftForSave.destinationId()
    return saved.autoSync && draftForSave.isConfigured &&
        draftForSave.backupPassword.isBlank() && !draftForSave.backupPasswordSet &&
        (!sameDestination || usesDeviceBackups != true) &&
        (!sameDestination || !saved.isConfigured || saved.backupPassword.isNotBlank() || saved.backupPasswordSet)
}
