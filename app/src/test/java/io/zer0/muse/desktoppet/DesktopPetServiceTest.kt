package io.zer0.muse.desktoppet

import android.app.AppOpsManager
import android.app.Application
import android.app.KeyguardManager
import android.app.Service
import android.content.Intent
import android.os.Looper
import android.os.PowerManager
import android.view.WindowManager
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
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

    private fun petWindows(service: Service): List<DesktopPetView> {
        val manager = service.getSystemService(WindowManager::class.java)
        return checkNotNull(shadowOf(manager) as? ShadowWindowManagerImpl).views.filterIsInstance<DesktopPetView>()
    }
}
