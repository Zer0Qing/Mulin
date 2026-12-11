package io.zer0.muse.ui.chat

import java.io.File
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ChatRecordingPermissionWiringTest {
    @Test
    fun requestingTheMicrophoneReportsPermissionOnlyAfterTheSystemResult() {
        val path = "src/main/java/io/zer0/muse/ui/chat/ChatScreen.kt"
        val source = listOf(File(path), File("app/$path")).first(File::isFile).readText()
        val response = source.substringAfter("val micPermissionLauncher =")
            .substringBefore("val ", missingDelimiterValue = "")
        val request = source.substringAfter("micPermissionLauncher.launchSafely(", missingDelimiterValue = "")
            .substringBefore("// SYSTEM 路径")

        assertTrue(response.contains("R.string.chat_mic_permission_granted"))
        assertTrue(response.contains("R.string.chat_err_mic_permission"))
        assertTrue(request.contains("Manifest.permission.RECORD_AUDIO"))
        assertFalse(request.contains("MuseToast.show"))
    }
}
