package io.zer0.muse.ui.speech

import io.zer0.muse.asr.ASRStatus
import io.zer0.muse.asr.StreamingAsrCoordinator
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class SystemSpeechCaptureTest {
    @Test
    fun earlyFinalIsPrivateUntilStopAndDeliveredExactlyOnce() = runTest {
        val fixture = Fixture(backgroundScope)
        assertTrue(fixture.begin())
        val device = fixture.devices.single()
        device.level(0.4f)
        assertEquals(listOf(0.4f), fixture.capture.state.value.amplitudes)
        device.result("  a complete sentence  ")
        device.error(5)
        device.result("duplicate")
        assertEquals(listOf(false), device.closed)
        assertTrue(fixture.sent.isEmpty())
        assertEquals("", fixture.capture.state.value.transcript)
        assertEquals(ASRStatus.Listening, fixture.capture.state.value.status)
        assertFalse(fixture.begin())

        fixture.capture.stopListening()
        fixture.capture.stopListening()
        assertEquals(0, device.stops)
        assertEquals(listOf("a complete sentence"), fixture.sent)
        assertEquals(ASRStatus.Idle, fixture.capture.state.value.status)
    }

    @Test
    fun stopWaitsForOneFinalAndCannotOpenAnotherMicrophone() = runTest {
        val fixture = Fixture(backgroundScope)
        assertTrue(fixture.begin())
        val device = fixture.devices.single()
        fixture.capture.stopListening()
        fixture.capture.stopListening()
        assertEquals(1, device.stops)
        assertEquals(ASRStatus.Stopping, fixture.capture.state.value.status)
        assertFalse(fixture.begin())
        assertTrue(fixture.sent.isEmpty())
        device.result("result")
        device.result("twice")
        assertEquals(listOf("result"), fixture.sent)
        assertEquals(listOf(false), device.closed)
    }

    @Test
    fun cancellationDropsCachedAndLateResultsEvenAfterAnotherStart() = runTest {
        val fixture = Fixture(backgroundScope)
        assertTrue(fixture.begin())
        fixture.devices.single().result("cached")
        fixture.capture.cancelListening()
        fixture.capture.stopListening()
        assertTrue(fixture.begin())
        val old = fixture.devices.last()
        fixture.capture.stopListening()
        fixture.capture.cancelListening()
        assertEquals(listOf(true), old.closed)
        assertTrue(fixture.begin())
        old.error(5)
        old.result("late")
        assertTrue(fixture.sent.isEmpty())
        assertEquals(ASRStatus.Listening, fixture.capture.state.value.status)
        fixture.capture.stopListening()
        fixture.devices.last().result("fresh")
        assertEquals(listOf("fresh"), fixture.sent)
    }

    @Test
    fun permissionFocusAndRecipientAreCheckedBeforeOpeningAndBeforeDelivery() = runTest {
        val fixture = Fixture(backgroundScope)
        fixture.allowed = false
        assertFalse(fixture.begin())
        fixture.allowed = true
        fixture.current = false
        assertFalse(fixture.begin())
        assertTrue(fixture.devices.isEmpty())

        fixture.current = true
        assertTrue(fixture.begin())
        fixture.current = false
        fixture.devices.single().result("no longer current")
        fixture.current = true
        fixture.capture.stopListening()
        assertTrue(fixture.sent.isEmpty())

        assertTrue(fixture.begin())
        fixture.devices.last().result("cached")
        fixture.allowed = false
        fixture.capture.stopListening()
        fixture.allowed = true
        assertTrue(fixture.begin())
        fixture.capture.stopListening()
        fixture.current = false
        fixture.devices.last().result("new conversation")
        fixture.current = true
        assertTrue(fixture.begin())
        fixture.capture.stopListening()
        fixture.allowed = false
        fixture.devices.last().result("background")
        assertTrue(fixture.sent.isEmpty())
        assertFalse(fixture.capture.state.value.isRecording)
    }

    @Test
    fun silenceFailureAndMissedFinalNeverReuseAnOlderTranscript() = runTest {
        val fixture = Fixture(backgroundScope)
        assertTrue(fixture.begin())
        fixture.devices.single().result(" ")
        assertEquals(ASRStatus.Error, fixture.capture.state.value.status)
        assertTrue(fixture.begin())
        fixture.devices.last().error(7)
        fixture.devices.last().result("stale")
        assertEquals("error 7", fixture.capture.state.value.errorMessage)
        assertTrue(fixture.begin())
        fixture.capture.stopListening()
        advanceTimeBy(StreamingAsrCoordinator.DRAFT_SETTLE_WAIT_MS)
        runCurrent()
        assertEquals(ASRStatus.Error, fixture.capture.state.value.status)
        assertEquals(listOf(true), fixture.devices.last().closed)
        fixture.devices.last().result("timeout")
        assertTrue(fixture.sent.isEmpty())
    }

    @Test
    fun cancelledExternalLaunchMustDrainBeforeNewRequestCanReceiveResults() {
        val received = mutableListOf<String>()
        val activity = SystemSpeechActivity({ true }, { true }, "missing")
        assertTrue(activity.startListening { received.add(it) })
        activity.cancelListening()
        assertFalse(activity.startListening { received.add(it) })
        activity.returned("old activity", cancelled = false)
        assertTrue(activity.startListening { received.add(it) })
        activity.returned("discard", cancelled = true)
        assertTrue(activity.startListening { received.add(it) })
        activity.returned(null, cancelled = false)
        assertEquals("missing", activity.state.value.errorMessage)
        assertTrue(activity.startListening { received.add(it) })
        activity.returned("confirmed", cancelled = false)
        activity.returned("duplicate", cancelled = false)
        assertEquals(listOf("confirmed"), received)
    }

    private class Fixture(scope: CoroutineScope) {
        val sent = mutableListOf<String>()
        val devices = mutableListOf<Device>()
        var allowed = true
        var current = true
        val capture = SystemSpeechCapture(scope, { Device().also { devices.add(it) } }, { allowed }) { "error $it" }
        fun begin() = capture.start({ current }) { sent.add(it) }
    }

    private class Device : SystemSpeechDevice {
        lateinit var result: (String?) -> Unit
        lateinit var error: (Int) -> Unit
        lateinit var level: (Float) -> Unit
        var stops = 0
        val closed = mutableListOf<Boolean>()

        override fun start(onFinal: (String?) -> Unit, onError: (Int) -> Unit, onLevel: (Float) -> Unit) {
            result = onFinal
            error = onError
            level = onLevel
        }

        override fun stop() {
            stops++
        }

        override fun close(cancel: Boolean) {
            closed.add(cancel)
            if (cancel) error(5)
        }
    }
}
