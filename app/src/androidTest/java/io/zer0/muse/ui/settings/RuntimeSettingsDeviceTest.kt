package io.zer0.muse.ui.settings

import android.content.Context
import android.content.ContextWrapper
import android.text.format.Formatter
import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.zer0.muse.R
import io.zer0.muse.runtime.RuntimeId
import io.zer0.muse.runtime.RuntimeInstallStatus
import io.zer0.muse.runtime.RuntimeInstaller
import io.zer0.muse.runtime.RuntimeManifest
import io.zer0.muse.runtime.RuntimeState
import io.zer0.muse.runtime.RuntimeStore
import io.zer0.muse.runtime.RuntimeVersion
import io.zer0.muse.ui.runtime.RuntimeVersionPicker
import io.zer0.muse.ui.theme.MuseTheme
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.nio.file.Files

@RunWith(AndroidJUnit4::class)
class RuntimeSettingsDeviceTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private val context = ApplicationProvider.getApplicationContext<Context>()

    @Test
    fun readyPreparingAndFailedMaintenanceShowOnlyApplicableActions() {
        var state by mutableStateOf<RuntimeState>(RuntimeState.Ready("r1", 1_024))
        var serviceActive by mutableStateOf(false)
        var maintenance by mutableStateOf<Int?>(null)
        var error by mutableStateOf<Int?>(null)
        var action: RuntimeSettingsAction? = null
        compose.setContent {
            MuseTheme {
                RuntimeManagementCard(state, null, serviceActive, maintenance, error, canResume = true, hasRollback = true, hasFiles = true) {
                    action = it
                }
            }
        }

        val installed = context.getString(R.string.runtime_installed_size, "r1", Formatter.formatFileSize(context, 1_024))
        compose.onNodeWithText(installed).assertExists()
        node(R.string.runtime_card_desc).assertDoesNotExist()
        node(R.string.runtime_action_resume).assertIsEnabled()
        node(R.string.runtime_action_rollback).performClick()
        compose.runOnIdle {
            assertEquals(RuntimeSettingsAction.ROLLBACK, action)
            maintenance = R.string.runtime_maintenance_rollback
        }
        node(R.string.runtime_maintenance_rollback).assertExists()
        node(R.string.runtime_action_uninstall).assertDoesNotExist()
        node(R.string.runtime_action_resume).assertDoesNotExist()
        node(R.string.runtime_action_cancel).assertDoesNotExist()

        compose.runOnIdle {
            maintenance = null
            error = R.string.runtime_rollback_failed
        }
        node(R.string.runtime_rollback_failed).assertExists()
        node(R.string.runtime_action_rollback).assertIsEnabled()

        compose.runOnIdle {
            error = null
            serviceActive = true
        }
        node(R.string.runtime_stage_preparing).assertExists()
        node(R.string.runtime_action_cancel).performClick()
        compose.runOnIdle { assertEquals(RuntimeSettingsAction.CANCEL, action) }
        node(R.string.runtime_action_update).assertDoesNotExist()
        node(R.string.runtime_open_terminal).assertDoesNotExist()

        compose.runOnIdle {
            serviceActive = false
            state = RuntimeState.NotInstalled
            error = R.string.runtime_uninstall_failed
        }
        node(R.string.runtime_uninstall_failed).assertExists()
        node(R.string.runtime_action_cleanup).performClick()
        compose.runOnIdle { assertEquals(RuntimeSettingsAction.CLEANUP, action) }
    }

    @Test
    fun versionPickerDistinguishesLoadingAndEmptyAndDisablesDownloadingCurrentVersion() {
        var loading by mutableStateOf(true)
        var versions by mutableStateOf<List<RuntimeVersion>>(emptyList())
        var retries = 0
        var installed: RuntimeVersion? = null
        val archive = RuntimeManifest.Archive("fixture.tar.gz", 1024, "", emptyList())
        val current = RuntimeVersion("r1", "Current fixture", archive = archive, installedBytes = 4096)
        val newer = RuntimeVersion("r2", "New fixture", archive = archive, installedBytes = 4096)
        compose.setContent {
            MuseTheme {
                RuntimeVersionPicker(versions, current.revision, loading, { retries++ }, {}, { installed = it }, {}, {})
            }
        }
        node(R.string.runtime_versions_loading).assertExists()
        node(R.string.runtime_version_list_empty).assertDoesNotExist()
        node(R.string.runtime_card_install).assertIsNotEnabled()
        compose.runOnIdle { loading = false }
        node(R.string.runtime_version_list_empty).assertExists()
        node(R.string.common_retry).performClick()
        compose.runOnIdle {
            assertEquals(1, retries)
            versions = listOf(current, newer)
        }
        node(R.string.runtime_card_install).assertIsNotEnabled()
        compose.onNodeWithText(newer.label).performClick()
        node(R.string.runtime_card_install).performClick()
        compose.runOnIdle { assertEquals(newer, installed) }
    }

    @Test
    fun cleanupUnlinksRootfsSymlinksWithoutTouchingTheirTargets() = runBlocking {
        val fixture = Files.createTempDirectory(context.cacheDir.toPath(), "runtime-cleanup-").toFile()
        try {
            val store = RuntimeStore(object : ContextWrapper(context) {
                override fun getFilesDir(): File = fixture
            })
            val id = RuntimeId.UBUNTU_NODE
            val separate = File(fixture, "outside-rootfs").apply { mkdir() }
            val preserved = File(separate, "keep.txt").apply { writeText("kept") }
            val runtime = store.dirFor(id).apply { mkdirs() }
            Files.createSymbolicLink(File(runtime, "outside").toPath(), separate.toPath())
            val archive = File(store.rootDir(), "${id.manifestKey}-fixture.tar.gz.part").apply { writeText("partial") }
            store.pointerFile(id).writeText("fixture")

            assertTrue(store.hasInstallFiles(id))
            store.uninstall(id)
            assertFalse(store.hasInstallFiles(id))
            assertFalse(archive.exists())
            assertEquals("kept", preserved.readText())
        } finally {
            fixture.deleteRecursively()
        }
    }

    @Test
    fun finalizingAnInstallDoesNotReturnToPreparingBeforeServiceEnds() {
        assertFalse(RuntimeInstallStatus.serviceActive.value)
        assertNull(RuntimeInstallStatus.progress.value)
        val error = RuntimeInstallStatus.lastError.value
        try {
            assertTrue(RuntimeInstallStatus.tryBeginService())
            RuntimeInstallStatus.updateProgress(RuntimeInstaller.Progress.Done)
            RuntimeInstallStatus.updateProgress(null)
            assertEquals(RuntimeInstaller.Progress.Done, RuntimeInstallStatus.progress.value)
            RuntimeInstallStatus.endService()
            assertNull(RuntimeInstallStatus.progress.value)
        } finally {
            RuntimeInstallStatus.endService()
            RuntimeInstallStatus.fail(error)
        }
    }

    private fun node(resource: Int) = compose.onNodeWithText(context.getString(resource))
}
