package io.zer0.muse.qa91

import android.graphics.Bitmap
import androidx.test.platform.app.InstrumentationRegistry

internal fun captureQa91(name: String) {
    if (InstrumentationRegistry.getArguments().getString("qa91Screenshots") != "yes") return
    val instrumentation = InstrumentationRegistry.getInstrumentation()
    val directory = instrumentation.targetContext.cacheDir.resolve("qa91")
    check(directory.mkdirs() || directory.isDirectory)
    val bitmap = checkNotNull(instrumentation.uiAutomation.takeScreenshot())
    try {
        directory.resolve("$name.png").outputStream().use { output ->
            check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, output))
        }
    } finally {
        bitmap.recycle()
    }
}
