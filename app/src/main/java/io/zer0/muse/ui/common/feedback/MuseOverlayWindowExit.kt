package io.zer0.muse.ui.common.feedback

import android.view.View
import android.view.WindowManager
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.window.DialogWindowProvider
import io.zer0.muse.R
import io.zer0.muse.ui.theme.MuseMotion

/** 让系统在移除窗口输入后淡出最后一帧，时长与局部关闭使用同一档。 */
@Composable
internal fun MuseOverlayWindowExit(animate: Boolean = true, sheet: Boolean = false) {
    val parent = LocalView.current.parent
    val windowStyle = when {
        !animate || MuseMotion.isReducedMotion() -> 0
        sheet -> R.style.MuseSheetWindowExit
        else -> R.style.MuseOverlayWindowExit
    }
    SideEffect {
        when (parent) {
            is DialogWindowProvider -> {
                val window = parent.window
                val secure = window.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE != 0
                val style = if (secure) 0 else windowStyle
                if (window.attributes.windowAnimations != style) window.setWindowAnimations(style)
            }
            is View -> {
                val params = parent.layoutParams as? WindowManager.LayoutParams
                if (parent.isAttachedToWindow && params != null) {
                    val secure = params.flags and WindowManager.LayoutParams.FLAG_SECURE != 0
                    val style = if (secure) 0 else windowStyle
                    if (params.windowAnimations != style) {
                        val manager = parent.context.getSystemService(WindowManager::class.java)
                        params.windowAnimations = style
                        manager?.updateViewLayout(parent, params)
                    }
                }
            }
            else -> Unit
        }
    }
}
