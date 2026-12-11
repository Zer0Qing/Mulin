package io.zer0.muse.data.routing

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class ModelCallHealthStoreTest {

    private val context: Context get() = ApplicationProvider.getApplicationContext()

    @Before
    fun setUp() {
        ModelCallHealthStore.resetForTests()
    }

    @After
    fun tearDown() {
        ModelCallHealthStore.resetForTests()
    }

    @Test
    fun `recorded result survives a process-style reload`() {
        ModelCallHealthStore.initialize(context)
        ModelCallHealthStore.recordSuccess(
            providerId = "p1",
            modelId = "m1",
            role = ModelCallRole.CHAT,
            at = 1_000L,
        )

        // 模拟进程重建：清内存后从同一 SharedPreferences 重新加载。
        ModelCallHealthStore.resetForTests()
        ModelCallHealthStore.initialize(context)

        val state = ModelCallHealthStore.stateFor("p1", "m1", ModelCallRole.CHAT, now = 1_000L)
        assertTrue(state is ModelCallState.Success)
        assertEquals(1_000L, (state as ModelCallState.Success).at)
    }

    @Test
    fun `a later success replaces the visible failure state`() {
        ModelCallHealthStore.initialize(context)
        ModelCallHealthStore.recordFailure(
            providerId = "p1",
            modelId = "m1",
            role = ModelCallRole.CHAT,
            errorKind = "AuthError",
            errorText = "401",
            at = 1_000L,
        )
        ModelCallHealthStore.recordSuccess("p1", "m1", ModelCallRole.CHAT, at = 2_000L)

        val state = ModelCallHealthStore.stateFor("p1", "m1", ModelCallRole.CHAT, now = 2_000L)
        assertTrue(state is ModelCallState.Success)
    }

    @Test
    fun `roles are isolated for the same provider and model`() {
        ModelCallHealthStore.initialize(context)
        ModelCallHealthStore.recordSuccess("p1", "m1", ModelCallRole.CHAT, at = 1_000L)
        ModelCallHealthStore.recordFailure(
            providerId = "p1",
            modelId = "m1",
            role = ModelCallRole.VISION,
            errorKind = "InvalidRequest",
            errorText = "image unsupported",
            at = 1_000L,
        )

        assertTrue(ModelCallHealthStore.stateFor("p1", "m1", ModelCallRole.CHAT, 1_000L) is ModelCallState.Success)
        assertTrue(ModelCallHealthStore.stateFor("p1", "m1", ModelCallRole.VISION, 1_000L) is ModelCallState.Failed)
        assertTrue(ModelCallHealthStore.stateFor("p1", "m1", ModelCallRole.UTILITY, 1_000L) is ModelCallState.NotChecked)
    }

    @Test
    fun `clearing a provider removes only its records`() {
        ModelCallHealthStore.initialize(context)
        ModelCallHealthStore.recordSuccess("p1", "m1", ModelCallRole.CHAT, at = 1_000L)
        ModelCallHealthStore.recordSuccess("p2", "m2", ModelCallRole.CHAT, at = 1_000L)

        ModelCallHealthStore.clearForProvider("p1")

        assertTrue(ModelCallHealthStore.stateFor("p1", "m1", ModelCallRole.CHAT, 1_000L) is ModelCallState.NotChecked)
        assertTrue(ModelCallHealthStore.stateFor("p2", "m2", ModelCallRole.CHAT, 1_000L) is ModelCallState.Success)
    }

    @Test
    fun `stale records fall back to not checked instead of failed`() {
        ModelCallHealthStore.initialize(context)
        ModelCallHealthStore.recordFailure(
            providerId = "p1",
            modelId = "m1",
            role = ModelCallRole.CHAT,
            errorKind = "Network",
            errorText = "timeout",
            at = 1_000L,
        )

        val state = ModelCallHealthStore.stateFor(
            "p1",
            "m1",
            ModelCallRole.CHAT,
            now = 1_000L + ModelCallHealthStore.MAX_AGE_MS + 1,
        )
        assertTrue(state is ModelCallState.NotChecked)
    }
}
