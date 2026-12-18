package io.zer0.muse.quicktask

import android.Manifest
import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.net.Uri
import android.os.Bundle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import java.util.UUID

class QuickTaskFixtureProvider : ContentProvider() {
    override fun onCreate(): Boolean = true

    override fun call(method: String, arg: String?, extras: Bundle?): Bundle {
        val appContext = requireNotNull(context)
        appContext.enforceCallingPermission(Manifest.permission.DUMP, "Fixture access requires shell diagnostics permission")
        require(method == "score" || method == "cleanup") { "Unknown fixture command" }
        val fixtureId = requireNotNull(arg)
        require(UUID.fromString(fixtureId).toString() == fixtureId) { "Expected a canonical fixture UUID" }
        val tasks = QuickTaskStore(appContext)
        val items = listOf("Bring boots", "Pack raincoat for Muse QA $fixtureId")
        val source = items.joinToString("\n") { "- $it" }

        return runBlocking(Dispatchers.IO) {
            withTimeout(5_000L) {
                val library = tasks.library.first()
                val materialRows = library.materials.filter {
                    it.text == source && !it.fromFile && it.card == null && it.chatSessionId == null
                }
                val receiptRows = library.receipts.filter { it.source == source && it.action == QuickTaskAction.CHECKLIST }
                if (method == "cleanup") {
                    receiptRows.forEach { tasks.remove(it.id) }
                    materialRows.forEach { tasks.removeMaterial(it.id) }
                    Bundle().apply { putBoolean("cleaned", true) }
                } else {
                    val material = materialRows.singleOrNull()
                    val saved = receiptRows.singleOrNull()?.takeIf {
                        it.status == QuickTaskStatus.SAVED && material != null && it.materialId == material.id &&
                            it.draft.items == items && it.reminderAt == null
                    }
                    Bundle().apply {
                        putBoolean("saved", saved != null)
                        putInt("receiptCount", receiptRows.size)
                        putInt("materialCount", materialRows.size)
                        saved?.let { putString("receiptId", it.id) }
                    }
                }
            }
        }
    }

    override fun query(
        uri: Uri,
        projection: Array<out String>?,
        selection: String?,
        selectionArgs: Array<out String>?,
        sortOrder: String?,
    ): Cursor? = throw UnsupportedOperationException("Use a fixture command")

    override fun getType(uri: Uri): String? = null // The fixture accepts method calls, not content URIs.

    override fun insert(uri: Uri, values: ContentValues?): Uri? = throw UnsupportedOperationException("Use a fixture command")

    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int =
        throw UnsupportedOperationException("Use a fixture command")

    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int =
        throw UnsupportedOperationException("Use a fixture command")
}
