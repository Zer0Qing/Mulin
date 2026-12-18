package io.zer0.muse.data.assistant

import android.net.Uri
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/**
 * v2.x: 外部角色包导入桥。
 *
 * 从 VIEW Intent 收到的 .muse-assistant URI(应用外点开角色包文件)经此传递到
 * 助手页,由导入预览对话框消费后清空。
 *
 * 单进程单 Activity 架构下用 [StateFlow]:无论"收到时不在助手页"还是
 * "已在助手页再收到"两种时序,助手页的收集端都能消费到。
 */
object AssistantCardImportBridge {

    class Request(val uri: Uri)
    private val requests = MutableStateFlow<List<Request>>(emptyList())
    val pending = requests.asStateFlow()

    fun offer(uri: Uri) {
        requests.update { it + Request(uri) }
    }

    fun consume(request: Request): Boolean {
        while (true) {
            val current = requests.value
            if (current.firstOrNull() !== request) return false
            if (requests.compareAndSet(current, current.drop(1))) return true
        }
    }
}
