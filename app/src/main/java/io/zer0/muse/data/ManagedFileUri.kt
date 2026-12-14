package io.zer0.muse.data

import android.net.Uri
import java.io.File

/** Accept only the exact file URI we would have issued for one direct child of [directory]. */
internal fun managedFileFromUri(directory: File, value: String): File? {
    // Build the prefix with the same encoder. A file URI's authority and path split differs
    // between device paths and the drive-qualified paths used by local Android tests.
    val prefix = Uri.fromFile(File(directory, "entry")).toString().removeSuffix("entry")
    if (!value.startsWith(prefix)) return null
    val name = Uri.decode(value.removePrefix(prefix))
    if (name.isEmpty() || name == "." || name == ".." || name.any { it == '/' || it == '\\' || it == '\u0000' }) return null
    val candidate = File(directory, name)
    if (Uri.fromFile(candidate).toString() != value) return null
    return candidate.takeIf { it.canonicalFile == File(directory.canonicalFile, name) }
}
