package io.zer0.muse.ui.settings

import android.content.res.Resources
import io.zer0.muse.R
import io.zer0.muse.data.plugin.ToolPkgImportException

internal fun toolPkgImportMessage(resources: Resources, error: Throwable): String? {
    if (error !is ToolPkgImportException) return null
    return when (error.problem) {
        ToolPkgImportException.Problem.INVALID_VERSION ->
            resources.getString(R.string.toolpkg_invalid_api)
        ToolPkgImportException.Problem.UNSUPPORTED_VERSION ->
            resources.getString(R.string.toolpkg_unsupported_api, error.detail)
        ToolPkgImportException.Problem.FLOATING_WINDOWS ->
            resources.getString(R.string.toolpkg_floating_windows)
        ToolPkgImportException.Problem.HOST_FEATURE ->
            resources.getString(R.string.toolpkg_import_unsupported_feature)
        ToolPkgImportException.Problem.MAIN_ENTRY_UNAVAILABLE ->
            resources.getString(R.string.toolpkg_import_main_entry)
        ToolPkgImportException.Problem.SUBPACKAGE_ENTRY_UNAVAILABLE ->
            resources.getString(R.string.toolpkg_import_subpackage_entry, error.detail)
        ToolPkgImportException.Problem.EXPORT_DECLARATION_UNAVAILABLE ->
            resources.getString(R.string.toolpkg_import_exports)
        ToolPkgImportException.Problem.INVALID_PACKAGE ->
            resources.getString(R.string.toolpkg_invalid_package)
    }
}
