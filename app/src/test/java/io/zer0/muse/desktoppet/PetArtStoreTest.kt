package io.zer0.muse.desktoppet

import android.app.Application
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import io.zer0.muse.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [33])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class PetArtStoreTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val settings = DesktopPetSettings.get(context)
    private val store = PetArtStore(context)

    @Before
    fun reset() {
        settings.state.value.appearance.custom?.let { store.deleteCustom(it.base, settings) }
        settings.update { DesktopPetState() }
    }

    @Test
    fun localCopySurvivesPickerSourceLossAndMissingFramesStayCustom() {
        val picked = source(R.drawable.desktop_pet_xiaoling)
        assertEquals(PetArtResult.SAVED, store.importImage(Uri.fromFile(picked), null, null, settings))
        assertTrue(picked.delete())
        val base = settings.state.value.appearance
        val custom = checkNotNull(base.activeCustom)
        val reopened = PetArtStore(context).load(base)
        assertEquals(setOf(PetPose.STAND), reopened.keys)
        assertTrue(reopened.getValue(PetPose.STAND).hasAlpha())

        val wave = source(R.drawable.desktop_pet_xiaoling_wave_in)
        assertEquals(PetArtResult.SAVED, store.importImage(Uri.fromFile(wave), PetMotion.WAVE, custom.base, settings))
        assertTrue(wave.delete())
        val withWave = settings.state.value.appearance
        assertEquals(setOf(PetPose.STAND, PetPose.WAVE_IN, PetPose.WAVE_OUT), PetArtStore(context).load(withWave).keys)
        val files = checkNotNull(withWave.activeCustom).fileIds.map { context.filesDir.resolve("desktop_pet_art/$it.png") }
        assertTrue(files.all { it.isFile })
        assertTrue(store.deleteCustom(custom.base, settings))
        assertEquals(PetAppearance(), settings.state.value.appearance)
        assertTrue(files.none { it.exists() })
        assertEquals(PetPose.entries.toSet(), store.load(settings.state.value.appearance).keys)
    }

    @Test
    fun unavailableOversizedAndStaleSelectionsKeepExistingState() {
        val picked = source(R.drawable.desktop_pet_xiaoling)
        assertEquals(PetArtResult.UNAVAILABLE, store.importImage(Uri.fromFile(picked), PetMotion.BLINK, "old", settings))
        assertEquals(PetAppearance(), settings.state.value.appearance)
        assertTrue(picked.delete())
        assertEquals(PetArtResult.UNAVAILABLE, store.importImage(Uri.fromFile(picked), null, null, settings))

        val tooWide = File.createTempFile("wide-", ".png", context.cacheDir)
        val bitmap = Bitmap.createBitmap(9_000, 2, Bitmap.Config.ARGB_8888)
        tooWide.outputStream().use { assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }
        bitmap.recycle()
        assertEquals(PetArtResult.TOO_LARGE, store.importImage(Uri.fromFile(tooWide), null, null, settings))
        assertEquals(null, settings.state.value.appearance.custom)
    }

    @Test
    fun builtInSwitchesKeepPrivateImagesAndEditsToInactiveCustomArtStayInactive() {
        val picked = source(R.drawable.desktop_pet_xiaoling)
        assertEquals(PetArtResult.SAVED, store.importImage(Uri.fromFile(picked), null, null, settings))
        val initial = checkNotNull(settings.state.value.appearance.activeCustom)
        assertTrue(settings.selectBuiltIn(BuiltInPet.XIAOLING))
        assertTrue(settings.selectBuiltIn(BuiltInPet.XIAOMU))
        assertEquals(initial, settings.state.value.appearance.custom)
        assertEquals(null, settings.state.value.appearance.activeCustom)

        val frame = source(R.drawable.desktop_pet_xiaoling_stretch)
        assertEquals(PetArtResult.SAVED, store.importImage(Uri.fromFile(frame), PetMotion.STRETCH, initial.base, settings))
        val withStretch = checkNotNull(settings.state.value.appearance.custom)
        assertEquals(null, settings.state.value.appearance.activeCustom)
        assertEquals(initial.base, withStretch.base)
        val files = withStretch.fileIds.map { context.filesDir.resolve("desktop_pet_art/$it.png") }
        assertTrue(files.all { it.isFile })
        assertTrue(settings.selectCustom())
        assertEquals(withStretch, settings.state.value.appearance.activeCustom)
        assertEquals(setOf(PetPose.STAND, PetPose.STRETCH), store.load(settings.state.value.appearance).keys)
        assertEquals(PetArtResult.UNAVAILABLE, store.importImage(Uri.fromFile(picked), null, "stale-base", settings))
        assertEquals(withStretch, settings.state.value.appearance.activeCustom)
        assertTrue(files.all { it.isFile })
    }

    @Test
    fun xiaomuDrawsEveryDistinctPoseFromTheSameTransparentResource() {
        val source = BitmapFactory.decodeResource(context.resources, R.drawable.desktop_pet_xiaomu)
        val sourceCenterAlpha = Color.alpha(source.getPixel(source.width / 2, source.height / 2))
        source.recycle()

        val poses = store.load(PetAppearance())
        assertEquals(PetPose.entries.toSet(), poses.keys)
        val seen = mutableListOf<Bitmap>()
        for ((pose, bitmap) in poses) {
            assertEquals(R.drawable.desktop_pet_xiaomu, BuiltInPet.XIAOMU.drawableRes(pose))
            assertTrue(bitmap.hasAlpha())
            assertEquals(Color.TRANSPARENT, bitmap.getPixel(0, 0))
            assertEquals("Xiaomu source center alpha for $pose", sourceCenterAlpha, centerAlpha(bitmap))
            assertTrue("Distinct Xiaomu frame for $pose", seen.none { bitmap.sameAs(it) })
            seen.add(bitmap)
        }
        seen.forEach(Bitmap::recycle)
    }

    @Test
    fun xiaomuFrameRenderingPreservesAnOpaqueCenterAndTransparentCorner() {
        val source = Bitmap.createBitmap(96, 96, Bitmap.Config.ARGB_8888)
        Canvas(source).drawRect(24f, 24f, 72f, 72f, Paint().apply {
            color = Color.BLACK
        })
        val poses = XiaomuSpriteFrames.create(source)
        assertEquals(PetPose.entries.toSet(), poses.keys)
        for ((pose, bitmap) in poses) {
            assertEquals("Transparent corner for $pose", Color.TRANSPARENT, bitmap.getPixel(0, 0))
            assertEquals("Opaque center for $pose", 255, centerAlpha(bitmap))
            bitmap.recycle()
        }
    }

    private fun centerAlpha(bitmap: Bitmap): Int =
        Color.alpha(bitmap.getPixel(bitmap.width / 2, bitmap.height / 2))

    @Test
    fun xiaolingKeepsItsOriginalTransparentPoseResources() {
        val pet = BuiltInPet.XIAOLING
        val poses = store.load(PetAppearance(builtIn = pet))
        assertEquals(PetPose.entries.toSet(), poses.keys)
        for ((pose, bitmap) in poses) {
            val id = pet.drawableRes(pose)
            val suffix = if (pose == PetPose.STAND) "" else "_${pose.name.lowercase()}"
            val name = context.resources.getResourceEntryName(id)
            assertEquals("desktop_pet_xiaoling$suffix", name)
            val expected = BitmapFactory.decodeResource(context.resources, id)
            assertTrue("Transparent sprite for $name", bitmap.hasAlpha())
            assertTrue("Decoded bitmap for $name", bitmap.sameAs(expected))
            expected.recycle()
            bitmap.recycle()
        }
    }

    private fun source(id: Int): File = File.createTempFile("selected-", ".png", context.cacheDir).also { file ->
        context.resources.openRawResource(id).use { input -> file.outputStream().use { output -> input.copyTo(output) } }
    }
}
