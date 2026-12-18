package io.zer0.muse.ui.workspace

import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.ui.test.junit4.AndroidComposeTestRule
import androidx.test.ext.junit.rules.ActivityScenarioRule
import java.util.UUID
import java.util.concurrent.atomic.AtomicReference

/** Provide a genuine empty SAF document. A FileProvider URI is not a create-document result. */
internal fun AndroidComposeTestRule<ActivityScenarioRule<ComponentActivity>, ComponentActivity>.createExportDocument(): Uri {
    val result = AtomicReference<Uri?>()
    val id = "mulin-export-" + UUID.randomUUID()
    val launcher = runOnUiThread {
        activity.activityResultRegistry.register(id, ActivityResultContracts.StartActivityForResult()) { selection ->
            result.set(selection.data?.data)
        }
    }
    try {
        runOnUiThread {
            launcher.launch(
                Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
                    addCategory(Intent.CATEGORY_OPENABLE)
                    type = "text/plain"
                    putExtra(Intent.EXTRA_TITLE, "$id.txt")
                },
            )
        }
        saveInSystemPicker()
        waitUntil(20_000) { result.get() != null }
        return requireNotNull(result.get()).also { check(DocumentsContract.isDocumentUri(activity, it)) }
    } finally {
        runOnUiThread { launcher.unregister() }
    }
}
