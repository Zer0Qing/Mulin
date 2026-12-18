package io.zer0.muse.miniphone.ui

import android.widget.Toast
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import io.zer0.muse.miniphone.R
import kotlinx.coroutines.CoroutineScope

/** 同一表单从点击到写入结束只接收一次提交，离页取消由页面作用域处理。 */
internal class MiniWrite(private val scope: CoroutineScope, private val notifyFailure: () -> Unit) {
    var busy by mutableStateOf(false)
        private set

    operator fun invoke(block: suspend () -> Unit) {
        if (busy) return
        busy = true
        scope.launchGuarded("MiniWrite", "提交", onError = { notifyFailure() }) {
            try {
                block()
            } finally {
                busy = false
            }
        }
    }
}

@Composable
internal fun rememberMiniWrite(error: Int = R.string.mp_write_failed): MiniWrite {
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    return remember(scope, context, error) {
        MiniWrite(scope) { Toast.makeText(context, error, Toast.LENGTH_SHORT).show() }
    }
}
