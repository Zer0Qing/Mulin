package io.zer0.muse.runtime

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/**
 * 运行环境安装状态的进程内单一事实源。
 *
 * 前台服务负责真正下载，UI 只读这里的状态；两者不共享同一个 RuntimeManager 实例，
 * 但共享这一组 Flow，所以卡片不会出现「服务在装、界面显示未安装」。
 * 磁盘上的最终事实仍以 [RuntimeStore] 的 current.json 为准。
 */
object RuntimeInstallStatus {

    private val _serviceActive = MutableStateFlow(false)

    /** Includes a foreground-service request that has been accepted but has not reported progress yet. */
    val serviceActive: StateFlow<Boolean> = _serviceActive.asStateFlow()

    private val _progress = MutableStateFlow<RuntimeInstaller.Progress?>(null)

    /** The latest installer stage. A pending service request may precede the first stage. */
    val progress: StateFlow<RuntimeInstaller.Progress?> = _progress.asStateFlow()

    private val _state = MutableStateFlow<RuntimeState>(RuntimeState.NotInstalled)

    /** 最近一次刷新得到的安装状态。 */
    val state: StateFlow<RuntimeState> = _state.asStateFlow()

    private val completed = MutableStateFlow<String?>(null)
    internal val completedRequest = completed.asStateFlow()

    internal fun markCompleted(requestId: String?) {
        completed.value = requestId
    }

    private val _lastError = MutableStateFlow<String?>(null)

    /** 最近一次安装失败原因；新一次安装开始时清空。 */
    val lastError: StateFlow<String?> = _lastError.asStateFlow()

    private val _revision = MutableStateFlow("")

    /** 当前（或本次要安装的）包版本；安装卡落库时要记下它。 */
    val revision: StateFlow<String> = _revision.asStateFlow()

    fun refresh(context: Context) {
        val current = RuntimeStore(context).state(RuntimeId.UBUNTU_NODE)
        _state.value = current
        // 已就绪时以磁盘指针为准：指针才是"这台机器现在装的是哪一版"的真源。
        if (!_serviceActive.value || current is RuntimeState.Ready) {
            _revision.value = (current as? RuntimeState.Ready)?.revision.orEmpty()
        }
    }

    fun setRevision(revision: String) {
        if (revision.isNotBlank()) _revision.value = revision
    }

    fun updateProgress(progress: RuntimeInstaller.Progress?) {
        _progress.update { previous ->
            if (progress == null && _serviceActive.value && previous == RuntimeInstaller.Progress.Done) previous else progress
        }
    }

    fun begin() {
        _lastError.value = null
    }

    internal fun tryBeginService(): Boolean {
        if (!_serviceActive.compareAndSet(false, true)) return false
        completed.value = null
        begin()
        return true
    }

    internal fun endService() {
        _serviceActive.value = false
        _progress.compareAndSet(RuntimeInstaller.Progress.Done, null)
    }

    fun fail(message: String?) {
        _lastError.value = message
    }
}
