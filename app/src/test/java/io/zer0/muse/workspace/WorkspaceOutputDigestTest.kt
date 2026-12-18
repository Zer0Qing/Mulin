package io.zer0.muse.workspace

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.security.MessageDigest

class WorkspaceOutputDigestTest {
    @Test
    fun completedCallbackDoesNotVerifyTruncatedReplacedOrAppendedOutput() {
        val expected = "finished".encodeToByteArray()
        val digest = MessageDigest.getInstance("SHA-256").digest(expected)
        assertTrue(matchesWorkspaceOutput(expected.inputStream(), expected.size.toLong(), digest))
        for (observed in listOf("finish", "anything", "finished?")) {
            assertFalse(matchesWorkspaceOutput(observed.byteInputStream(), expected.size.toLong(), digest))
        }
    }

    @Test
    fun browserInitiationAndUserCancellationRemainUnverified() {
        val requested = FileOutputReceiptResolver.resolve(
            "id", "notes.txt", FileOutputProviderEvent.DownloadInitiated(1, "browser"),
        )
        val cancelled = FileOutputReceiptResolver.resolve(
            "id", "notes.txt", FileOutputProviderEvent.ProviderCancelled(),
        )
        assertTrue(requested is FileOutputReceipt.DownloadStarted)
        assertTrue(cancelled is FileOutputReceipt.PendingSave)
        assertFalse(requested.isVerifiedSaved)
        assertFalse(cancelled.isVerifiedSaved)
    }
}
