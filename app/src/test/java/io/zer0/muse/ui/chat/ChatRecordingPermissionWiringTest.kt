package io.zer0.muse.ui.chat

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class ChatRecordingPermissionWiringTest {
    @Test
    fun requestingTheMicrophoneReportsPermissionOnlyAfterTheSystemResult() {
        val path = "src/main/java/io/zer0/muse/ui/chat"
        val root = listOf(File(path), File("app/$path")).first { it.isDirectory }
        val screen = root.resolve("ChatScreen.kt").readText()
        assertTrue(screen.contains("val composerVoice = key(effectiveSessionId, isAgentMode)"))
        assertTrue(screen.contains("rememberComposerVoiceInput("))
        assertTrue(screen.contains("onStartRecording = composerVoice.start"))

        val source = root.resolve("ComposerVoiceInput.kt").readText()
        val response = source.substringAfter(
            "rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->",
            missingDelimiterValue = "",
        ).substringBefore("val speech =")
        val request = source.substringAfter(
            "if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED)",
            missingDelimiterValue = "",
        ).substringBefore("systemRequest++")

        assertTrue(response.contains("MuseToast.show("))
        assertTrue(response.contains("if (granted) R.string.chat_mic_permission_granted else R.string.chat_err_mic_permission"))
        assertTrue(request.contains("micPermission.launchSafely("))
        assertTrue(request.contains("Manifest.permission.RECORD_AUDIO"))
        assertTrue(request.contains("return@start false"))
        assertFalse(request.contains("MuseToast.show"))
        assertFalse(request.contains("R.string.chat_mic_permission_granted"))
        assertFalse(request.contains("audio.start("))
    }
}
