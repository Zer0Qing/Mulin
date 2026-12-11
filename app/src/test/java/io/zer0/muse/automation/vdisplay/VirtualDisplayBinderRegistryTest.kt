package io.zer0.muse.automation.vdisplay

import android.os.IBinder
import io.mockk.every
import io.mockk.mockk
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class VirtualDisplayBinderRegistryTest {

    @After
    fun tearDown() {
        VirtualDisplayBinderRegistry.clearHandoffToken()
    }

    @Test
    fun `binder handoff rejects missing or stale token`() {
        val binder = mockk<IBinder> { every { isBinderAlive } returns true }
        VirtualDisplayBinderRegistry.setExpectedHandoffToken("current")

        assertFalse(VirtualDisplayBinderRegistry.accept(binder, null))
        assertFalse(VirtualDisplayBinderRegistry.accept(binder, "stale"))
        assertTrue(VirtualDisplayBinderRegistry.accept(binder, "current"))
    }

    @Test
    fun expiredLaunchCannotReplaceAnAcceptedNewGeneration() {
        val binder = mockk<IBinder> { every { isBinderAlive } returns true }
        VirtualDisplayBinderRegistry.setExpectedHandoffToken("old")
        VirtualDisplayBinderRegistry.setExpectedHandoffToken("new")
        VirtualDisplayBinderRegistry.cancel("old")
        assertFalse(VirtualDisplayBinderRegistry.accept(binder, "old"))
        assertTrue(VirtualDisplayBinderRegistry.accept(binder, "new"))
    }

}
