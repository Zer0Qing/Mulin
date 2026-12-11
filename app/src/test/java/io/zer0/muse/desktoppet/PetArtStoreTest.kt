package io.zer0.muse.desktoppet

import android.app.Application
import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import io.zer0.muse.R
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [33])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class PetArtStoreTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val settings = DesktopPetSettings.get(context)
    private val store = PetArtStore(context)

    @Before
    fun reset() {
        store.restore(settings)
        settings.update { DesktopPetState() }
    }

    @Test
    fun localCopySurvivesPickerSourceLossAndMissingFramesStayCustom() {
        val picked = source(R.drawable.desktop_pet_xiaoling)
        assertEquals(PetArtResult.SAVED, store.importImage(Uri.fromFile(picked), null, null, settings))
        assertTrue(picked.delete())
        val base = settings.state.value.appearance
        assertNotNull(base.base)
        val reopened = PetArtStore(context).load(base)
        assertEquals(setOf(PetPose.STAND), reopened.keys)
        assertTrue(reopened.getValue(PetPose.STAND).hasAlpha())

        val wave = source(R.drawable.desktop_pet_xiaoling_wave_in)
        assertEquals(PetArtResult.SAVED, store.importImage(Uri.fromFile(wave), PetMotion.WAVE, base.base, settings))
        assertTrue(wave.delete())
        val withWave = settings.state.value.appearance
        assertEquals(setOf(PetPose.STAND, PetPose.WAVE_IN, PetPose.WAVE_OUT), PetArtStore(context).load(withWave).keys)
        val files = withWave.fileIds.map { context.filesDir.resolve("desktop_pet_art/$it.png") }
        assertTrue(files.all { it.isFile })
        assertTrue(store.restore(settings))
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
        assertFalse(settings.state.value.appearance.fileIds.isNotEmpty())
    }

    private fun source(id: Int): File = File.createTempFile("selected-", ".png", context.cacheDir).also { file ->
        context.resources.openRawResource(id).use { input -> file.outputStream().use { output -> input.copyTo(output) } }
    }
}
