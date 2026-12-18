package io.zer0.muse.ui.media

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import io.zer0.muse.R
import io.zer0.muse.ui.common.feedback.MuseToast
import io.zer0.muse.util.launchSafely

@Composable
internal fun rememberPublicMediaWrite(): (() -> Unit) -> Unit {
    val context = LocalContext.current
    val resources = LocalResources.current
    val pending = remember { mutableStateOf<(() -> Unit)?>(null) }
    val permission = Manifest.permission.WRITE_EXTERNAL_STORAGE
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        val action = pending.value
        pending.value = null
        when {
            !granted -> MuseToast.show(resources.getString(R.string.media_storage_permission))
            action == null -> MuseToast.show(resources.getString(R.string.media_save_again))
            else -> action()
        }
    }
    return { action ->
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q || context.checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED) {
            action()
        } else if (pending.value == null) {
            pending.value = action
            if (!launcher.launchSafely(permission, context)) pending.value = null
        }
    }
}
