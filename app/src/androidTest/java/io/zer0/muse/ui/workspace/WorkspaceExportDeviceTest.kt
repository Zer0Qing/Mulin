package io.zer0.muse.ui.workspace

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.SystemClock
import android.os.Bundle
import android.provider.DocumentsContract
import android.view.accessibility.AccessibilityNodeInfo
import androidx.activity.ComponentActivity
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.result.ActivityResult
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.core.app.ActivityOptionsCompat
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.zer0.muse.R
import io.zer0.muse.ui.common.feedback.MuseToast
import io.zer0.muse.ui.common.form.MuseCapsuleButton
import io.zer0.muse.ui.theme.MuseTheme
import io.zer0.muse.workspace.WorkspaceManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.koin.compose.KoinIsolatedContext
import org.koin.core.context.GlobalContext
import org.koin.dsl.koinApplication
import org.koin.dsl.module
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicReference
import java.util.concurrent.atomic.AtomicBoolean

@RunWith(AndroidJUnit4::class)
class WorkspaceExportDeviceTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private val context = ApplicationProvider.getApplicationContext<Context>()

    @Test
    fun aConfirmedExportFinishesAfterThePreviewCloses() {
        val workspace = GlobalContext.get().get<WorkspaceManager>()
        val name = "muse-export-${UUID.randomUUID()}.txt"
        val renamed = "renamed-$name"
        val contents = "Export saved after the preview closed"
        val executor = Executors.newSingleThreadExecutor()
        val dispatcher = executor.asCoroutineDispatcher()
        val worker = CoroutineScope(SupervisorJob() + dispatcher)
        val allowWriting = CountDownLatch(1)
        val koin = koinApplication { modules(module { single<CoroutineScope> { worker } }) }
        val picker = SystemPicker(name)
        val restoration = StateRestorationTester(compose)
        var previewOpen by mutableStateOf(true)
        val exportLabel = context.getString(R.string.workspace_export)
        try {
            assertEquals(WorkspaceManager.OpResult.Success, runBlocking { workspace.writeFile(name, contents) })
            executor.execute { allowWriting.await() }
            compose.runOnUiThread { picker.register(compose.activity.activityResultRegistry) }
            restoration.setContent {
                KoinIsolatedContext(koin) {
                    MuseTheme {
                        CompositionLocalProvider(LocalActivityResultRegistryOwner provides picker) {
                            if (previewOpen) {
                                val export = rememberWorkspaceFileExport(workspace)
                                MuseCapsuleButton(text = exportLabel, onClick = { export(name, name) })
                            }
                        }
                    }
                }
            }
            restoration.emulateSavedInstanceStateRestore()
            compose.onNodeWithText(exportLabel).performClick()
            compose.waitUntil(20_000) { picker.launched.get() }
            restoration.emulateSavedInstanceStateRestore()
            saveInSystemPicker(renamed)
            compose.waitUntil(30_000) {
                picker.destination.get() != null &&
                    MuseToast.message.value?.text == context.getString(R.string.workspace_export_saving)
            }
            val destination = requireNotNull(picker.destination.get())
            assertTrue(DocumentsContract.isDocumentUri(context, destination))
            assertTrue(isQaExportDocument(destination, renamed))
            compose.runOnIdle { previewOpen = false }
            compose.onNodeWithText(exportLabel).assertDoesNotExist()
            assertEquals("", read(destination))

            allowWriting.countDown()
            compose.waitUntil(20_000) { MuseToast.message.value?.text == context.getString(R.string.workspace_export_saved) }
            assertEquals(contents, read(destination))
        } finally {
            allowWriting.countDown()
            runBlocking { worker.coroutineContext[Job]?.cancelAndJoin() }
            dispatcher.close()
            if (picker.destination.get() == null) {
                val automation = InstrumentationRegistry.getInstrumentation().uiAutomation
                if (automation.rootInActiveWindow?.packageName?.toString()?.endsWith(".documentsui") == true) {
                    automation.performGlobalAction(android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_BACK)
                }
            }
            compose.runOnUiThread { picker.unregister() }
            picker.destination.get()?.takeIf { isQaExportDocument(it, renamed) && read(it) == contents }
                ?.let { DocumentsContract.deleteDocument(context.contentResolver, it) }
            runBlocking { workspace.delete(name) }
            koin.close()
        }
    }

    private fun read(uri: Uri): String = requireNotNull(context.contentResolver.openInputStream(uri)).bufferedReader().use { it.readText() }

    private fun isQaExportDocument(uri: Uri, name: String): Boolean =
        uri.authority == "com.android.externalstorage.documents" &&
            DocumentsContract.getDocumentId(uri) == "primary:Documents/MulinExportQa/$name"

    private class SystemPicker(private val name: String) : ActivityResultRegistryOwner {
        val launched = AtomicBoolean()
        val destination = AtomicReference<Uri?>()
        private lateinit var realLauncher: ActivityResultLauncher<Intent>
        private var requestCode: Int? = null

        override val activityResultRegistry = object : ActivityResultRegistry() {
            override fun <I, O> onLaunch(
                requestCode: Int,
                contract: ActivityResultContract<I, O>,
                input: I,
                options: ActivityOptionsCompat?,
            ) {
                val intent = requireNotNull(input as? Intent)
                assertEquals(Intent.ACTION_CREATE_DOCUMENT, intent.action)
                assertEquals(setOf(Intent.CATEGORY_OPENABLE), intent.categories)
                assertEquals("text/plain", intent.type)
                assertEquals(name, intent.getStringExtra(Intent.EXTRA_TITLE))
                val folder = DocumentsContract.buildDocumentUri("com.android.externalstorage.documents", "primary:Documents/MulinExportQa")
                intent.putExtra(DocumentsContract.EXTRA_INITIAL_URI, folder)
                this@SystemPicker.requestCode = requestCode
                realLauncher.launch(intent, options)
                launched.set(true)
            }
        }

        fun register(registry: ActivityResultRegistry) {
            realLauncher = registry.register("workspace-export-system-picker", ActivityResultContracts.StartActivityForResult(), ::deliver)
        }

        private fun deliver(result: ActivityResult) {
            if (result.resultCode == Activity.RESULT_OK) {
                val uri = requireNotNull(result.data?.data)
                assertEquals("com.android.externalstorage.documents", uri.authority)
                assertEquals("primary:Documents/MulinExportQa/renamed-$name", DocumentsContract.getDocumentId(uri))
                destination.set(uri)
            }
            val request = checkNotNull(requestCode)
            requestCode = null
            check(activityResultRegistry.dispatchResult(request, result.resultCode, result.data))
        }

        fun unregister() {
            if (::realLauncher.isInitialized) realLauncher.unregister()
        }
    }
}

