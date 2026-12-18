package io.zer0.muse.computenode

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Base64

/** H81 新设备配对：名称、短校验码、申请时间与可访问内容；短码只是本机核对提示。 */
class NodePairingIdentityTest {

    private val token = "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef"
    private val fp = "sha256:" + "ab".repeat(32)

    private fun rawJson(name: String = "My Laptop", at: Long = 1_700_000_000_000L, rid: String = "req-1"): String =
        """{"v":1,"host":"pc.example.test","port":18765,"token":"$token","fp":"$fp","name":"$name","at":$at,"rid":"$rid"}"""

    private fun payload(name: String = "My Laptop", at: Long = 1_700_000_000_000L, rid: String = "req-1"): NodePairingPayload =
        (NodePairingPayload.parse(Base64.getUrlEncoder().withoutPadding().encodeToString(rawJson(name, at, rid).toByteArray())) as NodePairingResult.Success).payload

    @Test
    fun payloadExposesNameShortCodeRequestTimeAndAccessibleScopeWithoutClaimingVerified() {
        val review = payload().identityReview()

        assertEquals("My Laptop", review.name)
        assertEquals("req-1", review.requestId)
        assertEquals(1_700_000_000_000L, review.requestedAt)
        assertTrue(review.shortCode.matches(Regex("[0-9A-F]{3}-[0-9A-F]{3}")))
        assertTrue(review.accessibleScope.isNotBlank())
        assertFalse("配对串在本机算出的短码不能当成电脑已核实身份", review.verifiedOnDevice)
    }

    @Test
    fun shortCodeChangesWhenFingerprintChanges() {
        val base = payload().shortVerificationCode()
        val otherFp = (NodePairingPayload.parse(
            """{"v":1,"host":"pc.example.test","port":18765,"token":"$token","fp":"SHA256:${"cd".repeat(32)}","name":"My Laptop"}""",
        ) as NodePairingResult.Success).payload.shortVerificationCode()
        assertNotEquals(base, otherFp)
    }

    @Test
    fun shortCodeMatchesComputerSideVectorAndChangesWithIdentity() {
        // 与 compute-node/test/pairing-code.test.mjs 共用的合成向量，电脑端 --pairing-code 输出同一短码。
        val base = payload().shortVerificationCode()
        assertEquals("291-EAB", base)

        val certFp = "8e9df191c469b7622e880d2e59371807709189fa2169c43ef0fec8652a5c0b5d"
        val certPayload = NodePairingPayload.parse(
            """{"v":1,"host":"pc.example.test","port":18765,"token":"$token","fp":"SHA256:$certFp","name":"My Laptop"}""",
        ) as NodePairingResult.Success
        assertEquals("983-0C6", certPayload.payload.shortVerificationCode())

        val otherToken = NodePairingPayload.parse(
            """{"v":1,"host":"pc.example.test","port":18765,"token":"${"f".repeat(64)}","fp":"$fp","name":"My Laptop"}""",
        ) as NodePairingResult.Success
        assertNotEquals(base, otherToken.payload.shortVerificationCode())
    }

    @Test
    fun legacyPayloadWithoutRequestFieldsStillParsesAndIsUnverified() {
        val legacy = NodePairingPayload.parse(
            """{"v":1,"host":"pc.example.test","port":18765,"token":"$token","fp":"$fp","name":"Old PC"}""",
        ) as NodePairingResult.Success
        assertEquals(0L, legacy.payload.requestedAt)
        assertEquals("", legacy.payload.requestId)
        assertFalse(legacy.payload.identityReview().verifiedOnDevice)
    }

    @Test
    fun sameNameChangedDeviceNeedsNewComparisonAndIsNeverAutoVerified() {
        val first = payload(rid = "req-old", name = "My Laptop")

        // 同名但不同 Token：短码不同，手机单方不会标记为已核实。
        val changed = NodePairingPayload.parse(
            """{"v":1,"host":"pc.example.test","port":18765,"token":"${token.reversed()}","fp":"$fp","name":"My Laptop","rid":"req-new"}""",
        ) as NodePairingResult.Success
        assertNotEquals(first.identityReview().shortCode, changed.payload.identityReview().shortCode)
        assertNotEquals(first.identityReview().requestId, changed.payload.identityReview().requestId)
        assertFalse(changed.payload.identityReview().verifiedOnDevice)
    }
}
