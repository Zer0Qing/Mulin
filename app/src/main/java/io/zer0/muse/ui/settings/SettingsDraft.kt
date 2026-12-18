package io.zer0.muse.ui.settings

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.res.stringResource
import io.zer0.muse.R
import io.zer0.muse.ui.common.feedback.MuseToast
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

// 新输入作废旧延时，页面退出导致的取消则立即写入最后一次有效编辑。
internal class SettingsDraft<T : Any>(
    private val scope: CoroutineScope,
    private val debounceMillis: Long,
    private val source: () -> T,
    private val onFailure: () -> Unit,
    private val save: suspend (T) -> Unit,
) {
    private val writes = Mutex()
    private var pending by mutableStateOf<T?>(null)
    private var revision = 0L
    private var job: Job? = null

    var value: T
        get() = pending ?: source()
        set(next) {
            val edit = ++revision
            pending = next
            job?.cancel()
            job = scope.launch(start = CoroutineStart.UNDISPATCHED) {
                try {
                    delay(debounceMillis)
                } finally {
                    if (edit == revision) {
                        withContext(NonCancellable) {
                            writes.withLock {
                                if (edit != revision) return@withLock
                                try {
                                    save(next)
                                } catch (e: CancellationException) {
                                    throw e
                                } catch (e: Exception) {
                                    onFailure()
                                } finally {
                                    if (edit == revision) pending = null
                                }
                            }
                        }
                    }
                }
            }
        }
}

@Composable
internal fun <T : Any> rememberSettingsDraft(source: T, delayMillis: Long, save: suspend (T) -> Unit): SettingsDraft<T> {
    val scope = rememberCoroutineScope()
    val current by rememberUpdatedState(source)
    val commit by rememberUpdatedState(save)
    val failed = stringResource(R.string.settings_fix_save_failed)
    return remember(scope, delayMillis) {
        SettingsDraft(scope, delayMillis, { current }, { MuseToast.show(failed) }) { commit(it) }
    }
}

@Composable
internal fun rememberSettingWrite(): (suspend () -> Unit) -> Unit {
    val scope = rememberCoroutineScope()
    val failed = stringResource(R.string.settings_fix_save_failed)
    return { save ->
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            withContext(NonCancellable) {
                try {
                    save()
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    MuseToast.show(failed)
                }
            }
        }
    }
}
