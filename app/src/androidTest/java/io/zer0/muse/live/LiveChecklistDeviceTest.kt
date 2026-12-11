package io.zer0.muse.live

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.zer0.common.ProcessWriteGate
import io.zer0.muse.quicktask.QuickTaskAction
import io.zer0.muse.quicktask.QuickTaskDraft
import io.zer0.muse.quicktask.QuickTaskReceipt
import io.zer0.muse.quicktask.QuickTaskStore
import java.util.UUID
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class LiveChecklistDeviceTest {
    @Test
    fun concurrentApprovalsCreateOnePersistentReceipt() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val store = QuickTaskStore(context)
        val receipt = QuickTaskReceipt(
            id = liveId(UUID.randomUUID().toString(), "checklist", "call"),
            action = QuickTaskAction.CHECKLIST,
            source = "Muse Live",
            draft = QuickTaskDraft(title = "Packing", items = listOf("Water")),
            reminderMinutes = 0,
            savedRuleApplied = false,
        )
        try {
            val generation = ProcessWriteGate.generation
            List(16) { async { store.addApprovedLiveChecklist(receipt, generation) } }.awaitAll()
            assertEquals(listOf(receipt), QuickTaskStore(context).library.first().receipts.filter { it.id == receipt.id })
        } finally {
            store.remove(receipt.id)
        }
    }
}
