package io.zer0.muse.ui.common.chat

import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.view.View
import android.widget.Magnifier
import androidx.annotation.RequiresApi
import kotlin.math.roundToInt

/** 只创建平台镜窗。窗口跟随、选区和触摸手势仍由文本控件管理。 */
@RequiresApi(Build.VERSION_CODES.Q)
internal object TextLensFactory {
    @JvmStatic
    fun create(view: View): Magnifier {
        val density = view.resources.displayMetrics.density
        val height = (64 * density).roundToInt()
        val width = (100 * density).roundToInt()
        val radius = height / 2f
        val rim = GradientDrawable().apply {
            cornerRadius = radius
            setColor(Color.TRANSPARENT)
            setStroke((1.5f * density).roundToInt().coerceAtLeast(1), Color.argb(196, 255, 255, 255))
        }
        return Magnifier.Builder(view)
            .setSize(width, height)
            .setCornerRadius(radius)
            .setOverlay(rim)
            .setInitialZoom(1.55f)
            .setElevation(6 * density)
            .setDefaultSourceToMagnifierOffset(0, -(height / 2 + (28 * density).roundToInt()))
            .setClippingEnabled(true)
            .build()
    }
}
