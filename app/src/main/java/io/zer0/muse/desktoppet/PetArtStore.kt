package io.zer0.muse.desktoppet

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import io.zer0.common.Logger
import io.zer0.muse.R
import java.io.File
import java.io.IOException
import java.util.UUID

internal data class PetAppearance(val base: String? = null, val frames: Map<PetMotion, String> = emptyMap()) {
    val selectableMotions: Set<PetMotion>
        get() = if (base == null) PetMotion.entries.toSet() else frames.keys

    val fileIds: Set<String> get() = (frames.values + listOfNotNull(base)).toSet()
}

internal enum class PetArtResult { SAVED, TOO_LARGE, UNSUPPORTED, UNAVAILABLE }

internal class PetArtStore(private val context: Context) {
    private val directory = context.filesDir.resolve("desktop_pet_art")

    fun importImage(uri: Uri, motion: PetMotion?, expectedBase: String?, settings: DesktopPetSettings): PetArtResult = try {
        val encoded = prepare(uri)
        var obsolete = emptySet<String>()
        var accepted = false
        val saved = settings.update { state ->
            val previous = state.appearance
            if (motion != null && (previous.base == null || previous.base != expectedBase)) return@update state
            val next = if (motion == null) PetAppearance(base = encoded) else previous.copy(frames = previous.frames + (motion to encoded))
            accepted = true
            obsolete = previous.fileIds - next.fileIds
            state.copy(appearance = next)
        }
        (if (accepted && saved) obsolete else setOf(encoded)).forEach(::remove)
        if (accepted && saved) PetArtResult.SAVED else PetArtResult.UNAVAILABLE
    } catch (exception: InvalidPetArt) {
        exception.result
    } catch (exception: IOException) {
        Logger.w("DesktopPet", "Could not read or store the selected pet image")
        PetArtResult.UNAVAILABLE
    } catch (exception: SecurityException) {
        Logger.w("DesktopPet", "Access to the selected pet image expired")
        PetArtResult.UNAVAILABLE
    }

    fun restore(settings: DesktopPetSettings): Boolean {
        var obsolete = emptySet<String>()
        val saved = settings.update {
            obsolete = it.appearance.fileIds
            it.copy(appearance = PetAppearance())
        }
        if (saved) obsolete.forEach(::remove)
        return saved
    }

    fun removeFrame(motion: PetMotion, settings: DesktopPetSettings): Boolean {
        var obsolete: String? = null
        val saved = settings.update {
            obsolete = it.appearance.frames[motion]
            it.copy(appearance = it.appearance.copy(frames = it.appearance.frames - motion))
        }
        if (saved) obsolete?.let(::remove)
        return saved
    }

    private fun prepare(uri: Uri): String {
        if (!directory.isDirectory && !directory.mkdirs()) throw IOException("Cannot create the pet art directory")
        val source = File.createTempFile("picked-", ".image", directory)
        try {
            val stream = context.contentResolver.openInputStream(uri) ?: throw InvalidPetArt(PetArtResult.UNAVAILABLE)
            stream.use { input ->
                source.outputStream().use { output ->
                    val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
                    var length = 0
                    while (true) {
                        val count = input.read(buffer)
                        if (count < 0) break
                        length += count
                        if (length > MAX_INPUT_BYTES) throw InvalidPetArt(PetArtResult.TOO_LARGE)
                        output.write(buffer, 0, count)
                    }
                }
            }
            return encode(source)
        } finally {
            if (!source.delete()) Logger.w("DesktopPet", "Could not remove the temporary pet image")
        }
    }

    private fun encode(source: File): String {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(source.path, bounds)
        if (bounds.outMimeType !in supportedTypes || bounds.outWidth <= 0 || bounds.outHeight <= 0) {
            throw InvalidPetArt(PetArtResult.UNSUPPORTED)
        }
        if (bounds.outWidth.toLong() * bounds.outHeight > MAX_SOURCE_PIXELS || maxOf(bounds.outWidth, bounds.outHeight) > MAX_SOURCE_EDGE) {
            throw InvalidPetArt(PetArtResult.TOO_LARGE)
        }
        val spec = BitmapFactory.Options().apply {
            inSampleSize = 1
            while (maxOf(bounds.outWidth, bounds.outHeight) / inSampleSize > MAX_DECODED_EDGE) inSampleSize *= 2
        }
        val bitmap = BitmapFactory.decodeFile(source.path, spec) ?: throw InvalidPetArt(PetArtResult.UNSUPPORTED)
        val id = UUID.randomUUID().toString()
        val output = directory.resolve("$id.png")
        try {
            output.outputStream().use {
                if (!bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) throw IOException("Could not encode a pet bitmap")
            }
        } catch (exception: IOException) {
            remove(id)
            throw exception
        } finally {
            bitmap.recycle()
        }
        return id
    }

    fun load(appearance: PetAppearance): Map<PetPose, Bitmap> {
        val baseId = appearance.base ?: return loadBuiltIn()
        val stand = decode(baseId) ?: return mapOf(PetPose.STAND to loadBuiltIn(PetPose.STAND))
        val images = mutableMapOf(PetPose.STAND to stand)
        appearance.frames.forEach { (motion, id) ->
            val image = decode(id) ?: return@forEach
            images[motion.pose] = image
            if (motion == PetMotion.WAVE) images[PetPose.WAVE_OUT] = image
        }
        return images
    }

    private fun decode(id: String): Bitmap? {
        if (!UUID_PATTERN.matches(id)) return null
        return BitmapFactory.decodeFile(directory.resolve("$id.png").path)
    }

    private fun loadBuiltIn(): Map<PetPose, Bitmap> = PetPose.entries.associateWith(::loadBuiltIn)

    private fun loadBuiltIn(pose: PetPose): Bitmap {
        val id = when (pose) {
            PetPose.STAND -> R.drawable.desktop_pet_xiaoling
            PetPose.BLINK -> R.drawable.desktop_pet_xiaoling_blink
            PetPose.WAVE_IN -> R.drawable.desktop_pet_xiaoling_wave_in
            PetPose.WAVE_OUT -> R.drawable.desktop_pet_xiaoling_wave_out
            PetPose.LISTEN -> R.drawable.desktop_pet_xiaoling_listen
            PetPose.IDEA -> R.drawable.desktop_pet_xiaoling_idea
            PetPose.STRETCH -> R.drawable.desktop_pet_xiaoling_stretch
            PetPose.TIPTOE -> R.drawable.desktop_pet_xiaoling_tiptoe
        }
        return BitmapFactory.decodeResource(context.resources, id, BitmapFactory.Options().apply { inScaled = false })
    }

    private fun remove(id: String) {
        if (!UUID_PATTERN.matches(id)) return
        val file = directory.resolve("$id.png")
        if (file.exists() && !file.delete()) Logger.w("DesktopPet", "Could not remove a replaced pet image")
    }

    private class InvalidPetArt(val result: PetArtResult) : IllegalArgumentException()

    private companion object {
        const val MAX_INPUT_BYTES = 10 * 1024 * 1024
        const val MAX_SOURCE_PIXELS = 32_000_000
        const val MAX_SOURCE_EDGE = 8_192
        const val MAX_DECODED_EDGE = 768
        val supportedTypes = setOf("image/png", "image/webp")
        val UUID_PATTERN = Regex("[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}")
    }
}
