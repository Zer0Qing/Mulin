package io.zer0.muse.ui.common.form

import androidx.compose.foundation.border
import androidx.compose.foundation.focusable
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import io.zer0.muse.ui.theme.MuseBorderWidth
import io.zer0.muse.ui.theme.MuseShapes

@Composable
internal fun Modifier.voiceControlKeys(activate: () -> Boolean, cancel: () -> Boolean): Modifier {
    var held by remember { mutableStateOf<Key?>(null) }
    var focused by remember { mutableStateOf(false) }
    val focusRing = if (focused) Modifier.border(MuseBorderWidth.medium, MaterialTheme.colorScheme.primary, MuseShapes.medium) else Modifier
    return then(focusRing).onFocusChanged {
        if (focused && !it.isFocused) {
            held = null
            cancel()
        }
        focused = it.isFocused
    }.onPreviewKeyEvent { event ->
        when (event.key) {
            Key.Escape -> event.type == KeyEventType.KeyDown && cancel()
            Key.Enter, Key.NumPadEnter, Key.DirectionCenter, Key.Spacebar -> {
                // 一次按下再释放才激活，避免长按的重复事件把刚开始的录音直接发出。
                if (event.type == KeyEventType.KeyDown) held = event.key
                if (event.type == KeyEventType.KeyUp && held == event.key) {
                    held = null
                    activate()
                }
                true
            }
            else -> false
        }
    }.focusable()
}
