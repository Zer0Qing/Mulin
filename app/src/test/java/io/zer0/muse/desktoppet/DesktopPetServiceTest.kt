package io.zer0.muse.desktoppet

import android.app.AppOpsManager
import android.app.Application
import android.app.ForegroundServiceStartNotAllowedException
import android.app.KeyguardManager
import android.app.Service
import android.content.ComponentName
import android.content.ContextWrapper
import android.content.Intent
import android.os.Looper
import android.os.PowerManager
import android.view.View
import android.view.WindowManager
import android.widget.Button
import androidx.core.view.allViews
import androidx.test.core.app.ApplicationProvider
import io.zer0.muse.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowSettings
import org.robolectric.shadows.ShadowWindowManagerImpl

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [28], qualifiers = "w360dp-h640dp-mdpi")
class DesktopPetServiceTest {
    private val app = ApplicationProvider.getApplicationContext<Application>()
    private val settings = DesktopPetSettings.get(app)

    @Before
    fun prepare() {
        shadowOf(app).grantPermissions("${app.packageName}.DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION")
        settings.update { DesktopPetState() }
        shadowOf(app.getSystemService(PowerManager::class.java)).setIsInteractive(true)
    }

    @After
    fun stopService() {
        DesktopPetService.disable(app)
    }

    @Test
    fun denialKeepsPetOffAndStickyRestoreRequiresPermission() {
        ShadowSettings.setCanDrawOverlays(false)
        assertFalse(DesktopPetService.enable(app))
        assertFalse(settings.state.value.enabled)
        settings.update { it.copy(enabled = true) }

        val controller = Robolectric.buildService(DesktopPetService::class.java).create()
        val service = controller.get()
        assertEquals(Service.START_NOT_STICKY, service.onStartCommand(null, 0, 1))
        assertTrue(shadowOf(service).isStoppedBySelf)
        assertFalse(settings.state.value.enabled)
        assertEquals(0, petWindows(service).size)
        controller.destroy()
    }

    @Test
    fun stickyRestoreAndRepeatedStartsUseOneWindowAndApplySize() {
        ShadowSettings.setCanDrawOverlays(true)
        settings.update { it.copy(enabled = true) }
        val controller = Robolectric.buildService(DesktopPetService::class.java).create()
        val service = controller.get()
        assertEquals(Service.START_STICKY, service.onStartCommand(null, 0, 1))
        assertNotNull(shadowOf(service).lastForegroundNotification)
        assertEquals(Service.START_STICKY, service.onStartCommand(Intent(), 0, 2))
        val pet = petWindows(service).single()
        val params = checkNotNull(pet.layoutParams as? WindowManager.LayoutParams)
        assertEquals(WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY, params.type)
        assertEquals(72, params.width)
        assertEquals(72, params.height)
        assertTrue(params.flags and WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE != 0)

        settings.update { it.copy(sizeDp = 120) }
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(120, pet.layoutParams.width)
        assertEquals(120, pet.layoutParams.height)
        assertEquals(pet, petWindows(service).single())

        service.onStartCommand(Intent().setAction("io.zer0.muse.action.STOP_DESKTOP_PET"), 0, 3)
        assertTrue(petWindows(service).isEmpty())
        assertTrue(shadowOf(service).isForegroundStopped)
        assertFalse(settings.state.value.enabled)
        controller.destroy()
    }

    @Test
    fun screenLockHidesPetAndRevocationClosesService() {
        ShadowSettings.setCanDrawOverlays(true)
        settings.update { it.copy(enabled = true) }
        val controller = Robolectric.buildService(DesktopPetService::class.java).create()
        val service = controller.get()
        service.onStartCommand(null, 0, 1)
        val keyguard = shadowOf(app.getSystemService(KeyguardManager::class.java))
        keyguard.setKeyguardLocked(true)
        app.sendBroadcast(Intent(Intent.ACTION_SCREEN_OFF))
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue(petWindows(service).isEmpty())
        assertTrue(settings.state.value.enabled)

        keyguard.setKeyguardLocked(false)
        app.sendBroadcast(Intent(Intent.ACTION_USER_PRESENT))
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(1, petWindows(service).size)

        ShadowSettings.setCanDrawOverlays(false)
        val ops = app.getSystemService(AppOpsManager::class.java)
        shadowOf(ops).setMode(AppOpsManager.OPSTR_SYSTEM_ALERT_WINDOW, app.applicationInfo.uid, app.packageName, AppOpsManager.MODE_IGNORED)
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue(petWindows(service).isEmpty())
        assertTrue(shadowOf(service).isForegroundStopped)
        assertTrue(shadowOf(service).isStoppedBySelf)
        assertFalse(settings.state.value.enabled)
        controller.destroy()
    }

