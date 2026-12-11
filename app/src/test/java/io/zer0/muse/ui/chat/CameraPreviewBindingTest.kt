package io.zer0.muse.ui.chat

import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.UseCase
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CameraPreviewBindingTest {
    @Test
    fun obsoletePanelCannotBindAfterReopeningAndClosesOnlyItsOwnPreview() {
        val provider = mockk<ProcessCameraProvider>(relaxed = true)
        val owner = mockk<LifecycleOwner>()
        val lifecycle = mockk<Lifecycle>()
        every { owner.lifecycle } returns lifecycle
        every { lifecycle.currentState } returns Lifecycle.State.RESUMED
        val selector = mockk<CameraSelector>()
        val stale = mockk<UseCase>()
        val current = mockk<UseCase>()
        every { provider.bindToLifecycle(owner, selector, current) } returns mockk<Camera>()

        val closedPanel = CameraPreviewBinding()
        closedPanel.close()
        val currentPanel = CameraPreviewBinding()
        assertFalse(closedPanel.bind(provider, owner, selector, stale))
        assertTrue(currentPanel.bind(provider, owner, selector, current))
        currentPanel.close()

        verify(exactly = 0) { provider.bindToLifecycle(owner, selector, stale) }
        verify(exactly = 1) { provider.unbind(current) }
        verify(exactly = 0) { provider.unbindAll() }
    }
}
