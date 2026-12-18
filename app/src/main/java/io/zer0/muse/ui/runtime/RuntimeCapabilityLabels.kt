package io.zer0.muse.ui.runtime

import androidx.annotation.StringRes
import io.zer0.muse.R
import io.zer0.muse.runtime.RuntimeState
import io.zer0.muse.runtime.RuntimeVersion

@StringRes
internal fun runtimeArchiveCapabilityLabel(version: RuntimeVersion): Int =
    if (version.upstream["python"].isNullOrBlank()) R.string.runtime_package_node else R.string.runtime_package_python

@StringRes
internal fun installedRuntimeCapabilityLabel(state: RuntimeState.Ready): Int =
    if (state.hasPython) R.string.runtime_local_python else R.string.runtime_local_node
