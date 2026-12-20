package io.zer0.muse.ui.settings

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import io.zer0.common.Logger
import io.zer0.muse.R
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/** 每行独占一次写入。选中态来自仓库的观察值，提交后另读一次核对。 */
internal class VerifiedSettingWrite(private val scope: CoroutineScope) {
    var pending by mutableStateOf(false)
        private set
    var message by mutableStateOf<Int?>(null)
        private set

    private var unconfirmed: Boolean? = null

    fun submit(target: Boolean, write: suspend () -> Unit = {}, read: suspend () -> Boolean) {
        if (pending) return
        pending = true
        val expected = unconfirmed ?: target
        message = if (unconfirmed == null) R.string.groupchat_saving else R.string.account_loading
        scope.launch {
            try {
                if (unconfirmed == null) {
                    write()
                    unconfirmed = target
                }
                val observed = read()
                unconfirmed = null
                message = if (observed == expected) null else R.string.settings_fix_save_failed
            } catch (cancelled: CancellationException) {
                message = null
                throw cancelled
            } catch (failure: Exception) {
                Logger.w("Settings", "Preference update failed: " + failure.javaClass.simpleName)
                message = if (unconfirmed != null) R.string.motion_setting_unknown else R.string.settings_fix_save_failed
            } finally {
                pending = false
            }
        }
    }
}

@Composable
internal fun rememberVerifiedSettingWrite(): VerifiedSettingWrite {
    val scope = rememberCoroutineScope()
    return remember(scope) { VerifiedSettingWrite(scope) }
}

internal fun Modifier.settingFailure(message: Int?): Modifier =
    if (message == R.string.settings_fix_save_failed || message == R.string.motion_setting_unknown) {
        semantics { liveRegion = LiveRegionMode.Polite }
    } else {
        this
    }
