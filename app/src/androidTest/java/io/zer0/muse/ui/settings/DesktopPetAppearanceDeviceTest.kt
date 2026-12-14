package io.zer0.muse.ui.settings

import android.animation.ValueAnimator
import android.content.ComponentName
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.SharedPreferences
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Point
import android.graphics.drawable.BitmapDrawable
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.provider.Settings
import android.view.Choreographer
import android.view.InputDevice
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.view.inspector.WindowInspector
import android.widget.Button
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.core.view.allViews
import androidx.lifecycle.Lifecycle
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SdkSuppress
import androidx.test.platform.app.InstrumentationRegistry
import io.zer0.muse.R
import io.zer0.muse.desktoppet.BuiltInPet
import io.zer0.muse.desktoppet.DesktopPetService
import io.zer0.muse.desktoppet.DesktopPetSettings
import io.zer0.muse.desktoppet.DesktopPetState
import io.zer0.muse.desktoppet.DesktopPetView
import io.zer0.muse.desktoppet.PetAction
import io.zer0.muse.desktoppet.PetAppearance
import io.zer0.muse.desktoppet.PetArtResult
import io.zer0.muse.desktoppet.PetArtStore
import io.zer0.muse.desktoppet.PetCustomArt
import io.zer0.muse.desktoppet.PetIdleMode
import io.zer0.muse.desktoppet.PetMotion
import io.zer0.muse.desktoppet.PetMotionOptions
import io.zer0.muse.desktoppet.PetPose
import io.zer0.muse.ui.theme.MuseTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class DesktopPetAppearanceDeviceTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()

    @Test
    fun selectingXiaomuUpdatesThePreviewAndTheSelectionSurvivesReopening() {
        val context = compose.activity
        val settings = DesktopPetSettings.get(context)
        val previous = settings.state.value
        val initial = DesktopPetState(
            appearance = PetAppearance(builtIn = BuiltInPet.XIAOLING),
            motionOptions = PetMotionOptions(mode = PetIdleMode.FIXED, fixed = PetMotion.STRETCH, clickWave = false),
        )
        val xiaomu = PetAppearance()
        val appearance = context.getString(R.string.desktop_pet_appearance)
        val xiaomuName = context.getString(xiaomu.nameRes)
        val xiaomuOption = hasText(xiaomuName) and hasAnyAncestor(isDialog())
        val preview = compose.onNodeWithContentDescription(xiaomu.description(context.resources))
        try {
            check(settings.update { initial })
            compose.setContent { MuseTheme { DesktopPetPage(DesktopPetSection.APPEARANCE, onBack = {}) } }
            compose.onNodeWithText(appearance).performClick()
            compose.onNode(xiaomuOption).performClick()
            compose.waitUntil(timeoutMillis = 5_000) { settings.state.value.appearance == xiaomu }

            val scenario = compose.activityRule.scenario
            scenario.moveToState(Lifecycle.State.CREATED)
            scenario.moveToState(Lifecycle.State.RESUMED)
            val size = context.getString(R.string.desktop_pet_size)
            compose.onNodeWithTag(SETTINGS_SCROLL_CONTAINER_TAG).performScrollToNode(hasText(size))
            preview.assertIsDisplayed()
            compose.waitForIdle()
            saveScreen("settings-preview")
            preview.performClick()
            assertEquals(initial.copy(appearance = xiaomu), settings.state.value)
            val disk = context.getSharedPreferences("desktop_pet", Context.MODE_PRIVATE)
            assertEquals("xiaomu", disk.getString("art_built_in", null))

            compose.onNodeWithTag(SETTINGS_SCROLL_CONTAINER_TAG).performScrollToNode(hasText(appearance))
            compose.onNodeWithText(appearance).performClick()
            compose.onNode(xiaomuOption).assertIsSelected()
        } finally {
            check(settings.update { previous })
        }
    }

    @Test
    fun blankAndLegacyPreferencesKeepTheExpectedAppearance() {
        val realContext = compose.activity.applicationContext
        val fixtureName = "desktop_pet_fixture_${UUID.randomUUID()}"
        val disk = realContext.getSharedPreferences(fixtureName, Context.MODE_PRIVATE)
        fun readNewInstance(): DesktopPetSettings {
            val context = object : ContextWrapper(realContext) {
                override fun getApplicationContext(): Context = this
                override fun getSharedPreferences(name: String, mode: Int): SharedPreferences {
                    check(name == "desktop_pet")
                    return disk
                }
            }
            return DesktopPetSettings.get(context)
        }
        try {
            assertEquals(PetAppearance(), readNewInstance().state.value.appearance)
            assertTrue(disk.edit().putBoolean("enabled", false).putInt("size_dp", 96).commit())
            val legacy = readNewInstance().state.value
            assertEquals(BuiltInPet.XIAOMU, legacy.appearance.builtIn)
            assertFalse(legacy.enabled)
            assertEquals(96, legacy.sizeDp)

            val base = UUID.randomUUID().toString()
            val wave = UUID.randomUUID().toString()
            assertTrue(disk.edit().putString("art_base", base).putString("art_wave", wave).commit())
            val settings = readNewInstance()
            val custom = PetCustomArt(base, mapOf(PetMotion.WAVE to wave))
            assertEquals(custom, settings.state.value.appearance.activeCustom)
            assertTrue(settings.selectBuiltIn(BuiltInPet.XIAOMU))
            assertEquals(custom, readNewInstance().state.value.appearance.custom)
            assertTrue(settings.selectCustom())
            assertEquals(custom, readNewInstance().state.value.appearance.activeCustom)
        } finally {
            DesktopPetSettings.get(realContext)
            assertTrue(realContext.deleteSharedPreferences(fixtureName))
        }
    }

    @Test
    @SdkSuppress(minSdkVersion = 29)
    fun systemOverlayDecodesFramesShowsBothWavesAndStaysOnHome() {
        assumeTrue(
            "Requires an isolated AVD with explicitly granted overlay access",
            InstrumentationRegistry.getArguments().getString("desktopPetOverlay") == "yes",
        )
        val context = compose.activity
        assertTrue(Settings.canDrawOverlays(context))
        assertTrue(ValueAnimator.areAnimatorsEnabled())
        val settings = DesktopPetSettings.get(context)
        val previous = settings.state.value
        val xiaomu = PetAppearance()
        val xiaoling = PetAppearance(builtIn = BuiltInPet.XIAOLING)
        val store = PetArtStore(context)
        val frames = store.load(xiaomu)
        assertEquals(PetPose.entries.toSet(), frames.keys)
        val fingerprints = frames.values.map { bitmap ->
            assertEquals(384, bitmap.width)
            assertEquals(384, bitmap.height)
            assertTrue(bitmap.hasAlpha())
            assertEquals(Color.TRANSPARENT, bitmap.getPixel(0, 0))
            val pixels = IntArray(bitmap.width * bitmap.height)
            bitmap.getPixels(pixels, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
            assertTrue(pixels.any { Color.alpha(it) == 255 })
            java.security.MessageDigest.getInstance("SHA-256").digest(
                java.nio.ByteBuffer.allocate(pixels.size * Int.SIZE_BYTES).apply {
                    asIntBuffer().put(pixels)
                }.array(),
            ).toList()
        }
        assertEquals(8, fingerprints.toSet().size)
        val stand = frames.getValue(PetPose.STAND)
        val lingStand = store.load(xiaoling).getValue(PetPose.STAND)
        val fixtures = File(context.cacheDir, "desktop-pet-source-${UUID.randomUUID()}")
        check(fixtures.mkdirs())
        val base = File(fixtures, "standing.png")
        val wave = File(fixtures, "wave.png")
        val customStanding = Bitmap.createBitmap(24, 24, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.BLUE) }
        var fixtureArt: PetCustomArt? = null

        try {
            base.outputStream().use { assertTrue(customStanding.compress(Bitmap.CompressFormat.PNG, 100, it)) }
            wave.outputStream().use { assertTrue(frames.getValue(PetPose.WAVE_IN).compress(Bitmap.CompressFormat.PNG, 100, it)) }
            assertTrue(
                settings.update {
                    DesktopPetState(
                        sizeDp = 112,
                        appearance = xiaomu,
                        motionOptions = PetMotionOptions(mode = PetIdleMode.QUIET),
                        shortcuts = setOf(PetAction.GREET),
                    )
                },
            )
            compose.runOnIdle { assertTrue(DesktopPetService.enable(context)) }
            awaitFrame(stand)
            assertTrue(settings.selectBuiltIn(BuiltInPet.XIAOLING))
            awaitFrame(lingStand)

            assertEquals(PetArtResult.SAVED, store.importImage(Uri.fromFile(base), null, null, settings))
            fixtureArt = checkNotNull(settings.state.value.appearance.activeCustom)
            assertEquals(PetArtResult.SAVED, store.importImage(Uri.fromFile(wave), PetMotion.WAVE, fixtureArt.base, settings))
            val custom = checkNotNull(settings.state.value.appearance.activeCustom)
            fixtureArt = custom
            awaitFrame(customStanding, "custom imported sprite")
            assertTrue(settings.selectBuiltIn(BuiltInPet.XIAOLING))
            awaitFrame(lingStand)
            assertTrue(settings.selectCustom())
            awaitFrame(customStanding, "retained custom sprite")
            assertEquals(custom, settings.state.value.appearance.activeCustom)
            assertEquals(setOf(PetPose.STAND, PetPose.WAVE_IN, PetPose.WAVE_OUT), store.load(settings.state.value.appearance).keys)
            assertTrue(settings.selectBuiltIn(BuiltInPet.XIAOMU))
            awaitFrame(stand)
            assertTrue(store.deleteCustom(custom.base, settings))
            fixtureArt = null

            assertTrue(
                settings.update {
                    it.copy(
                        motionOptions = it.motionOptions.copy(
                            mode = PetIdleMode.FIXED,
                            fixed = PetMotion.LISTEN,
                        ),
                    )
                },
            )
            awaitFrame(frames.getValue(PetPose.LISTEN), "fixed idle sprite", timeoutMillis = 17_000)
            assertTrue(settings.update { it.copy(motionOptions = it.motionOptions.copy(mode = PetIdleMode.QUIET)) })
            awaitFrame(stand)

            val petCenter = awaitPoint { overlay("DesktopPet") }
            tapAndAssertWave(petCenter, frames, "pet click")
            awaitFrame(stand)
            val greet = awaitPoint { overlay("DesktopPetShortcuts")?.allViews?.filterIsInstance<Button>()?.singleOrNull() }
            tapAndAssertWave(greet, frames, "greet shortcut")
            awaitFrame(stand)

            val home = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            val automation = instrumentation.uiAutomation
            // Shell can resolve the default launcher even when application package visibility hides it.
            val command = "cmd package resolve-activity --brief -a ${Intent.ACTION_MAIN} -c ${Intent.CATEGORY_HOME}"
            val component = ParcelFileDescriptor.AutoCloseInputStream(automation.executeShellCommand(command))
                .bufferedReader().use { it.readLines().lastOrNull().orEmpty() }
            val launcher = checkNotNull(ComponentName.unflattenFromString(component)).packageName
            context.startActivity(home)
            val deadline = SystemClock.uptimeMillis() + 5_000
            val scenario = compose.activityRule.scenario
            while ((automation.rootInActiveWindow?.packageName != launcher || scenario.state == Lifecycle.State.RESUMED) &&
                SystemClock.uptimeMillis() < deadline
            ) {
                SystemClock.sleep(50)
            }
            assertEquals(launcher, automation.rootInActiveWindow?.packageName)
            assertFalse(scenario.state == Lifecycle.State.RESUMED)
            assertEquals(petCenter, awaitPoint { overlay("DesktopPet") })
            awaitFrame(stand)
            saveScreen("launcher-overlay")
        } finally {
            instrumentation.runOnMainSync { DesktopPetService.disable(context) }
            fixtureArt?.let { assertTrue(store.deleteCustom(it.base, settings)) }
            assertTrue(settings.update { previous })
            customStanding.recycle()
            base.delete()
            wave.delete()
            fixtures.delete()
        }
    }

    private fun overlay(title: String): View? = WindowInspector.getGlobalWindowViews().singleOrNull {
        val params = it.layoutParams as? WindowManager.LayoutParams
        it.isAttachedToWindow && it.isShown && params?.type == WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY &&
            params.title == title
    }

    private fun awaitPoint(find: () -> View?): Point {
        var point: Point? = null
        await("Touchable overlay content") {
            val view = find()
            if (view != null && view.width > 0 && view.height > 0) {
                val origin = IntArray(2).also(view::getLocationOnScreen)
                point = Point(origin[0] + view.width / 2, origin[1] + view.height / 2)
            }
            point != null
        }
        return checkNotNull(point)
    }

    private fun tap(point: Point) {
        val down = SystemClock.uptimeMillis()
        for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
            val event = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action, point.x.toFloat(), point.y.toFloat(), 0)
            try {
                event.source = InputDevice.SOURCE_TOUCHSCREEN
                assertTrue(instrumentation.uiAutomation.injectInputEvent(event, true))
            } finally {
                event.recycle()
            }
        }
    }

    private fun tapAndAssertWave(point: Point, frames: Map<PetPose, Bitmap>, label: String) {
        val waveIn = frames.getValue(PetPose.WAVE_IN)
        val waveOut = frames.getValue(PetPose.WAVE_OUT)
        var inward = false
        var outward = false
        val sampler = object : Choreographer.FrameCallback {
            override fun doFrame(frameTimeNanos: Long) {
                val bitmap = overlayBitmap()
                if (bitmap?.sameAs(waveIn) == true) inward = true
                if (bitmap?.sameAs(waveOut) == true) outward = true
                Choreographer.getInstance().postFrameCallback(this)
            }
        }
        instrumentation.runOnMainSync { Choreographer.getInstance().postFrameCallback(sampler) }
        try {
            tap(point)
            await("both wave poses after $label") { inward && outward }
        } finally {
            instrumentation.runOnMainSync { Choreographer.getInstance().removeFrameCallback(sampler) }
        }
    }

    private fun overlayBitmap(): Bitmap? = ((overlay("DesktopPet") as? DesktopPetView)?.drawable as? BitmapDrawable)?.bitmap

    private fun awaitFrame(expected: Bitmap, name: String = "standing sprite", timeoutMillis: Long = 5_000) =
        await(name, timeoutMillis) { overlayBitmap()?.sameAs(expected) == true }

    private fun await(name: String, timeoutMillis: Long = 5_000, condition: () -> Boolean) {
        val deadline = SystemClock.uptimeMillis() + timeoutMillis
        var ready: Boolean
        do {
            ready = false
            instrumentation.runOnMainSync { ready = condition() }
            if (ready) return
            SystemClock.sleep(15)
        } while (SystemClock.uptimeMillis() < deadline)
        throw AssertionError("Timed out waiting for $name")
    }

    private fun saveScreen(name: String) {
        if (InstrumentationRegistry.getArguments().getString("desktopPetEvidence") != "yes") return
        val automation = instrumentation.uiAutomation
        automation.waitForIdle(750, 5_000)
        val screenshot = checkNotNull(automation.takeScreenshot())
        try {
            File(instrumentation.targetContext.cacheDir, "phase80-$name.png").outputStream().use {
                assertTrue(screenshot.compress(Bitmap.CompressFormat.PNG, 100, it))
            }
        } finally {
            screenshot.recycle()
        }
    }
}