internal fun saveInSystemPicker(renamed: String? = null) {
    val automation = InstrumentationRegistry.getInstrumentation().uiAutomation
    val originalFlags = automation.serviceInfo.flags
    try {
        automation.serviceInfo = automation.serviceInfo.apply {
            flags = originalFlags or android.accessibilityservice.AccessibilityServiceInfo.FLAG_REPORT_VIEW_IDS or
                android.accessibilityservice.AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS
        }
        waitForDocumentSave(automation, renamed)
    } finally {
        automation.serviceInfo = automation.serviceInfo.apply { flags = originalFlags }
    }
}

private fun waitForDocumentSave(automation: android.app.UiAutomation, renamed: String?) {
    val deadline = SystemClock.uptimeMillis() + 30_000L
    var renamePending = renamed != null
    while (SystemClock.uptimeMillis() < deadline) {
        val root = automation.windows.firstOrNull { it.isFocused }?.root ?: automation.rootInActiveWindow
        if (root?.packageName?.toString()?.endsWith(".documentsui") == true) {
            val correctFolder = renamed == null || root.hasQaBreadcrumb()
            if (correctFolder && renamePending) {
                val input = root.fileNameField()
                val args = Bundle().apply {
                    putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, renamed)
                }
                if (input?.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args) == true) renamePending = false
            } else if (correctFolder && (renamed == null || root.fileNameField()?.text?.toString() == renamed)) {
                val save = root.findSaveButton()
                if (save != null && save.performAction(AccessibilityNodeInfo.ACTION_CLICK)) return
            }
        }
        SystemClock.sleep(250L)
    }
    error("The system document picker did not show an enabled save button")
}

private fun AccessibilityNodeInfo.fileNameField(): AccessibilityNodeInfo? {
    if (isVisibleToUser && isEditable && viewIdResourceName?.substringAfter(":id/") in
        setOf("title", "file_name", "filename")
    ) return this
    for (index in 0 until childCount) getChild(index)?.fileNameField()?.let { return it }
    return null
}

// A matching row in the parent directory is not the active folder.
private fun AccessibilityNodeInfo.hasQaBreadcrumb(): Boolean {
    val packageId = packageName?.toString() ?: return false
    return listOf("breadcrumb", "breadcrumbs", "horizontal_breadcrumb", "toolbar").any { id ->
        findAccessibilityNodeInfosByViewId("$packageId:id/$id").any { bar ->
            val labels = mutableListOf<String>()
            fun collect(node: AccessibilityNodeInfo) {
                if (!node.isVisibleToUser) return
                node.text?.toString()?.let(labels::add)
                for (index in 0 until node.childCount) node.getChild(index)?.let(::collect)
            }
            collect(bar)
            labels.takeLast(2) == listOf("Documents", "MulinExportQa")
        }
    }
}

private fun AccessibilityNodeInfo.findSaveButton(inSaveContainer: Boolean = false): AccessibilityNodeInfo? {
    val inFooter = inSaveContainer || viewIdResourceName?.endsWith(":id/container_save") == true
    val saveId = viewIdResourceName?.endsWith(":id/action_menu_save") == true ||
        (inFooter && viewIdResourceName == "android:id/button1")
    val saveLabel = InstrumentationRegistry.getInstrumentation().targetContext.getString(R.string.common_save)
    if (isVisibleToUser && isEnabled && (saveId || text?.toString().equals("Save", ignoreCase = true) || text?.toString() == saveLabel)) {
        if (isClickable) return this
        parent?.takeIf { it.isEnabled && it.isClickable }?.let { return it }
    }
    for (index in 0 until childCount) {
        getChild(index)?.findSaveButton(inFooter)?.let { return it }
    }
    return null
}