    @Test
    fun newShortcutsLaunchOnSelectionAndStopAfterRemovalOrPermissionRevocation() {
        ShadowSettings.setCanDrawOverlays(true)
        settings.update { it.copy(enabled = true, shortcuts = setOf(PetAction.SEARCH, PetAction.ASSISTANT_MANAGEMENT)) }
        val controller = Robolectric.buildService(DesktopPetService::class.java).create()
        val service = controller.get()
        try {
            service.onStartCommand(null, 0, 1)
            val pet = petWindows(service).single()
            val appShadow = shadowOf(app)
            fun button(title: Int) = windowViews(service).single { view ->
                (view.layoutParams as? WindowManager.LayoutParams)?.title == "DesktopPetShortcuts"
            }.allViews.filterIsInstance<Button>().single { it.text.toString() == service.getString(title) }

            pet.performClick()
            assertNull(appShadow.nextStartedActivity)
            val search = button(R.string.ui107_pet_search)
            search.performClick()
            assertEquals(ACTION_PET_SEARCH, appShadow.nextStartedActivity?.action)
            search.performClick()
            assertNull(appShadow.nextStartedActivity)

            pet.performClick()
            button(R.string.ui107_pet_assistant_management).performClick()
            assertEquals("muse://assistants", appShadow.nextStartedActivity?.dataString)

            pet.performClick()
            val removed = button(R.string.ui107_pet_search)
            assertTrue(settings.setShortcut(PetAction.SEARCH, false))
            shadowOf(Looper.getMainLooper()).idle()
            removed.performClick()
            assertNull(appShadow.nextStartedActivity)

            pet.performClick()
            val stale = button(R.string.ui107_pet_assistant_management)
            ShadowSettings.setCanDrawOverlays(false)
            stale.performClick()
            assertNull(appShadow.nextStartedActivity)
            assertTrue(petWindows(service).isEmpty())
        } finally {
            controller.destroy()
        }
    }

    @Test
    @Config(sdk = [33])
    fun temporarilyDeniedRestoreRetainsAppearanceAndRetriesOnceAtTheNextResume() {
        ShadowSettings.setCanDrawOverlays(true)
        val appearance = PetAppearance(
            BuiltInPet.XIAOLING,
            PetCustomArt("synthetic-base", mapOf(PetMotion.WAVE to "synthetic-wave")),
            useCustom = true,
        )
        settings.update { it.copy(enabled = true, sizeDp = 112, appearance = appearance) }
        var starts = 0
        val caller = object : ContextWrapper(app) {
            override fun startForegroundService(service: Intent): ComponentName? {
                if (++starts == 1) throw ForegroundServiceStartNotAllowedException("synthetic restriction")
                return service.component
            }
        }
        try {
            DesktopPetService.restoreIfEnabled(caller)
            assertEquals(1, starts)
            assertTrue(settings.state.value.enabled)
            assertEquals(DesktopPetService.StartState.DEFERRED, DesktopPetService.startState.value)

            DesktopPetService.restoreIfEnabled(caller)
            DesktopPetService.restoreIfEnabled(caller)
            assertEquals(2, starts)
            assertEquals(DesktopPetService.StartState.STARTING, DesktopPetService.startState.value)
            assertEquals(112, settings.state.value.sizeDp)
            assertEquals(appearance, settings.state.value.appearance)
        } finally {
            DesktopPetService.disable(caller)
        }
        DesktopPetService.restoreIfEnabled(caller)
        assertEquals(2, starts)
    }

    @Test
    @Config(sdk = [33])
    fun deferredRestoreDoesNotResumeAfterPermissionIsObservedRevoked() {
        ShadowSettings.setCanDrawOverlays(true)
        settings.update { it.copy(enabled = true) }
        var starts = 0
        val caller = object : ContextWrapper(app) {
            override fun startForegroundService(service: Intent): ComponentName? {
                starts++
                throw ForegroundServiceStartNotAllowedException("synthetic restriction")
            }
        }

        DesktopPetService.restoreIfEnabled(caller)
        assertEquals(DesktopPetService.StartState.DEFERRED, DesktopPetService.startState.value)
        ShadowSettings.setCanDrawOverlays(false)
        DesktopPetService.restoreIfEnabled(caller)
        assertFalse(settings.state.value.enabled)
        assertEquals(DesktopPetService.StartState.IDLE, DesktopPetService.startState.value)
        ShadowSettings.setCanDrawOverlays(true)
        DesktopPetService.restoreIfEnabled(caller)
        assertEquals(1, starts)
    }

    @Test
    @Config(sdk = [33])
    fun otherStartFailuresAndExplicitEnableDoNotDefer() {
        ShadowSettings.setCanDrawOverlays(true)
        settings.update { it.copy(enabled = true) }
        val permanentFailure = object : ContextWrapper(app) {
            override fun startForegroundService(service: Intent): ComponentName? {
                throw SecurityException("synthetic startup failure")
            }
        }
        DesktopPetService.restoreIfEnabled(permanentFailure)
        assertFalse(settings.state.value.enabled)
        assertEquals(DesktopPetService.StartState.FAILED, DesktopPetService.startState.value)

        val temporaryFailure = object : ContextWrapper(app) {
            override fun startForegroundService(service: Intent): ComponentName? {
                throw ForegroundServiceStartNotAllowedException("synthetic restriction")
            }
        }
        assertFalse(DesktopPetService.enable(temporaryFailure))
        assertFalse(settings.state.value.enabled)
        assertEquals(DesktopPetService.StartState.FAILED, DesktopPetService.startState.value)

        val retry = object : ContextWrapper(app) {
            override fun startForegroundService(service: Intent): ComponentName? = service.component
        }
        assertTrue(DesktopPetService.enable(retry))
        assertTrue(settings.state.value.enabled)
        assertEquals(DesktopPetService.StartState.STARTING, DesktopPetService.startState.value)
    }

    private fun petWindows(service: Service): List<DesktopPetView> = windowViews(service).filterIsInstance<DesktopPetView>()

    private fun windowViews(service: Service): List<View> {
        val manager = service.getSystemService(WindowManager::class.java)
        return checkNotNull(shadowOf(manager) as? ShadowWindowManagerImpl).views
    }
}
