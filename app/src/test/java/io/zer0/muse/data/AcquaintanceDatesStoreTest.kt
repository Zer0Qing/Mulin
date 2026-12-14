package io.zer0.muse.data

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.time.LocalDate

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = SettingsRepositoryTestApplication::class)
class AcquaintanceDatesStoreTest {
    @Test
    fun datesCanBeReopenedResetAndRejectedIndependentlyByOwner() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val assistant = AcquaintanceOwner(AcquaintanceOwner.Kind.ASSISTANT, "classic-date-fixture")
        val group = AcquaintanceOwner(AcquaintanceOwner.Kind.GROUP, "classic-date-fixture")
        val today = LocalDate.of(2026, 12, 12)
        val first = today.minusDays(9)
        val second = today.minusDays(2)
        val store = AcquaintanceDatesStore(context.museSettingsDataStore)

        assertNull(store.observe(assistant).first())
        assertTrue(store.save(assistant, first, today))
        assertTrue(store.save(group, second, today))
        assertFalse(store.save(assistant, today.plusDays(1), today))

        val reopened = AcquaintanceDatesStore(context.museSettingsDataStore)
        assertEquals(first.toEpochDay(), reopened.observe(assistant).first())
        assertEquals(second.toEpochDay(), reopened.observe(group).first())
        assertTrue(reopened.save(assistant, null, today))
        assertNull(store.observe(assistant).first())
        assertEquals(second.toEpochDay(), store.observe(group).first())
    }
}
