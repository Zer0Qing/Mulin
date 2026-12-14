package io.zer0.muse.ui.chat

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class OrderedVisualAttachmentImportsTest {
    @Test
    fun `faster batches wait for the first batch and reselected images append at the end`() = runTest {
        val imports = OrderedVisualAttachmentImports()
        val firstDecode = CompletableDeferred<Unit>()
        val images = mutableListOf<Int>()
        val first = imports.launch(this, "current") {
            firstDecode.await()
            images += 4
            images += 1
            images += 3
            images += 2
        }
        val replacement = imports.launch(this, "current") {
            images.remove(1)
            images += 1
        }

        assertTrue(imports.isImporting("current"))
        assertFalse(imports.isImporting("other"))
        assertTrue(images.isEmpty())
        firstDecode.complete(Unit)
        first.join()
        replacement.join()

        assertEquals(listOf(4, 3, 2, 1), images)
        assertFalse(imports.isImporting("current"))
    }

    @Test
    fun `cancelling a batch releases its place without touching the next recipient`() = runTest {
        val imports = OrderedVisualAttachmentImports()
        val firstDecode = CompletableDeferred<Unit>()
        val events = mutableListOf<String>()
        val active = imports.launch(this, "old") { firstDecode.await() }
        val removed = imports.launch(this, "old") { events += "old" }
        val next = imports.launch(this, "new") { events += "new" }

        removed.cancelAndJoin()
        active.cancelAndJoin()
        next.join()

        assertEquals(listOf("new"), events)
        assertFalse(imports.isImporting("old"))
        assertFalse(imports.isImporting("new"))
    }
}
