package io.zer0.muse.ui.qrcode

import com.google.zxing.WriterException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class QrShareStateTest {
    @Test
    fun blankInputAndRejectedPayloadHaveAnExplicitFailureState() {
        assertEquals(QrShareState.Failed, generateQrShareState(" ") { error("Blank input reached the encoder") })
        val largePayload = "x".repeat(8000)
        assertThrows(WriterException::class.java) {
            QrCodeGenerator.encodeQrMatrix(largePayload, QrCodeGenerator.DEFAULT_QR_SIZE)
        }
        assertEquals(QrShareState.Failed, generateQrShareState(largePayload) { null })
    }
}
