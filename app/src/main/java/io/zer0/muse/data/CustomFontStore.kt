package io.zer0.muse.data

import android.content.Context
import android.graphics.Typeface
import android.net.Uri
import android.provider.OpenableColumns
import androidx.compose.ui.text.font.FontFamily
import io.zer0.common.Logger
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.util.UUID

internal enum class FontImportIssue {
    UNSUPPORTED,
    TOO_LARGE,
    UNREADABLE,
    SAVE_FAILED,
    CHANGED,
}

internal data class CustomFontDraft(
    val file: File,
    val displayName: String?,
    val extension: String,
    val family: FontFamily,
)

internal sealed interface FontPreparation {
    data class Ready(val draft: CustomFontDraft) : FontPreparation
    data class Rejected(val issue: FontImportIssue) : FontPreparation
}

internal object CustomFontStore {
    private const val TAG = "CustomFont"
    private const val DIRECTORY = "fonts"
    private const val LEGACY_FILE = "custom_body_font.ttf"
    internal const val MAX_MIB = 32
    private const val MAX_BYTES = MAX_MIB * 1024L * 1024L
    private const val SFNT_HEADER_BYTES = 12
    private const val TABLE_DIRECTORY_ENTRY_BYTES = 16
    private val publishedName = Regex("font_[0-9a-f-]{36}\\.(?:ttf|otf)")

    suspend fun prepare(context: Context, uri: Uri): FontPreparation {
        var staging: File? = null
        var handedOff = false
        try {
            val file = File.createTempFile("custom_font_", ".draft", context.cacheDir)
            staging = file
            val source = context.contentResolver.openInputStream(uri)
                ?: return FontPreparation.Rejected(FontImportIssue.UNREADABLE)
            val coroutineContext = currentCoroutineContext()
            var size = 0L
            source.use { input ->
                file.outputStream().use { output ->
                    val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
                    while (true) {
                        coroutineContext.ensureActive()
                        val count = input.read(buffer)
                        if (count < 0) break
                        size += count
                        if (size > MAX_BYTES) return FontPreparation.Rejected(FontImportIssue.TOO_LARGE)
                        output.write(buffer, 0, count)
                    }
                }
            }
            val extension = fontExtension(file) ?: return FontPreparation.Rejected(FontImportIssue.UNSUPPORTED)
            val family = readFamily(file) ?: return FontPreparation.Rejected(FontImportIssue.UNSUPPORTED)
            val draft = CustomFontDraft(file, displayName(context, uri), extension, family)
            handedOff = true
            return FontPreparation.Ready(draft)
        } catch (error: IOException) {
            Logger.w(TAG, "Could not read the selected font", error)
            return FontPreparation.Rejected(FontImportIssue.UNREADABLE)
        } catch (error: SecurityException) {
            Logger.w(TAG, "Access to the selected font was denied", error)
            return FontPreparation.Rejected(FontImportIssue.UNREADABLE)
        } finally {
            if (!handedOff) staging?.let(::remove)
        }
    }

    fun publish(context: Context, draft: CustomFontDraft): File {
        val directory = fontDirectory(context)
        if (!directory.isDirectory && !directory.mkdirs() && !directory.isDirectory) {
            throw IOException("Could not create the custom font directory")
        }
        val target = File(directory, "font_${UUID.randomUUID()}.${draft.extension}")
        AtomicFileStore.write(target) { output ->
            draft.file.inputStream().use { it.copyTo(output) }
        }
        return target
    }

    fun selectedFamily(context: Context, reference: CustomFontReference): FontFamily? {
        return try {
            val file = managedFile(context, reference.path) ?: return null
            if (fontExtension(file) == null) return null
            readFamily(file)
        } catch (error: IOException) {
            Logger.w(TAG, "Could not open the active font", error)
            null
        } catch (error: SecurityException) {
            Logger.w(TAG, "Could not access the active font", error)
            null
        }
    }

    fun discardPrevious(context: Context, reference: CustomFontReference) {
        try {
            managedFile(context, reference.path)?.let(::remove)
        } catch (error: IOException) {
            Logger.w(TAG, "Could not verify the previous font file", error)
        } catch (error: SecurityException) {
            Logger.w(TAG, "Could not access the previous font file", error)
        }
    }

    fun remove(file: File) {
        try {
            if (file.exists() && !file.delete()) Logger.w(TAG, "Could not remove an unused font file")
        } catch (error: SecurityException) {
            Logger.w(TAG, "Could not access an unused font file", error)
        }
    }

    internal fun fontExtension(file: File): String? {
        val fileSize = file.length()
        if (fileSize !in SFNT_HEADER_BYTES.toLong()..MAX_BYTES) return null
        RandomAccessFile(file, "r").use { data ->
            val extension = when (data.readInt()) {
                0x00010000, 0x74727565 -> "ttf"
                0x4F54544F -> "otf"
                else -> return null
            }
            val tableCount = data.readUnsignedShort()
            val directoryEnd = SFNT_HEADER_BYTES + tableCount.toLong() * TABLE_DIRECTORY_ENTRY_BYTES
            if (tableCount == 0 || directoryEnd > fileSize) return null
            data.seek(SFNT_HEADER_BYTES.toLong())
            repeat(tableCount) {
                data.skipBytes(8)
                val offset = data.readInt().toUInt().toLong()
                val count = data.readInt().toUInt().toLong()
                if (offset < directoryEnd || offset > fileSize || count > fileSize - offset) return null
            }
            return extension
        }
    }

    private fun readFamily(file: File): FontFamily? = try {
        Typeface.Builder(file).build()?.let { FontFamily(it) }
    } catch (error: IllegalArgumentException) {
        Logger.w(TAG, "Android rejected the font data", error)
        null
    } catch (error: RuntimeException) {
        Logger.w(TAG, "Android could not load the font", error)
        null
    } catch (error: OutOfMemoryError) {
        Logger.w(TAG, "Could not allocate the selected font", error)
        null
    }

    private fun fontDirectory(context: Context): File {
        val root = context.filesDir.canonicalFile
        val directory = File(root, DIRECTORY)
        if (directory.canonicalFile != directory) throw IOException("Invalid custom font directory")
        return directory
    }

    private fun managedFile(context: Context, path: String): File? {
        val file = File(path)
        if (!file.isAbsolute || (file.name != LEGACY_FILE && !publishedName.matches(file.name))) return null
        val directory = fontDirectory(context)
        val canonical = file.canonicalFile
        return canonical.takeIf {
            file.parentFile?.canonicalFile == directory && it.parentFile == directory && it.name == file.name
        }
    }

    private fun displayName(context: Context, uri: Uri): String? {
        val name = if (uri.scheme == "file") {
            uri.lastPathSegment
        } else {
            try {
                context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
                    val column = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    if (column >= 0 && cursor.moveToFirst()) cursor.getString(column) else null
                }
            } catch (error: RuntimeException) {
                Logger.w(TAG, "Could not read the font file name", error)
                null
            }
        }
        return name?.substringAfterLast('/')?.substringAfterLast('\\')
            ?.filterNot { it.isISOControl() || Character.getType(it) == Character.FORMAT.toInt() }
            ?.trim()?.take(160)?.takeIf(String::isNotBlank)
    }
}
