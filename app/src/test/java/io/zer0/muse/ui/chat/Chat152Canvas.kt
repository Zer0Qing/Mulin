package io.zer0.muse.ui.chat

import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.junit4.AndroidComposeTestRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.test.ext.junit.rules.ActivityScenarioRule
import kotlin.math.ceil
import kotlin.math.floor

internal fun AndroidComposeTestRule<ActivityScenarioRule<ComponentActivity>, ComponentActivity>.drawChat152Frame(
    tag: String? = null,
): Bitmap {
    val bounds = tag?.let { onNodeWithTag(it, useUnmergedTree = true).fetchSemanticsNode().boundsInWindow }
    return runOnIdle {
        val view = activity.window.decorView
        val left = bounds?.left?.let { floor(it).toInt() } ?: 0
        val top = bounds?.top?.let { floor(it).toInt() } ?: 0
        val right = bounds?.right?.let { ceil(it).toInt() } ?: view.width
        val bottom = bounds?.bottom?.let { ceil(it).toInt() } ?: view.height
        Bitmap.createBitmap(right - left, bottom - top, Bitmap.Config.ARGB_8888).also {
            val canvas = Canvas(it)
            canvas.translate(-left.toFloat(), -top.toFloat())
            view.draw(canvas)
        }
    }
}
