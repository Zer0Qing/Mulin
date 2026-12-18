package io.zer0.muse.ui.settings

import android.content.res.Resources
import io.zer0.muse.R
import io.zer0.muse.backup.BackupImportSummary

internal fun scopedBackupReceipt(resources: Resources, summary: BackupImportSummary?): String =
    resources.getString(
        R.string.ui107_backup_scoped_receipt,
        summary?.sessions ?: 0,
        summary?.messages ?: 0,
        summary?.quickNotes ?: 0,
        summary?.knowledgeDocs ?: 0,
        summary?.assistants ?: 0,
        summary?.scopedMemories ?: 0,
        summary?.settingsKeys ?: 0,
    )
