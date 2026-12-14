package io.zer0.muse.ui.chat

import android.graphics.Bitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.captureToImage
import androidx.core.graphics.ColorUtils
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertTrue
import kotlin.math.abs

internal data class ChatColorPixels(private val counts: Map<Int, Int>) {
    private val dominant = counts.maxBy { it.value }.key

    fun assertDominantNear(label: String, expected: Int) {
        assertTrue("$label background was ${dominant.toUInt().toString(16)}", pixelDistance(dominant, expected) <= 6)
    }

    fun assertContainsInk(label: String, expected: Int) {
        val matches = counts.entries.sumOf { (color, count) -> if (pixelDistance(color, expected) <= 12) count else 0 }
        assertTrue("$label has $matches pixels near ${expected.toUInt().toString(16)}", matches >= 3)
    }

    fun assertContrast(label: String, minimum: Double) {
        val darkestOrLightestStroke = counts.entries.asSequence()
            .filter { it.value >= 3 }
            .maxOf { (color, _) -> ColorUtils.calculateContrast(color, dominant) }
        assertTrue("$label rendered contrast was $darkestOrLightestStroke, expected at least $minimum", darkestOrLightestStroke >= minimum)
    }
}

internal fun chatColorPixels(node: SemanticsNodeInteraction): ChatColorPixels {
    val pixels = node.captureToImage().toPixelMap()
    val counts = mutableMapOf<Int, Int>()
    for (y in 0 until pixels.height) {
        for (x in 0 until pixels.width) {
            val color = pixels[x, y].toArgb()
            if (android.graphics.Color.alpha(color) == 255) counts[color] = counts.getOrDefault(color, 0) + 1
        }
    }
    check(counts.isNotEmpty()) { "There were no opaque pixels in the rendered message node" }
    return ChatColorPixels(counts)
}

private fun pixelDistance(first: Int, second: Int): Int = maxOf(
    abs(android.graphics.Color.red(first) - android.graphics.Color.red(second)),
    abs(android.graphics.Color.green(first) - android.graphics.Color.green(second)),
    abs(android.graphics.Color.blue(first) - android.graphics.Color.blue(second)),
)

internal fun exportChatTextColorCapture(name: String, node: SemanticsNodeInteraction) {
    if (InstrumentationRegistry.getArguments().getString("chatTextColorScreenshots") != "true") return
    val bitmap = node.captureToImage().asAndroidBitmap()
    try {
        val file = InstrumentationRegistry.getInstrumentation().targetContext.cacheDir.resolve("chat-text-color-$name.png")
        file.outputStream().use { check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }
    } finally {
        bitmap.recycle()
    }
}
