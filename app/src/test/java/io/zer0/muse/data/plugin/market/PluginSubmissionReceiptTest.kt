package io.zer0.muse.data.plugin.market

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test

class PluginSubmissionReceiptTest {
    private val receipt = PluginSubmissionReceipt("demo", "1", "Demo", "a".repeat(64), "b".repeat(64))
    private val issue = SubmissionIssue(21, "[Plugin] Demo", "open", "- package_sha256: ${receipt.packageSha256}\n")

    @Test
    fun receiptStatusOnlyAppliesToTheVerifiedLink() {
        val verified = receipt.copy(issueNumber = 21)
        val url = requireNotNull(verified.issueUrl)
        assertEquals(true, verified.matchesInput("$url/"))
        assertEquals(false, verified.matchesInput(url + "1"))
        assertEquals(false, verified.matchesInput(""))
        assertEquals(false, receipt.matchesInput(""))
    }

    @Test
    fun linkMustBelongToTheOfficialRepository() {
        assertEquals(21, PluginSubmissionReceipts.issueNumber("https://github.com/Zer0Qing/Mulin/issues/21"))
        assertEquals(21, PluginSubmissionReceipts.issueNumber("https://github.com/Zer0Qing/Muse/issues/21"))
        assertNull(PluginSubmissionReceipts.issueNumber("https://github.com/another/Muse/issues/21"))
        assertNull(PluginSubmissionReceipts.issueNumber("https://github.com/Zer0Qing/Muse/issues/21?redirect=1"))
    }

    @Test
    fun keepsPackageRevisionsAndReviewDecisionsDistinct() {
        assertEquals(PluginSubmissionState.SENT, issue.statusFor(receipt, 21, null))
        assertEquals(PluginSubmissionState.CLOSED, issue.copy(state = "closed").statusFor(receipt, 21, null))
        val decisions = mapOf(
            "plugin:changes-requested" to PluginSubmissionState.CHANGES_REQUESTED,
            "plugin:withdrawn" to PluginSubmissionState.WITHDRAWN,
            "plugin:accepted" to PluginSubmissionState.ACCEPTED,
            "plugin:rejected" to PluginSubmissionState.REJECTED,
        )
        decisions.forEach { (label, status) ->
            assertEquals(status, issue.copy(labels = listOf(SubmissionIssue.Label(label))).statusFor(receipt, 21, null))
        }
        assertThrows(IllegalArgumentException::class.java) {
            issue.statusFor(receipt.copy(packageSha256 = "f".repeat(64)), 21, null)
        }
    }
}
